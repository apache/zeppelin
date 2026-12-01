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

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;

import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.ticket.TicketContainer;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class NotebookServerTicketTest {

  @Test
  void removesNoteSubscriptionsBeforeBindingTicketWithDifferentRoles() {
    String principal = "role-change-test";
    String ticket = "replacement-ticket";
    TicketContainer.Entry replacement = mock(TicketContainer.Entry.class);
    when(replacement.getPrincipal()).thenReturn(principal);
    when(replacement.getTicket()).thenReturn(ticket);
    when(replacement.getRoles()).thenReturn(Collections.singleton("reader"));
    TicketContainer ticketContainer = mock(TicketContainer.class);
    when(ticketContainer.authenticate(principal, ticket)).thenReturn(replacement);

    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    when(zConf.isAnonymousAllowed()).thenReturn(true);
    ConnectionManager connectionManager = mock(ConnectionManager.class);
    NotebookServer notebookServer = new NotebookServer();
    notebookServer.setZeppelinConfiguration(zConf);
    notebookServer.setTicketContainer(ticketContainer);
    notebookServer.setConnectionManager(connectionManager);
    NotebookSocket conn = mock(NotebookSocket.class);
    when(conn.getUser()).thenReturn(principal);
    when(conn.acceptsTicket(replacement)).thenReturn(true);
    when(conn.hasDifferentRoles(replacement)).thenReturn(true);

    Message message = new Message(OP.PING);
    message.principal = principal;
    message.ticket = ticket;
    notebookServer.onMessage(conn, message.toJson());

    InOrder binding = inOrder(connectionManager, conn);
    binding.verify(connectionManager).removeConnectionFromAllNote(conn);
    binding.verify(conn).bindTicket(replacement);
    verify(conn).acceptsTicket(replacement);
  }
}
