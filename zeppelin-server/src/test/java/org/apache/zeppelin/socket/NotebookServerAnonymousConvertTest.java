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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.HashSet;

import org.apache.zeppelin.MiniZeppelinServer;
import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.ticket.TicketContainer;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NotebookServerAnonymousConvertTest {
  private static final String OWNER = "anonymous-convert-owner";
  private static final String REQUESTER = "anonymous-convert-requester";
  private static final String SOURCE_MARKER = "anonymous-convert-source";

  private static MiniZeppelinServer zepServer;

  @BeforeAll
  static void init() throws Exception {
    zepServer = new MiniZeppelinServer(NotebookServerAnonymousConvertTest.class.getSimpleName());
    zepServer.addInterpreter("md");
    zepServer.copyBinDir();
    zepServer.start();
  }

  @AfterAll
  static void destroy() throws Exception {
    TicketContainer.instance.removeTicket(REQUESTER);
    zepServer.destroy();
  }

  @Test
  void anonymousModeUsesTheRegularWebSocketReadPolicy() throws Exception {
    Notebook notebook = zepServer.getService(Notebook.class);
    AuthorizationService authorization = zepServer.getService(AuthorizationService.class);
    NotebookServer server = zepServer.getService(NotebookServer.class);
    AuthenticationInfo owner = new AuthenticationInfo(OWNER);
    String noteId = notebook.createNote(
        "/anonymous-convert-" + System.nanoTime(), "md", owner, true);
    try {
      notebook.processNote(noteId, note -> {
        Paragraph paragraph = note.addNewParagraph(owner);
        paragraph.setText("%md " + SOURCE_MARKER);
        notebook.saveNote(note, owner);
        return null;
      });
      authorization.setOwners(noteId, Collections.singleton("somebody-else"));
      authorization.setReaders(noteId, Collections.singleton("somebody-else"));
      authorization.setWriters(noteId, Collections.singleton("somebody-else"));
      authorization.setRunners(noteId, Collections.singleton("somebody-else"));
      assertFalse(authorization.isReader(noteId, Collections.singleton(REQUESTER)));
      TicketContainer.Entry ticket =
          TicketContainer.instance.getTicketEntry(REQUESTER, new HashSet<>());
      NotebookSocket socket = mock(NotebookSocket.class);
      when(socket.getUser()).thenReturn(REQUESTER);
      Message request = new Message(OP.CONVERT_NOTE_NBFORMAT)
          .put("noteId", noteId)
          .put("noteName", "anonymous-note");
      request.principal = REQUESTER;
      request.ticket = ticket.getTicket();

      server.onMessage(socket, request.toJson());

      ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
      verify(socket, times(1)).send(response.capture());
      Message denied = server.deserializeMessage(response.getValue());
      assertEquals(OP.AUTH_INFO, denied.op);
      assertFalse(response.getValue().contains(SOURCE_MARKER));

      authorization.clearPermission(noteId);
      assertTrue(authorization.isReader(noteId, Collections.singleton(REQUESTER)));
      NotebookSocket publicSocket = mock(NotebookSocket.class);
      when(publicSocket.getUser()).thenReturn(REQUESTER);
      server.onMessage(publicSocket, request.toJson());

      ArgumentCaptor<String> publicResponse = ArgumentCaptor.forClass(String.class);
      verify(publicSocket, times(1)).send(publicResponse.capture());
      Message converted = server.deserializeMessage(publicResponse.getValue());
      assertEquals(OP.CONVERTED_NOTE_NBFORMAT, converted.op);
      assertEquals("anonymous-note", converted.get("noteName"));
      assertTrue(converted.get("nbformat").toString().contains(SOURCE_MARKER));
    } finally {
      TicketContainer.instance.removeTicket(REQUESTER);
      if (notebook.containsNoteById(noteId)) {
        notebook.removeNote(noteId, owner);
      }
    }
  }
}
