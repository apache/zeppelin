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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Set;

import jakarta.websocket.CloseReason;
import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.SendHandler;
import jakarta.websocket.Session;

import org.apache.zeppelin.ticket.TicketContainer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NotebookSocketTest {
  private final Session broadcastSession = mock(Session.class);
  private final RemoteEndpoint.Async broadcastRemote = mock(RemoteEndpoint.Async.class);
  private final TicketContainer tickets = mock(TicketContainer.class);
  private final TicketContainer.Entry ticket = mock(TicketContainer.Entry.class);
  private NotebookSocket socket;

  @BeforeEach
  void setUp() {
    when(broadcastSession.getId()).thenReturn("websocket-session");
    when(broadcastSession.getAsyncRemote()).thenReturn(broadcastRemote);
    when(ticket.getPrincipal()).thenReturn("alice");
    when(ticket.getTicket()).thenReturn("ticket");
    socket = new NotebookSocket(broadcastSession, Collections.emptyMap(), tickets);
    socket.bindTicket(ticket);
  }

  @Test
  void dropsBroadcastAfterTicketBecomesInvalid() throws Exception {
    when(tickets.runIfValid(eq("alice"), eq("ticket"), any(Runnable.class)))
        .thenReturn(false);

    socket.send("sensitive update");

    verify(broadcastRemote, never()).sendText(any(), any(SendHandler.class));
  }

  @Test
  void sendsBroadcastWhileTicketRemainsValid() throws Exception {
    doAnswer(invocation -> {
      ((Runnable) invocation.getArgument(2)).run();
      return true;
    }).when(tickets).runIfValid(eq("alice"), eq("ticket"), any(Runnable.class));

    socket.send("update");

    verify(broadcastRemote).sendText(eq("update"), any(SendHandler.class));
  }

  @Test
  void detectsReplacementTicketWithDifferentRoles() {
    TicketContainer.Entry replacement = mock(TicketContainer.Entry.class);
    when(ticket.getRoles()).thenReturn(Set.of("reader", "writer"));
    when(replacement.getRoles()).thenReturn(Set.of("reader"));

    assertTrue(socket.hasDifferentRoles(replacement));
  }

  @Test
  void keepsSubscriptionsForReplacementTicketWithSameRoles() {
    TicketContainer.Entry replacement = mock(TicketContainer.Entry.class);
    when(ticket.getRoles()).thenReturn(Set.of("reader"));
    when(replacement.getRoles()).thenReturn(Set.of("reader"));

    assertFalse(socket.hasDifferentRoles(replacement));
  }

  @Test
  void changesTicketGenerationOnlyWhenBindingANewEntry() {
    long initialGeneration = socket.getTicketGeneration();

    socket.bindTicket(ticket);

    assertEquals(initialGeneration, socket.getTicketGeneration());
    socket.bindTicket(mock(TicketContainer.Entry.class));
    assertEquals(initialGeneration + 1, socket.getTicketGeneration());
  }

  @Test
  void sendPingWritesEmptyPingFrameToBasicRemote() throws IOException {
    Session session = mock(Session.class);
    RemoteEndpoint.Basic basicRemote = mock(RemoteEndpoint.Basic.class);
    when(session.getId()).thenReturn("session-1");
    when(session.getBasicRemote()).thenReturn(basicRemote);
    NotebookSocket notebookSocket = new NotebookSocket(session, Collections.emptyMap());

    notebookSocket.sendPing();

    verify(basicRemote).sendPing(any(ByteBuffer.class));
  }

  @Test
  void sendPingSwallowsIOExceptionFromDeadSession() throws IOException {
    Session session = mock(Session.class);
    RemoteEndpoint.Basic basicRemote = mock(RemoteEndpoint.Basic.class);
    when(session.getId()).thenReturn("session-2");
    when(session.getBasicRemote()).thenReturn(basicRemote);
    doThrow(new IOException("session already closed"))
        .when(basicRemote).sendPing(any(ByteBuffer.class));
    NotebookSocket notebookSocket = new NotebookSocket(session, Collections.emptyMap());

    assertDoesNotThrow(notebookSocket::sendPing);
  }

  @Test
  void sendPingCountsUnansweredPingsAndPongResetsCount() {
    Session session = mock(Session.class);
    when(session.getId()).thenReturn("session-3");
    when(session.getBasicRemote()).thenReturn(mock(RemoteEndpoint.Basic.class));
    NotebookSocket notebookSocket = new NotebookSocket(session, Collections.emptyMap());

    notebookSocket.sendPing();
    notebookSocket.sendPing();
    assertEquals(2, notebookSocket.getPingsSinceLastPong());

    notebookSocket.onPong();
    assertEquals(0, notebookSocket.getPingsSinceLastPong());
  }

  @Test
  void failedPingStillCountsAsUnanswered() throws IOException {
    Session session = mock(Session.class);
    RemoteEndpoint.Basic basicRemote = mock(RemoteEndpoint.Basic.class);
    when(session.getId()).thenReturn("session-4");
    when(session.getBasicRemote()).thenReturn(basicRemote);
    doThrow(new IOException("broken pipe")).when(basicRemote).sendPing(any(ByteBuffer.class));
    NotebookSocket notebookSocket = new NotebookSocket(session, Collections.emptyMap());

    notebookSocket.sendPing();

    assertEquals(1, notebookSocket.getPingsSinceLastPong());
  }

  @Test
  void closeSwallowsIOException() throws IOException {
    Session session = mock(Session.class);
    when(session.getId()).thenReturn("session-5");
    doThrow(new IOException("already closed"))
        .when(session).close(any(CloseReason.class));
    NotebookSocket notebookSocket = new NotebookSocket(session, Collections.emptyMap());

    assertDoesNotThrow(() -> notebookSocket.close(
        new CloseReason(CloseReason.CloseCodes.GOING_AWAY, "test")));
  }
}
