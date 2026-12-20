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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.ArrayList;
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
    ZeppelinConfiguration serverConf = mock(ZeppelinConfiguration.class);
    when(serverConf.isAnonymousAllowed()).thenReturn(true);
    notebookServer.setZeppelinConfiguration(serverConf);
    notebookServer.setConnectionManager(mock(ConnectionManager.class));
    clearInvocations(notebook);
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
  void allowedWebSocketHistorySendsOneCorrelatedResponseThroughOnMessage() throws IOException {
    authorizationService.setReaders(NOTE_ID, Set.of("anonymous"));
    Message request = new Message(OP.LIST_REVISION_HISTORY)
        .withMsgId("allowed-history")
        .put("noteId", NOTE_ID);
    NotebookSocket readerSocket = mock(NotebookSocket.class);

    notebookServer.onMessage(readerSocket, request.toJson());

    Message response = onlySent(readerSocket, OP.LIST_REVISION_HISTORY);
    assertEquals(OP.LIST_REVISION_HISTORY, response.op);
    assertEquals("allowed-history", response.msgId);
    JsonArray revisions = JsonParser.parseString(onlySentPayload(
        readerSocket, OP.LIST_REVISION_HISTORY)).getAsJsonObject()
        .getAsJsonObject("data").getAsJsonArray("revisionList");
    assertEquals(1, revisions.size());
    assertEquals(revision.id, revisions.get(0).getAsJsonObject().get("id").getAsString());
    assertEquals(CHECKPOINT_MESSAGE, revisions.get(0).getAsJsonObject().get("message").getAsString());
    verify(notebook, times(1)).listRevisionHistory(eq(NOTE_ID), eq(NOTE_PATH), any());
  }

  @Test
  void deniedStandaloneWebSocketHistorySendsOneCorrelatedAuthThroughOnMessage()
      throws IOException {
    authorizationService.setReaders(NOTE_ID, Set.of("owner"));
    NotebookSocket otherSocket = mock(NotebookSocket.class);
    Message request = new Message(OP.LIST_REVISION_HISTORY)
        .withMsgId("denied-history")
        .put("noteId", "  " + NOTE_ID + "  ");

    notebookServer.onMessage(otherSocket, request.toJson());

    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(otherSocket, times(1)).send(sent.capture());
    Message response = notebookServer.deserializeMessage(sent.getValue());
    assertEquals(OP.AUTH_INFO, response.op);
    assertEquals("denied-history", response.msgId);
    assertEquals(OP.LIST_REVISION_HISTORY.name(), response.data.get("requestOp"));
    assertEquals(NOTE_ID, response.data.get("noteId"));
    assertNull(response.data.get("requestGroupId"));
    verify(notebook, never()).listRevisionHistory(eq(NOTE_ID), eq(NOTE_PATH), any());
  }

  @Test
  void pairedNoteAndHistoryDenialsCarryMatchingMetadata() throws IOException {
    authorizationService.setReaders(NOTE_ID, Set.of("owner"));
    NotebookSocket socket = mock(NotebookSocket.class);

    notebookServer.onMessage(socket, new Message(OP.GET_NOTE)
        .withMsgId("get-note").put("id", NOTE_ID).toJson());
    notebookServer.onMessage(socket, new Message(OP.LIST_REVISION_HISTORY)
        .withMsgId("list-history")
        .put("noteId", NOTE_ID)
        .put("requestGroupId", "  get-note  ")
        .toJson());

    List<Message> denials = sentMessages(socket);
    assertEquals(2, denials.size());
    Message getNoteDenial = denialFor(denials, OP.GET_NOTE);
    Message historyDenial = denialFor(denials, OP.LIST_REVISION_HISTORY);
    assertEquals("get-note", getNoteDenial.msgId);
    assertEquals("list-history", historyDenial.msgId);
    assertEquals(NOTE_ID, getNoteDenial.data.get("noteId"));
    assertEquals(NOTE_ID, historyDenial.data.get("noteId"));
    assertEquals(getNoteDenial.data.get("info"), historyDenial.data.get("info"));
    assertEquals("get-note", getNoteDenial.data.get("requestGroupId"));
    assertEquals("get-note", historyDenial.data.get("requestGroupId"));
    verify(notebook, never()).listRevisionHistory(eq(NOTE_ID), eq(NOTE_PATH), any());
  }

  @Test
  void pairedRevisionAndHistoryDenialsCarryMatchingMetadata() throws IOException {
    authorizationService.setReaders(NOTE_ID, Set.of("owner"));
    NotebookSocket socket = mock(NotebookSocket.class);

    notebookServer.onMessage(socket, new Message(OP.NOTE_REVISION)
        .withMsgId("get-revision")
        .put("noteId", NOTE_ID)
        .put("revisionId", revision.id)
        .toJson());
    notebookServer.onMessage(socket, new Message(OP.LIST_REVISION_HISTORY)
        .withMsgId("list-history")
        .put("noteId", NOTE_ID)
        .put("requestGroupId", "get-revision")
        .toJson());

    List<Message> denials = sentMessages(socket);
    assertEquals(2, denials.size());
    Message revisionDenial = denialFor(denials, OP.NOTE_REVISION);
    Message historyDenial = denialFor(denials, OP.LIST_REVISION_HISTORY);
    assertEquals("get-revision", revisionDenial.msgId);
    assertEquals("list-history", historyDenial.msgId);
    assertEquals(NOTE_ID, revisionDenial.data.get("noteId"));
    assertEquals(NOTE_ID, historyDenial.data.get("noteId"));
    assertEquals(revisionDenial.data.get("info"), historyDenial.data.get("info"));
    assertEquals("get-revision", revisionDenial.data.get("requestGroupId"));
    assertEquals("get-revision", historyDenial.data.get("requestGroupId"));
    verify(notebook, never()).listRevisionHistory(eq(NOTE_ID), eq(NOTE_PATH), any());
  }

  @Test
  void blankAndNonStringHistoryGroupsAreNotEchoed() throws IOException {
    authorizationService.setReaders(NOTE_ID, Set.of("owner"));
    NotebookSocket socket = mock(NotebookSocket.class);

    notebookServer.onMessage(socket, new Message(OP.LIST_REVISION_HISTORY)
        .withMsgId("blank-group")
        .put("noteId", NOTE_ID)
        .put("requestGroupId", "  ")
        .toJson());
    notebookServer.onMessage(socket, new Message(OP.LIST_REVISION_HISTORY)
        .withMsgId("non-string-group")
        .put("noteId", NOTE_ID)
        .put("requestGroupId", 42)
        .toJson());

    List<Message> denials = sentMessages(socket);
    assertEquals(2, denials.size());
    for (Message denial : denials) {
      assertEquals(OP.AUTH_INFO, denial.op);
      assertNull(denial.data.get("requestGroupId"));
    }
  }

  @Test
  void malformedHistoryRequestReturnsCorrelatedErrorThroughOnMessage() throws IOException {
    NotebookSocket socket = mock(NotebookSocket.class);

    notebookServer.onMessage(socket, new Message(OP.LIST_REVISION_HISTORY)
        .withMsgId("malformed-history").put("noteId", 42).toJson());

    assertEquals("malformed-history", onlySent(socket, OP.ERROR_INFO).msgId);
  }

  @Test
  void throwingHistoryServiceReturnsCorrelatedErrorThroughOnMessage() throws IOException {
    NotebookService throwingService = mock(NotebookService.class);
    when(throwingService.listRevisionHistory(eq(NOTE_ID), any(), any()))
        .thenThrow(new IOException("history failed"));
    notebookServer.setNotebookService(() -> throwingService);
    NotebookSocket socket = mock(NotebookSocket.class);

    notebookServer.onMessage(socket, new Message(OP.LIST_REVISION_HISTORY)
        .withMsgId("throwing-history").put("noteId", NOTE_ID).toJson());

    assertEquals("throwing-history", onlySent(socket, OP.ERROR_INFO).msgId);
  }

  @Test
  void historyRequestsWithoutMsgIdKeepLegacyRepliesUncorrelated() throws IOException {
    authorizationService.setReaders(NOTE_ID, Set.of("anonymous"));
    NotebookSocket socket = mock(NotebookSocket.class);

    notebookServer.onMessage(socket,
        new Message(OP.LIST_REVISION_HISTORY).put("noteId", NOTE_ID).toJson());

    String success = onlySentPayload(socket, OP.LIST_REVISION_HISTORY);
    assertNull(notebookServer.deserializeMessage(success).msgId);
    assertFalse(JsonParser.parseString(success).getAsJsonObject().has("msgId"));

    authorizationService.setReaders(NOTE_ID, Set.of("owner"));
    reset(socket);
    clearInvocations(notebook);
    notebookServer.onMessage(socket,
        new Message(OP.LIST_REVISION_HISTORY).put("noteId", NOTE_ID).toJson());

    String denial = onlySentPayload(socket, OP.AUTH_INFO);
    Message response = notebookServer.deserializeMessage(denial);
    assertNull(response.msgId);
    assertFalse(JsonParser.parseString(denial).getAsJsonObject().has("msgId"));
    assertEquals(OP.LIST_REVISION_HISTORY.name(), response.data.get("requestOp"));
    assertEquals(NOTE_ID, response.data.get("noteId"));
    assertNull(response.data.get("requestGroupId"));
    verify(notebook, never()).listRevisionHistory(eq(NOTE_ID), eq(NOTE_PATH), any());
  }

  private Message denialFor(List<Message> denials, OP requestOp) {
    return denials.stream()
        .filter(message -> requestOp.name().equals(message.data.get("requestOp")))
        .findFirst()
        .orElseThrow(() -> new AssertionError("missing denial for " + requestOp));
  }

  private List<Message> sentMessages(NotebookSocket socket) throws IOException {
    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket, atLeastOnce()).send(sent.capture());
    List<Message> messages = new ArrayList<>();
    for (String payload : sent.getAllValues()) {
      messages.add(notebookServer.deserializeMessage(payload));
    }
    return messages;
  }

  private String onlySentPayload(NotebookSocket socket, OP op) throws IOException {
    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket, atLeastOnce()).send(sent.capture());
    List<String> matches = new ArrayList<>();
    for (String payload : sent.getAllValues()) {
      if (notebookServer.deserializeMessage(payload).op == op) {
        matches.add(payload);
      }
    }
    assertEquals(1, matches.size());
    return matches.get(0);
  }

  private Message onlySent(NotebookSocket socket, OP op) throws IOException {
    return notebookServer.deserializeMessage(onlySentPayload(socket, op));
  }
}
