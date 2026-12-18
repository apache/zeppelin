/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.zeppelin.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.interpreter.InterpreterResultMessage;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NotebookServerStreamingScopeTest {

  private NotebookServer server;
  private Note note;
  private ConnectionManager connections;

  @BeforeEach
  void setUp() throws Exception {
    ZeppelinConfiguration conf = mock(ZeppelinConfiguration.class);
    when(conf.getBoolean(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_WEBSOCKET_PARAGRAPH_STATUS_PROGRESS))
        .thenReturn(true);
    note = new Note();
    note.setId("note");
    note.getParagraphs().add(new Paragraph("para", note, null));
    Notebook notebook = mock(Notebook.class);
    doAnswer(invocation -> {
      Notebook.NoteProcessor<?> processor = invocation.getArgument(1);
      return processor.process(note);
    }).when(notebook).processNote(eq("note"), any());
    connections = mock(ConnectionManager.class);
    server = new NotebookServer();
    server.setZeppelinConfiguration(conf);
    server.setNotebook(() -> notebook);
    server.setConnectionManager(connections);
  }

  @Test
  void sharedNoteReceivesIncrementalOutput() {
    server.onParagraphOutputAppend("note", "para", 0, null, "append");
    server.onParagraphOutputUpdated("note", "para", 0, null, InterpreterResult.Type.TEXT, "update");

    verify(connections, times(2)).broadcast(eq("note"), any());
  }

  @Test
  void personalizedNoteDoesNotReceiveUnownedIncrementalOutput() {
    note.setPersonalizedMode(true);

    server.onParagraphOutputAppend("note", "para", 0, null, "private append");
    server.onParagraphOutputUpdated(
        "note", "para", 0, null, InterpreterResult.Type.TEXT, "private update");

    verify(connections, never()).broadcast(eq("note"), any());
    verify(connections, never()).multicastToUser(any(), eq("note"), any());
  }

  @Test
  void personalizedOutputReachesOnlyItsExecutionOwner() {
    note.setPersonalizedMode(true);
    note.getParagraph("para").getUserParagraph("owner");

    server.onParagraphOutputAppend("note", "para", 0, "owner", "mine");
    server.onParagraphOutputUpdated(
        "note", "para", 0, "owner", InterpreterResult.Type.TEXT, "mine too");

    verify(connections, never()).broadcast(eq("note"), any());
    verify(connections, times(2)).multicastToUser(eq("owner"), eq("note"), any());
  }

  // The shared user field only tracks the note owner's runs, so reading it misaddressed
  // everyone else's output.
  @Test
  void personalizedOutputIgnoresTheSharedParagraphUserField() {
    note.setPersonalizedMode(true);
    Paragraph sharedParagraph = note.getParagraph("para");
    sharedParagraph.setAuthenticationInfo(new AuthenticationInfo("stale-owner"));
    sharedParagraph.getUserParagraph("runner");

    server.onParagraphOutputAppend("note", "para", 0, "runner", "mine");

    verify(connections).multicastToUser(eq("runner"), eq("note"), any());
    verify(connections, never()).multicastToUser(eq("stale-owner"), eq("note"), any());
  }

  @Test
  void personalizedUpdateWritesToTheOwnersCopyNotTheSharedParagraph() {
    note.setPersonalizedMode(true);
    Paragraph sharedParagraph = note.getParagraph("para");
    Paragraph ownerParagraph = sharedParagraph.getUserParagraph("owner");

    server.onParagraphOutputUpdated(
        "note", "para", 0, "owner", InterpreterResult.Type.TEXT, "owned update");

    // checkpointOutput always produces a result, so assert on what that result carries.
    sharedParagraph.checkpointOutput();
    assertTrue(sharedParagraph.getReturn().message().isEmpty(),
        "the shared paragraph absorbed one user's streaming output: "
            + sharedParagraph.getReturn().message());

    ownerParagraph.checkpointOutput();
    assertEquals(1, ownerParagraph.getReturn().message().size(),
        "the owner's copy did not receive its own output");
    assertEquals("owned update", ownerParagraph.getReturn().message().get(0).getData());
  }

  @Test
  void personalizedClearOnlyDiscardsTheOwnersOutput() {
    note.setPersonalizedMode(true);
    Paragraph sharedParagraph = note.getParagraph("para");
    Paragraph ownerParagraph = sharedParagraph.getUserParagraph("owner");
    Paragraph otherParagraph = sharedParagraph.getUserParagraph("other");
    ownerParagraph.setResult(new InterpreterResult(InterpreterResult.Code.SUCCESS, "owned"));
    otherParagraph.setResult(new InterpreterResult(InterpreterResult.Code.SUCCESS, "untouched"));

    server.onParagraphOutputClear("note", "para", "owner");

    assertNull(ownerParagraph.getReturn(), "the owner's output survived its own clear");
    assertNotNull(otherParagraph.getReturn(), "another user's output was cleared");
    assertEquals("untouched", otherParagraph.getReturn().message().get(0).getData());
    verify(connections).multicastToUser(eq("owner"), eq("note"), any());
    verify(connections, never()).multicastToUser(eq("other"), eq("note"), any());
  }

  // With paragraph status and progress events off, no streaming message is sent at all and the
  // terminal result the user already holds is left alone.
  @Test
  void disabledParagraphStatusEventsLeaveTheTerminalResultAlone() {
    ZeppelinConfiguration disabled = mock(ZeppelinConfiguration.class);
    when(disabled.getBoolean(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_WEBSOCKET_PARAGRAPH_STATUS_PROGRESS))
        .thenReturn(false);
    server.setZeppelinConfiguration(disabled);
    note.setPersonalizedMode(true);
    Paragraph ownerParagraph = note.getParagraph("para").getUserParagraph("owner");
    ownerParagraph.setResult(new InterpreterResult(InterpreterResult.Code.SUCCESS, "terminal"));

    server.onParagraphOutputAppend("note", "para", 0, "owner", "append");
    server.onParagraphOutputUpdated(
        "note", "para", 0, "owner", InterpreterResult.Type.TEXT, "update");
    server.onParagraphOutputClear("note", "para", "owner");

    verify(connections, never()).broadcast(eq("note"), any());
    verify(connections, never()).multicastToUser(any(), eq("note"), any());
    assertNotNull(ownerParagraph.getReturn(), "the terminal result was discarded");
    assertEquals("terminal", ownerParagraph.getReturn().message().get(0).getData());
  }

  @Test
  void personalizedCheckpointDoesNotExposeUnownedOutputToOtherUsers() {
    note.setPersonalizedMode(true);

    server.onParagraphOutputUpdated(
        "note", "para", 0, null, InterpreterResult.Type.TEXT, "private update");
    server.checkpointOutput("note", "para");

    InterpreterResult otherUserResult =
        note.getParagraph("para").getUserParagraph("other").getReturn();
    List<InterpreterResultMessage> otherUserMessages =
        otherUserResult == null ? Collections.emptyList() : otherUserResult.message();
    assertTrue(otherUserMessages.stream().noneMatch(m -> m.getData().contains("private update")),
        "another user's paragraph sees the checkpointed output: " + otherUserMessages);
  }

  @Test
  void personalizedUnownedClearPreservesSharedOutputForFutureUsers() {
    note.setPersonalizedMode(true);
    Paragraph sharedParagraph = note.getParagraph("para");
    sharedParagraph.setResult(
        new InterpreterResult(InterpreterResult.Code.SUCCESS, "shared result"));
    sharedParagraph.updateOutputBuffer(0, InterpreterResult.Type.TEXT, "buffered result");
    sharedParagraph.getUserParagraph("existing");

    server.onParagraphOutputClear("note", "para", null);

    InterpreterResult futureUserResult =
        sharedParagraph.getUserParagraph("future").getReturn();
    assertNotNull(futureUserResult,
        "unowned clear removed the shared output inherited by a future user");
    assertEquals(1, futureUserResult.message().size());
    assertEquals("shared result", futureUserResult.message().get(0).getData());

    sharedParagraph.checkpointOutput();
    InterpreterResult checkpointedFutureUserResult =
        sharedParagraph.getUserParagraph("checkpointed-future").getReturn();
    assertNotNull(checkpointedFutureUserResult,
        "unowned clear removed the shared output buffer used by checkpoint");
    assertEquals(1, checkpointedFutureUserResult.message().size());
    assertEquals("buffered result", checkpointedFutureUserResult.message().get(0).getData());
    verify(connections, never()).broadcast(eq("note"), any());
    verify(connections, never()).multicastToUser(any(), eq("note"), any());
  }
}
