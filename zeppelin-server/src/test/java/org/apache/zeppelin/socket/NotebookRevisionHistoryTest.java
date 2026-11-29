/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteManager;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Notebook.NoteProcessor;
import org.apache.zeppelin.notebook.repo.NotebookRepoWithVersionControl.Revision;
import org.apache.zeppelin.rest.AbstractRestApi.RestServiceCallback;
import org.apache.zeppelin.rest.exception.ForbiddenException;
import org.apache.zeppelin.service.NotebookService;
import org.apache.zeppelin.service.ServiceContext;
import org.apache.zeppelin.storage.ConfigStorage;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NotebookRevisionHistoryTest {

  private static final String NOTE_ID = "private-note";
  private static final String NOTE_PATH = "/private-revision-history";
  private static final String CHECKPOINT_MESSAGE = "Review notebook results";
  private final Revision revision = new Revision("revision-id", CHECKPOINT_MESSAGE, 1);
  private final ServiceContext reader =
      new ServiceContext(new AuthenticationInfo("reader"), Set.of("reader"));
  private Notebook notebook;
  private NotebookServer notebookServer;
  private NotebookService notebookService;
  private AuthorizationService authorizationService;

  @BeforeEach
  void createPrivateNote() throws IOException {
    ZeppelinConfiguration conf = ZeppelinConfiguration.load();
    authorizationService = new AuthorizationService(
        mock(NoteManager.class), conf, mock(ConfigStorage.class));
    authorizationService.createNoteAuth(NOTE_ID, new AuthenticationInfo("owner"));
    authorizationService.setOwners(NOTE_ID, Set.of("owner"));
    authorizationService.setWriters(NOTE_ID, Set.of("owner"));
    authorizationService.setRunners(NOTE_ID, Set.of("owner"));
    authorizationService.setReaders(NOTE_ID, Set.of("reader"));

    notebook = mock(Notebook.class);
    Note note = mock(Note.class);
    when(note.getPath()).thenReturn(NOTE_PATH);
    when(notebook.processNote(eq(NOTE_ID), any())).thenAnswer(call ->
        call.<NoteProcessor<?>>getArgument(1).process(note));
    when(notebook.processNote(eq(NOTE_ID), eq(false), any())).thenAnswer(call ->
        call.<NoteProcessor<?>>getArgument(2).process(note));
    when(notebook.listRevisionHistory(eq(NOTE_ID), eq(NOTE_PATH), any()))
        .thenReturn(List.of(revision));
    notebookService = new NotebookService(notebook, authorizationService, conf, null);
    notebookServer = new NotebookServer();
    notebookServer.setNotebookService(() -> notebookService);
  }

  @Test
  void restHistoryRequiresReaderPermission() throws IOException {
    RestServiceCallback<List<Revision>> callback = new RestServiceCallback<>();
    assertEquals(List.of(revision), notebookService.listRevisionHistory(NOTE_ID, reader, callback));

    authorizationService.setReaders(NOTE_ID, Set.of("owner"));
    ForbiddenException exception = assertThrows(ForbiddenException.class,
        () -> notebookService.listRevisionHistory(NOTE_ID, reader, callback));
    assertEquals(403, exception.getResponse().getStatus());
    verify(notebook).listRevisionHistory(eq(NOTE_ID), eq(NOTE_PATH), any());
  }

  @Test
  void webSocketHistoryDoesNotSendAnotherPermissionError() throws IOException {
    Message request = new Message(OP.LIST_REVISION_HISTORY).put("noteId", NOTE_ID);
    NotebookSocket readerSocket = mock(NotebookSocket.class);
    notebookServer.listRevisionHistory(readerSocket, reader, request);
    ArgumentCaptor<String> history = ArgumentCaptor.forClass(String.class);
    verify(readerSocket).send(history.capture());
    assertEquals(OP.LIST_REVISION_HISTORY, notebookServer.deserializeMessage(history.getValue()).op);
    JsonArray revisions = JsonParser.parseString(history.getValue()).getAsJsonObject()
        .getAsJsonObject("data").getAsJsonArray("revisionList");
    assertEquals(1, revisions.size());
    assertEquals(revision.id, revisions.get(0).getAsJsonObject().get("id").getAsString());
    assertEquals(CHECKPOINT_MESSAGE, revisions.get(0).getAsJsonObject().get("message").getAsString());

    ServiceContext otherUser =
        new ServiceContext(new AuthenticationInfo("other-user"), Set.of("other-user"));
    NotebookSocket otherSocket = mock(NotebookSocket.class);
    notebookService.getNote(NOTE_ID, otherUser,
        notebookServer.new WebSocketServiceCallback<Note>(otherSocket), null);
    notebookServer.listRevisionHistory(otherSocket, otherUser, request);

    ArgumentCaptor<String> denial = ArgumentCaptor.forClass(String.class);
    verify(otherSocket).send(denial.capture());
    assertEquals(OP.AUTH_INFO, notebookServer.deserializeMessage(denial.getValue()).op);
  }
}
