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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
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
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.SendHandler;
import jakarta.websocket.Session;
import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.ticket.TicketContainer;
import org.junit.jupiter.api.Test;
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
    SnapshotPausingConnectionManager connectionManager =
        new SnapshotPausingConnectionManager(authorizationService, zConf);
    Set<String> userAndRoles = Set.of(principal, "reader");
    when(authorizationService.hasReadPermission(userAndRoles, noteId)).thenReturn(canRead);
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
      verify(conn).send(anyString());
      verify(asyncRemote).sendText(anyString(), any(SendHandler.class));
    } else {
      verify(conn, never()).send(anyString());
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
    ConnectionManager connectionManager = spy(new ConnectionManager(authorizationService, zConf));
    NotebookServer notebookServer = new NotebookServer();
    notebookServer.setZeppelinConfiguration(zConf);
    notebookServer.setTicketContainer(ticketContainer);
    notebookServer.setConnectionManager(connectionManager);
    notebookServer.setAuthorizationService(authorizationService);
    NotebookSocket conn = mock(NotebookSocket.class);
    when(conn.getUser()).thenReturn(principal);
    when(conn.acceptsTicket(replacement)).thenReturn(true);
    when(conn.hasDifferentRoles(replacement)).thenReturn(true);
    connectionManager.addNoteConnection(noteId, conn);
    connectionManager.addUserConnection(principal, conn);
    Set<String> userAndRoles = Set.of(principal, "reader");
    when(authorizationService.hasReadPermission(userAndRoles, noteId)).thenReturn(canRead);

    Message message = new Message(OP.PING);
    message.principal = principal;
    message.ticket = ticket;
    notebookServer.onMessage(conn, message.toJson());

    if (keepsSubscription) {
      verify(connectionManager, never()).removeNoteConnection(noteId, conn);
      verify(conn).bindTicket(replacement);
    } else {
      InOrder binding = inOrder(connectionManager, conn);
      binding.verify(connectionManager).removeNoteConnection(noteId, conn);
      binding.verify(conn).bindTicket(replacement);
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
      verify(conn).send(anyString());
    } else {
      verify(conn, never()).send(anyString());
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
