/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to you under the Apache License, Version 2.0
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import jakarta.websocket.CloseReason;
import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.SendHandler;
import jakarta.websocket.SendResult;
import jakarta.websocket.Session;
import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteInfo;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.service.NotebookService;
import org.apache.zeppelin.service.ServiceCallback;
import org.apache.zeppelin.service.ServiceContext;
import org.apache.zeppelin.ticket.TicketContainer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class NotebookServerTicketTest {
  private static final String JOB_MANAGER_PAGE = "JOB_MANAGER_PAGE";

  @Test
  void keepsReadableNoteSubscriptionWhenBindingTicketWithDifferentRoles() throws IOException {
    verifyRoleChangeSubscription("subscribed-note", true, true);
  }

  @Test
  void removesUnreadableNoteSubscriptionBeforeBindingTicketWithDifferentRoles()
      throws IOException {
    verifyRoleChangeSubscription("subscribed-note", false, false);
  }

  @Test
  void removesJobManagerSubscriptionBeforeBindingTicketWithDifferentRoles()
      throws IOException {
    verifyRoleChangeSubscription(JOB_MANAGER_PAGE, true, false);
  }

  @Test
  void invalidPingSendsLogoutOnceClosesNormallyAndPurgesSocketMaps() throws Exception {
    String principal = "expired-user";
    TicketContainer.Entry expired = mock(TicketContainer.Entry.class);
    when(expired.getPrincipal()).thenReturn(principal);
    when(expired.getTicket()).thenReturn("expired-ticket");
    TicketContainer ticketContainer = mock(TicketContainer.class);

    Session session = mock(Session.class);
    RemoteEndpoint.Async asyncRemote = mock(RemoteEndpoint.Async.class);
    when(session.getId()).thenReturn("expired-session");
    when(session.getAsyncRemote()).thenReturn(asyncRemote);
    NotebookSocket conn = new NotebookSocket(session, Collections.emptyMap(), ticketContainer);
    conn.bindTicket(expired);
    conn.setUser(principal);

    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    when(zConf.isAnonymousAllowed()).thenReturn(false);
    AuthorizationService authorizationService = mock(AuthorizationService.class);
    ConnectionManager connectionManager = new ConnectionManager(authorizationService, zConf);
    connectionManager.addConnection(conn);
    connectionManager.addUserConnection(principal, conn);
    connectionManager.addNoteConnection("private-note", conn);

    NotebookServer notebookServer = new NotebookServer();
    notebookServer.setZeppelinConfiguration(zConf);
    notebookServer.setTicketContainer(ticketContainer);
    notebookServer.setConnectionManager(connectionManager);
    notebookServer.setAuthorizationService(authorizationService);

    Message ping = new Message(OP.PING);
    ping.principal = principal;
    ping.ticket = "expired-ticket";
    notebookServer.onMessage(conn, ping.toJson());
    notebookServer.onMessage(conn, ping.toJson());

    ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<SendHandler> completion = ArgumentCaptor.forClass(SendHandler.class);
    verify(asyncRemote).sendText(payload.capture(), completion.capture());
    assertTrue(payload.getValue().contains("SESSION_LOGOUT"));
    assertNull(conn.getAuthenticatedTicket());
    assertFalse(connectionManager.connectedSockets.contains(conn));
    assertNull(connectionManager.getAssociatedNoteId(conn));
    assertNull(connectionManager.userSocketMap.get(principal));
    verify(session, never()).close(any(CloseReason.class));

    completion.getValue().onResult(new SendResult());

    ArgumentCaptor<CloseReason> closeReason = ArgumentCaptor.forClass(CloseReason.class);
    verify(session).close(closeReason.capture());
    assertEquals(CloseReason.CloseCodes.NORMAL_CLOSURE,
        closeReason.getValue().getCloseCode());
  }

  @Test
  void noteListUsesEachSocketsExactRoleSnapshotForTheSamePrincipal() throws Exception {
    String principal = "multi-session-user";
    TicketContainer.Entry adminTicket = mock(TicketContainer.Entry.class);
    when(adminTicket.getPrincipal()).thenReturn(principal);
    when(adminTicket.getRoles()).thenReturn(Set.of("admin"));
    TicketContainer.Entry viewerTicket = mock(TicketContainer.Entry.class);
    when(viewerTicket.getPrincipal()).thenReturn(principal);
    when(viewerTicket.getRoles()).thenReturn(Set.of("viewer"));

    NotebookSocket adminSocket = mock(NotebookSocket.class);
    when(adminSocket.getAuthenticatedTicket()).thenReturn(adminTicket);
    when(adminSocket.sendIfBoundTo(eq(adminTicket), anyString())).thenReturn(true);
    NotebookSocket viewerSocket = mock(NotebookSocket.class);
    when(viewerSocket.getAuthenticatedTicket()).thenReturn(viewerTicket);
    when(viewerSocket.sendIfBoundTo(eq(viewerTicket), anyString())).thenReturn(true);

    AuthorizationService authorizationService = mock(AuthorizationService.class);
    Set<String> adminIdentity = Set.of(principal, "admin");
    Set<String> viewerIdentity = Set.of(principal, "viewer");
    when(authorizationService.isReaderForDelivery("shared-note", adminIdentity)).thenReturn(true);
    when(authorizationService.isReaderForDelivery("admin-note", adminIdentity)).thenReturn(true);
    when(authorizationService.isReaderForDelivery("shared-note", viewerIdentity)).thenReturn(true);
    when(authorizationService.isReaderForDelivery("admin-note", viewerIdentity)).thenReturn(false);
    when(authorizationService.getPermissionGeneration()).thenReturn(7L);
    doAnswer(invocation ->
        ((AuthorizationService.PermissionAction<?>) invocation.getArgument(1)).run())
        .when(authorizationService).runIfPermissionGeneration(eq(7L), any());

    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    ConnectionManager connectionManager = new ConnectionManager(authorizationService, zConf);
    connectionManager.addUserConnection(principal, adminSocket);
    connectionManager.addUserConnection(principal, viewerSocket);

    Notebook notebook = mock(Notebook.class);
    when(notebook.getNotesInfo(any())).thenAnswer(invocation -> {
      @SuppressWarnings("unchecked")
      java.util.function.Predicate<String> filter = invocation.getArgument(0);
      return List.of(
          new NoteInfo("shared-note", "/shared"),
          new NoteInfo("admin-note", "/admin"))
          .stream().filter(note -> filter.test(note.getId())).collect(Collectors.toList());
    });

    NotebookServer notebookServer = new NotebookServer();
    notebookServer.setAuthorizationService(authorizationService);
    notebookServer.setConnectionManager(connectionManager);
    notebookServer.setNotebook(() -> notebook);

    notebookServer.broadcastNoteListUpdate();

    ArgumentCaptor<String> adminPayload = ArgumentCaptor.forClass(String.class);
    verify(adminSocket).sendIfBoundTo(eq(adminTicket), adminPayload.capture());
    assertTrue(adminPayload.getValue().contains("shared-note"));
    assertTrue(adminPayload.getValue().contains("admin-note"));

    ArgumentCaptor<String> viewerPayload = ArgumentCaptor.forClass(String.class);
    verify(viewerSocket).sendIfBoundTo(eq(viewerTicket), viewerPayload.capture());
    assertTrue(viewerPayload.getValue().contains("shared-note"));
    assertFalse(viewerPayload.getValue().contains("admin-note"));
  }

  @Test
  void committedCreateStillRefreshesCurrentPeersAfterInitiatorRotates() throws Exception {
    TicketContainer.Entry creatorTicket = ticket("creator", "creator-ticket", "writer");
    TicketContainer.Entry replacementTicket =
        ticket("creator", "replacement-ticket", "writer");
    TicketContainer.Entry peerTicket = ticket("peer", "peer-ticket", "reader");
    TicketContainer ticketContainer = mock(TicketContainer.class);
    when(ticketContainer.authenticate("creator", "creator-ticket")).thenReturn(creatorTicket);

    AtomicReference<TicketContainer.Entry> creatorBinding = new AtomicReference<>();
    NotebookSocket creator = mock(NotebookSocket.class);
    when(creator.getUser()).thenReturn("creator");
    when(creator.getAuthenticatedTicket()).thenAnswer(invocation -> creatorBinding.get());
    when(creator.acceptsTicket(creatorTicket)).thenReturn(true);
    doAnswer(invocation -> {
      creatorBinding.set(invocation.getArgument(0));
      return null;
    }).when(creator).bindTicket(any(TicketContainer.Entry.class));
    doAnswer(invocation -> {
      if (invocation.getArgument(0) != creatorBinding.get()) {
        return false;
      }
      ((Runnable) invocation.getArgument(1)).run();
      return invocation.getArgument(0) == creatorBinding.get();
    }).when(creator).runIfBoundTo(any(TicketContainer.Entry.class), any(Runnable.class));
    when(creator.sendIfBoundTo(any(TicketContainer.Entry.class), anyString()))
        .thenAnswer(invocation -> invocation.getArgument(0) == creatorBinding.get());

    NotebookSocket peer = mock(NotebookSocket.class);
    when(peer.getAuthenticatedTicket()).thenReturn(peerTicket);
    when(peer.sendIfBoundTo(eq(peerTicket), anyString())).thenReturn(true);

    AuthorizationService authorizationService = mock(AuthorizationService.class);
    when(authorizationService.getPermissionGeneration()).thenReturn(17L);
    when(authorizationService.isReaderForDelivery(anyString(), any())).thenReturn(true);
    doAnswer(invocation ->
        ((AuthorizationService.PermissionAction<?>) invocation.getArgument(1)).run())
        .when(authorizationService).runIfPermissionGeneration(eq(17L), any());
    doAnswer(invocation ->
        ((AuthorizationService.PermissionAction<?>) invocation.getArgument(2)).run())
        .when(authorizationService).runIfReader(any(), anyString(), any());

    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    when(zConf.isAnonymousAllowed()).thenReturn(false);
    ConnectionManager connectionManager = new ConnectionManager(authorizationService, zConf);
    connectionManager.addUserConnection("creator", creator);
    connectionManager.addUserConnection("peer", peer);

    Note committed = new Note();
    committed.setId("committed-note");
    committed.setPath("/committed");
    Notebook notebook = mock(Notebook.class);
    when(notebook.getNotesInfo(any())).thenReturn(List.of(new NoteInfo(committed)));
    NotebookService notebookService = mock(NotebookService.class);
    AtomicReference<ServiceCallback<Note>> callback = new AtomicReference<>();
    AtomicReference<ServiceContext> callbackContext = new AtomicReference<>();
    doAnswer(invocation -> {
      callbackContext.set(invocation.getArgument(3));
      callback.set(invocation.getArgument(4));
      return committed.getId();
    }).when(notebookService).createNote(
        eq("/committed"), eq("md"), eq(true), any(ServiceContext.class), any());

    NotebookServer notebookServer = new NotebookServer();
    notebookServer.setZeppelinConfiguration(zConf);
    notebookServer.setTicketContainer(ticketContainer);
    notebookServer.setConnectionManager(connectionManager);
    notebookServer.setAuthorizationService(authorizationService);
    notebookServer.setNotebook(() -> notebook);
    notebookServer.setNotebookService(() -> notebookService);

    Message create = new Message(OP.NEW_NOTE)
        .put("name", "/committed")
        .put("defaultInterpreterGroup", "md");
    create.principal = "creator";
    create.ticket = "creator-ticket";
    notebookServer.onMessage(creator, create.toJson());
    assertTrue(callback.get() != null);

    creator.bindTicket(replacementTicket);
    callback.get().onSuccess(committed, callbackContext.get());

    verify(creator, never()).sendIfBoundTo(eq(creatorTicket), anyString());
    assertNull(connectionManager.getAssociatedNoteId(creator));
    ArgumentCaptor<String> peerPayload = ArgumentCaptor.forClass(String.class);
    verify(peer).sendIfBoundTo(eq(peerTicket), peerPayload.capture());
    assertTrue(peerPayload.getValue().contains("NOTES_INFO"));
    assertTrue(peerPayload.getValue().contains("committed-note"));
  }

  private TicketContainer.Entry ticket(String principal, String ticket, String role) {
    TicketContainer.Entry entry = mock(TicketContainer.Entry.class);
    when(entry.getPrincipal()).thenReturn(principal);
    when(entry.getTicket()).thenReturn(ticket);
    when(entry.getRoles()).thenReturn(Set.of(role));
    return entry;
  }

  @Test
  void dropsSnapshottedBroadcastAfterUnreadableRoleReplacement() throws Exception {
    verifySnapshottedBroadcastAfterRoleReplacement(false, false);
  }

  @Test
  void deliversSnapshottedBroadcastAfterReadableRoleReplacement() throws Exception {
    verifySnapshottedBroadcastAfterRoleReplacement(true, false);
  }

  @Test
  void dropsSnapshottedPersonalizedUpdateAfterUnreadableRoleReplacement() throws Exception {
    verifySnapshottedBroadcastAfterRoleReplacement(false, true);
  }

  @Test
  void deliversSnapshottedPersonalizedUpdateAfterReadableRoleReplacement() throws Exception {
    verifySnapshottedBroadcastAfterRoleReplacement(true, true);
  }

  private void verifySnapshottedBroadcastAfterRoleReplacement(
      boolean canRead, boolean personalized) throws Exception {
    String principal = "role-change-test";
    String oldTicket = "old-ticket";
    String replacementTicket = "replacement-ticket";
    String noteId = "subscribed-note";
    TicketContainer.Entry current = mock(TicketContainer.Entry.class);
    when(current.getPrincipal()).thenReturn(principal);
    when(current.getTicket()).thenReturn(oldTicket);
    when(current.getRoles()).thenReturn(Set.of("reader", "revoked-role"));
    TicketContainer.Entry replacement = mock(TicketContainer.Entry.class);
    when(replacement.getPrincipal()).thenReturn(principal);
    when(replacement.getTicket()).thenReturn(replacementTicket);
    when(replacement.getRoles()).thenReturn(Set.of("reader"));
    TicketContainer ticketContainer = mock(TicketContainer.class);
    when(ticketContainer.authenticate(principal, replacementTicket)).thenReturn(replacement);
    when(ticketContainer.canReplace(current, replacement)).thenReturn(true);
    doAnswer(invocation -> {
      ((Runnable) invocation.getArgument(2)).run();
      return true;
    }).when(ticketContainer).runIfValid(anyString(), anyString(), any(Runnable.class));

    Session session = mock(Session.class);
    RemoteEndpoint.Async asyncRemote = mock(RemoteEndpoint.Async.class);
    when(session.getId()).thenReturn("role-change-session");
    when(session.getAsyncRemote()).thenReturn(asyncRemote);
    NotebookSocket conn = spy(
        new NotebookSocket(session, Collections.emptyMap(), ticketContainer));
    conn.bindTicket(current);
    conn.setUser(principal);

    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    AuthorizationService authorizationService = mock(AuthorizationService.class);
    when(authorizationService.getPermissionGeneration()).thenReturn(11L);
    doAnswer(invocation ->
        ((AuthorizationService.PermissionAction<?>) invocation.getArgument(1)).run())
        .when(authorizationService).runIfPermissionGeneration(eq(11L), any());
    SnapshotPausingConnectionManager connectionManager =
        new SnapshotPausingConnectionManager(authorizationService, zConf);
    Set<String> userAndRoles = Set.of(principal, "reader");
    when(authorizationService.hasReadPermission(userAndRoles, noteId)).thenReturn(canRead);
    doAnswer(invocation -> canRead
        && ((AuthorizationService.PermissionAction<?>) invocation.getArgument(2)).run())
        .when(authorizationService).runIfReader(eq(userAndRoles), eq(noteId), any());
    connectionManager.addNoteConnection(noteId, conn);
    if (personalized) {
      connectionManager.addUserConnection(principal, conn);
    }

    NotebookServer notebookServer = new NotebookServer();
    notebookServer.setZeppelinConfiguration(zConf);
    notebookServer.setTicketContainer(ticketContainer);
    notebookServer.setConnectionManager(connectionManager);
    notebookServer.setAuthorizationService(authorizationService);

    ExecutorService executor = Executors.newSingleThreadExecutor();
    Future<?> broadcast = executor.submit(() -> {
      if (personalized) {
        connectionManager.multicastToUser(principal, noteId, new Message(OP.PARAGRAPH));
      } else {
        connectionManager.broadcast(noteId, new Message(OP.NOTE));
      }
    });
    try {
      assertTrue(connectionManager.snapshotTaken.await(5, TimeUnit.SECONDS));

      Message ping = new Message(OP.PING);
      ping.principal = principal;
      ping.ticket = replacementTicket;
      notebookServer.onMessage(conn, ping.toJson());

      assertEquals(canRead ? noteId : null, connectionManager.getAssociatedNoteId(conn));
      assertFalse(conn.hasDifferentRoles(replacement));
      connectionManager.resumeBroadcast.countDown();
      broadcast.get(5, TimeUnit.SECONDS);
    } finally {
      connectionManager.resumeBroadcast.countDown();
      executor.shutdownNow();
    }

    if (canRead) {
      verify(conn).sendIfBoundTo(eq(replacement), anyString());
      verify(asyncRemote).sendText(anyString(), any(SendHandler.class));
    } else {
      verify(conn, never()).sendIfBoundTo(eq(replacement), anyString());
      verify(asyncRemote, never()).sendText(anyString(), any(SendHandler.class));
    }
  }

  private void verifyRoleChangeSubscription(
      String noteId, boolean canRead, boolean keepsSubscription) throws IOException {
    String principal = "role-change-test";
    String ticket = "replacement-ticket";
    TicketContainer.Entry replacement = mock(TicketContainer.Entry.class);
    when(replacement.getPrincipal()).thenReturn(principal);
    when(replacement.getTicket()).thenReturn(ticket);
    when(replacement.getRoles()).thenReturn(Collections.singleton("reader"));
    TicketContainer ticketContainer = mock(TicketContainer.class);
    when(ticketContainer.authenticate(principal, ticket)).thenReturn(replacement);

    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    when(zConf.isAnonymousAllowed()).thenReturn(false);
    AuthorizationService authorizationService = mock(AuthorizationService.class);
    when(authorizationService.getPermissionGeneration()).thenReturn(13L);
    doAnswer(invocation ->
        ((AuthorizationService.PermissionAction<?>) invocation.getArgument(1)).run())
        .when(authorizationService).runIfPermissionGeneration(eq(13L), any());
    ConnectionManager connectionManager = spy(new ConnectionManager(authorizationService, zConf));
    NotebookServer notebookServer = new NotebookServer();
    notebookServer.setZeppelinConfiguration(zConf);
    notebookServer.setTicketContainer(ticketContainer);
    notebookServer.setConnectionManager(connectionManager);
    notebookServer.setAuthorizationService(authorizationService);
    NotebookSocket conn = mock(NotebookSocket.class);
    AtomicReference<TicketContainer.Entry> boundTicket = new AtomicReference<>();
    when(conn.getUser()).thenReturn(principal);
    when(conn.getAuthenticatedTicket()).thenAnswer(invocation -> boundTicket.get());
    when(conn.acceptsTicket(replacement)).thenReturn(true);
    when(conn.hasDifferentRoles(replacement)).thenReturn(true);
    doAnswer(invocation -> {
      boundTicket.set(invocation.getArgument(0));
      return null;
    }).when(conn).bindTicket(any(TicketContainer.Entry.class));
    doAnswer(invocation -> {
      TicketContainer.Entry expected = invocation.getArgument(0);
      if (boundTicket.get() != expected) {
        return false;
      }
      ((Runnable) invocation.getArgument(1)).run();
      return boundTicket.get() == expected;
    }).when(conn).runIfBoundTo(any(TicketContainer.Entry.class), any(Runnable.class));
    when(conn.sendIfBoundTo(eq(replacement), anyString())).thenReturn(true);
    connectionManager.addNoteConnection(noteId, conn);
    connectionManager.addUserConnection(principal, conn);
    Set<String> userAndRoles = Set.of(principal, "reader");
    when(authorizationService.hasReadPermission(userAndRoles, noteId)).thenReturn(canRead);
    doAnswer(invocation -> canRead
        && ((AuthorizationService.PermissionAction<?>) invocation.getArgument(2)).run())
        .when(authorizationService).runIfReader(eq(userAndRoles), eq(noteId), any());

    Message message = new Message(OP.PING);
    message.principal = principal;
    message.ticket = ticket;
    notebookServer.onMessage(conn, message.toJson());

    if (keepsSubscription) {
      verify(connectionManager, never()).removeNoteConnection(noteId, conn);
      verify(conn).bindTicket(replacement);
    } else {
      InOrder binding = inOrder(conn, connectionManager);
      binding.verify(conn).bindTicket(replacement);
      binding.verify(connectionManager).removeNoteConnection(noteId, conn);
    }
    assertEquals(keepsSubscription ? noteId : null,
        connectionManager.getAssociatedNoteId(conn));
    if (JOB_MANAGER_PAGE.equals(noteId)) {
      verify(authorizationService, never()).hasReadPermission(userAndRoles, noteId);
    } else {
      verify(authorizationService).hasReadPermission(userAndRoles, noteId);
    }
    verify(authorizationService).setRoles(principal, replacement.getRoles(), false);
    verify(conn).acceptsTicket(replacement);

    clearInvocations(conn);
    connectionManager.multicastToUser(
        principal, noteId, new Message(OP.PARAGRAPH).put("paragraph", "payload"));
    if (keepsSubscription) {
      verify(conn).sendIfBoundTo(eq(replacement), anyString());
    } else {
      verify(conn, never()).sendIfBoundTo(eq(replacement), anyString());
    }
  }

  private static class SnapshotPausingConnectionManager extends ConnectionManager {
    private final CountDownLatch snapshotTaken = new CountDownLatch(1);
    private final CountDownLatch resumeBroadcast = new CountDownLatch(1);

    SnapshotPausingConnectionManager(
        AuthorizationService authorizationService, ZeppelinConfiguration zConf) {
      super(authorizationService, zConf);
    }

    @Override
    protected String serializeMessage(Message message) {
      snapshotTaken.countDown();
      try {
        if (!resumeBroadcast.await(5, TimeUnit.SECONDS)) {
          throw new AssertionError("Timed out waiting to resume broadcast");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError("Interrupted while waiting to resume broadcast", e);
      }
      return super.serializeMessage(message);
    }
  }
}
