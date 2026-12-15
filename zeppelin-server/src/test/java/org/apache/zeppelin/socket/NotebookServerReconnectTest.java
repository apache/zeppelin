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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.service.NotebookService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NotebookServerReconnectTest {
  private final NotebookServer server = new NotebookServer();
  private final NotebookSocket socket = mock(NotebookSocket.class);
  private final ConnectionManager connections = mock(ConnectionManager.class);
  private final AuthorizationService permissions = mock(AuthorizationService.class);
  private Note note;

  @BeforeEach
  void setUp() throws Exception {
    ZeppelinConfiguration conf = mock(ZeppelinConfiguration.class);
    when(conf.isAnonymousAllowed()).thenReturn(true);
    Notebook notebook = mock(Notebook.class);
    when(notebook.processNote(eq("n"), any())).thenAnswer(call ->
        call.<Notebook.NoteProcessor<?>>getArgument(1).process(note));
    note = spy(new Note("/queued", "md", null, mock(InterpreterSettingManager.class),
        null, null, List.of(), conf, null));
    doReturn(List.of()).when(note).getBindedInterpreterSettings(any());
    note.setId("n");
    NotebookService service = new NotebookService(notebook, permissions, conf, null);
    server.setZeppelinConfiguration(conf);
    server.setNotebook(() -> notebook);
    server.setNotebookService(() -> service);
    server.setConnectionManager(connections);
  }

  @Test
  void runsOnceAndRemovesOnlyTheRequestedParagraphBeforeGetNote() {
    when(permissions.isRunner(eq("n"), anySet())).thenReturn(true);
    when(permissions.isWriter(eq("n"), anySet())).thenReturn(true);
    Paragraph run = mock(Paragraph.class);
    when(run.getId()).thenReturn("run");
    when(run.getNote()).thenReturn(note);
    when(run.isEnabled()).thenReturn(true);
    when(run.execute(null, false)).thenReturn(true);
    note.getParagraphs().add(run);
    note.getParagraphs().add(new Paragraph("remove", note, null));

    server.onMessage(socket, new Message(OP.RUN_PARAGRAPH).put("noteId", "n")
        .put("id", "run").put("paragraph", "%md hello").toJson());
    server.onMessage(socket, new Message(OP.PARAGRAPH_REMOVE).put("noteId", "n")
        .put("id", "remove").toJson());

    verify(run).setText("%md hello");
    verify(run).execute(null, false);
    assertEquals(List.of(run), note.getParagraphs());
    ArgumentCaptor<Message> event = ArgumentCaptor.forClass(Message.class);
    verify(connections).broadcast(eq("n"), event.capture());
    assertEquals(OP.PARAGRAPH_REMOVED, event.getValue().op);
    assertEquals("remove", event.getValue().get("id"));
  }

  @Test
  void queuedCommitsKeepTheirTargetAndOrderAcrossNoteChanges() {
    when(connections.getAssociatedNoteId(socket)).thenReturn("other");
    when(permissions.isWriter(eq("n"), anySet())).thenReturn(true);
    Paragraph paragraph = new Paragraph("p", note, null);
    note.getParagraphs().add(paragraph);

    for (String text : List.of("first", "second")) {
      server.onMessage(socket, new Message(OP.COMMIT_PARAGRAPH).put("noteId", "n")
          .put("id", "p").put("paragraph", text)
          .put("config", Map.of()).put("params", Map.of()).toJson());
      assertEquals(text, paragraph.getText());
    }
  }

  @Test
  void failedSubmissionClearsPendingWithoutReportingSuccess() throws Exception {
    when(permissions.isRunner(eq("n"), anySet())).thenReturn(true);
    Paragraph paragraph = mock(Paragraph.class);
    when(paragraph.getId()).thenReturn("p");
    when(paragraph.getNote()).thenReturn(note);
    when(paragraph.execute(null, false)).thenReturn(false);
    note.getParagraphs().add(paragraph);

    server.onMessage(socket, new Message(OP.RUN_PARAGRAPH).withMsgId("failed")
        .put("noteId", "n").put("id", "p").put("paragraph", "%missing").toJson());

    verify(paragraph).execute(null, false);
    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket).send(sent.capture());
    Message status = server.deserializeMessage(sent.getValue());
    assertEquals(OP.PARAGRAPH_STATUS, status.op);
    assertEquals("failed", status.msgId);
    assertEquals("ERROR", status.get("status"));
  }

  @Test
  void legacyDeleteUsesTheAssociatedNote() {
    when(connections.getAssociatedNoteId(socket)).thenReturn("n");
    when(permissions.isWriter(eq("n"), anySet())).thenReturn(true);
    note.getParagraphs().add(new Paragraph("p", note, null));

    server.onMessage(socket, new Message(OP.PARAGRAPH_REMOVE).put("id", "p").toJson());

    assertEquals(List.of(), note.getParagraphs());
  }

  @Test
  void missingTargetReportsAnErrorInsteadOfSilentlyDroppingTheRun() throws Exception {
    server.onMessage(socket, new Message(OP.RUN_PARAGRAPH).put("id", "p").toJson());

    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket, times(2)).send(sent.capture());
    Message status = server.deserializeMessage(sent.getAllValues().get(0));
    assertEquals(OP.PARAGRAPH_STATUS, status.op);
    assertEquals("ERROR", status.get("status"));
    assertEquals(OP.ERROR_INFO, server.deserializeMessage(sent.getValue()).op);
  }

  @Test
  void rejectedRunReportsFailureAndClearsPendingOnTheRequestingSocket() throws Exception {
    server.onMessage(socket, new Message(OP.RUN_PARAGRAPH).withMsgId("request")
        .put("noteId", "n").put("id", "p").toJson());

    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket, times(2)).send(sent.capture());
    assertEquals(OP.AUTH_INFO, server.deserializeMessage(sent.getAllValues().get(0)).op);
    Message status = server.deserializeMessage(sent.getValue());
    assertEquals(OP.PARAGRAPH_STATUS, status.op);
    assertEquals("request", status.msgId);
    assertEquals("n", status.get("noteId"));
    assertEquals("p", status.get("id"));
    assertEquals("ERROR", status.get("status"));
  }
}
