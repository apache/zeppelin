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

import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Notebook.NoteProcessor;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.scheduler.Job.Status;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotebookServerStatusCallbackTest {

  @Test
  void staleJobStatusCallbackDoesNotSaveOrPublish() throws Exception {
    String noteId = "stale-note";
    NotebookServer server = new NotebookServer();
    Notebook callbackNotebook = mock(Notebook.class);
    ConnectionManager callbackConnectionManager = mock(ConnectionManager.class);
    Note staleNote = mock(Note.class);
    Paragraph paragraph = mock(Paragraph.class);
    when(staleNote.getId()).thenReturn(noteId);
    when(paragraph.getId()).thenReturn("stale-paragraph");
    when(paragraph.getNote()).thenReturn(staleNote);
    when(paragraph.getStatus()).thenReturn(Status.FINISHED);
    when(paragraph.isTerminated()).thenReturn(true);
    server.setNotebook(() -> callbackNotebook);
    server.setConnectionManager(callbackConnectionManager);
    doAnswer(invocation -> {
      NoteProcessor<Object> processor = invocation.getArgument(2);
      return processor.process(null);
    }).when(callbackNotebook).processNoteFromJobCallback(
        eq(noteId), eq(staleNote), any());

    server.onStatusChange(paragraph, Status.RUNNING, Status.FINISHED);

    verify(callbackNotebook, never()).saveNote(any(), any());
    verify(paragraph, never()).setStatusToUserParagraph(any());
    verify(callbackConnectionManager, never()).broadcast(anyString(), any(Message.class));
  }

  @Test
  void personalizedJobStatusCallbackUsesCurrentUserParagraph() throws Exception {
    String noteId = "personalized-note";
    NotebookServer server = Mockito.spy(new NotebookServer());
    Notebook callbackNotebook = mock(Notebook.class);
    Note currentNote = mock(Note.class);
    Paragraph masterParagraph = mock(Paragraph.class);
    Paragraph userParagraph = mock(Paragraph.class);
    AuthenticationInfo authenticationInfo = mock(AuthenticationInfo.class);
    when(currentNote.getId()).thenReturn(noteId);
    when(currentNote.getParagraph("personalized-paragraph")).thenReturn(masterParagraph);
    when(masterParagraph.getUserParagraphMap()).thenReturn(Map.of("user", userParagraph));
    when(userParagraph.getId()).thenReturn("personalized-paragraph");
    when(userParagraph.getNote()).thenReturn(currentNote);
    when(userParagraph.getStatus()).thenReturn(Status.FINISHED);
    when(userParagraph.isTerminated()).thenReturn(true);
    when(userParagraph.getAuthenticationInfo()).thenReturn(authenticationInfo);
    server.setNotebook(() -> callbackNotebook);
    doAnswer(invocation -> {
      NoteProcessor<Object> processor = invocation.getArgument(2);
      return processor.process(currentNote);
    }).when(callbackNotebook).processNoteFromJobCallback(
        eq(noteId), eq(currentNote), any());
    Mockito.doNothing().when(server).broadcastParagraph(any(), any(), any());
    Mockito.doNothing().when(server).broadcastUpdateNoteJobInfoAsync(any());

    server.onStatusChange(userParagraph, Status.RUNNING, Status.FINISHED);

    verify(callbackNotebook).saveNote(currentNote, authenticationInfo);
    verify(userParagraph).setStatusToUserParagraph(Status.FINISHED);
    verify(server).broadcastParagraph(
        currentNote, userParagraph, Message.MSG_ID_NOT_DEFINED);
    verify(server).broadcastUpdateNoteJobInfoAsync(currentNote);
  }

  @Test
  void currentParagraphStatusIsPublishedWhenSavingTheNoteFails() throws Exception {
    String noteId = "save-failed-note";
    NotebookServer server = Mockito.spy(new NotebookServer());
    Notebook callbackNotebook = mock(Notebook.class);
    Note currentNote = mock(Note.class);
    Paragraph paragraph = mock(Paragraph.class);
    AuthenticationInfo authenticationInfo = mock(AuthenticationInfo.class);
    when(currentNote.getId()).thenReturn(noteId);
    when(currentNote.getParagraph("save-failed-paragraph")).thenReturn(paragraph);
    when(paragraph.getId()).thenReturn("save-failed-paragraph");
    when(paragraph.getNote()).thenReturn(currentNote);
    when(paragraph.getStatus()).thenReturn(Status.FINISHED);
    when(paragraph.isTerminated()).thenReturn(true);
    when(paragraph.getAuthenticationInfo()).thenReturn(authenticationInfo);
    server.setNotebook(() -> callbackNotebook);
    doAnswer(invocation -> {
      NoteProcessor<Object> processor = invocation.getArgument(2);
      return processor.process(currentNote);
    }).when(callbackNotebook).processNoteFromJobCallback(
        eq(noteId), eq(currentNote), any());
    doThrow(new IOException("repository unavailable"))
        .when(callbackNotebook).saveNote(currentNote, authenticationInfo);
    Mockito.doNothing().when(server).broadcastParagraph(any(), any(), any());
    Mockito.doNothing().when(server).broadcastUpdateNoteJobInfoAsync(any());

    server.onStatusChange(paragraph, Status.RUNNING, Status.FINISHED);

    verify(callbackNotebook).saveNote(currentNote, authenticationInfo);
    verify(paragraph).setStatusToUserParagraph(Status.FINISHED);
    verify(server).broadcastParagraph(currentNote, paragraph, Message.MSG_ID_NOT_DEFINED);
    verify(server).broadcastUpdateNoteJobInfoAsync(currentNote);
  }

  @Test
  void queuedJobManagerUpdateKeepsTheCutoffCapturedAtSubmission() throws Exception {
    CapturingNotebookServer server = new CapturingNotebookServer();
    Note note = mock(Note.class);
    server.now = 10_000;

    server.broadcastUpdateNoteJobInfoAsync(note);

    assertNotNull(server.queuedUpdate);
    Runnable queuedUpdate = server.queuedUpdate;
    server.now = 50_000;
    queuedUpdate.run();

    assertEquals(note, server.updatedNote);
    assertEquals(5_000, server.cutoffUnixTime);
  }

  private static final class CapturingNotebookServer extends NotebookServer {
    private long now;
    private Runnable queuedUpdate;
    private Note updatedNote;
    private long cutoffUnixTime;

    @Override
    long currentTimeMillis() {
      return now;
    }

    @Override
    void submitJobManagerUpdate(Runnable update) {
      queuedUpdate = update;
    }

    @Override
    public void broadcastUpdateNoteJobInfo(Note note, long lastUpdateUnixTime) {
      updatedNote = note;
      cutoffUnixTime = lastUpdateUnixTime;
    }
  }
}
