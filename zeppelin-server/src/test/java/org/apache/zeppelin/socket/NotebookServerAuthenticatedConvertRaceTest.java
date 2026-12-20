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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.apache.commons.lang3.StringUtils;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.util.EntityUtils;
import org.apache.zeppelin.MiniZeppelinServer;
import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.rest.AbstractTestRestApi;
import org.apache.zeppelin.ticket.TicketContainer;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NotebookServerAuthenticatedConvertRaceTest extends AbstractTestRestApi {
  private static final String OWNER = "convert-owner";
  private static final String READER = "convert-reader";
  private static final String ATTACKER = "convert-attacker";
  private static final String SOURCE_MARKER = "private-source-marker";
  private static final String OUTPUT_MARKER = "private-output-marker";
  private static final String SHIRO =
      "[users]\n"
          + OWNER + " = password1, role1\n"
          + READER + " = password2, role1\n"
          + ATTACKER + " = password3, role1\n"
          + "[main]\n"
          + "sessionManager = org.apache.shiro.web.session.mgt.DefaultWebSessionManager\n"
          + "securityManager.sessionManager = $sessionManager\n"
          + "securityManager.sessionManager.globalSessionTimeout = 86400000\n"
          + "shiro.loginUrl = /api/login\n"
          + "[roles]\n"
          + "role1 = *\n"
          + "[urls]\n"
          + "/api/version = anon\n"
          + "/api/cluster/address = anon\n"
          + "/** = authc";

  private static MiniZeppelinServer zepServer;

  @BeforeAll
  static void init() throws Exception {
    zepServer = new MiniZeppelinServer(
        NotebookServerAuthenticatedConvertRaceTest.class.getSimpleName());
    zepServer.addConfigFile("shiro.ini", SHIRO);
    zepServer.addInterpreter("md");
    zepServer.copyBinDir();
    zepServer.start();
  }

  @AfterAll
  static void destroy() throws Exception {
    TicketContainer.instance.removeTicket(OWNER);
    TicketContainer.instance.removeTicket(READER);
    TicketContainer.instance.removeTicket(ATTACKER);
    zepServer.destroy();
  }

  @BeforeEach
  void setUp() {
    zConf = zepServer.getZeppelinConfiguration();
  }

  @Test
  void authenticatedNonReaderIsDeniedAndReaderKeepsTheResponseContract() throws Exception {
    Notebook notebook = zepServer.getService(Notebook.class);
    AuthorizationService authorization = zepServer.getService(AuthorizationService.class);
    NotebookServer server = zepServer.getService(NotebookServer.class);
    AuthenticationInfo owner = new AuthenticationInfo(OWNER);
    String noteId = createPrivateNote(notebook, authorization, owner,
        new HashSet<>(Arrays.asList(OWNER, READER)));
    try {
      assertGenericDenial(convert(server, ATTACKER, "password3", noteId));
      assertConverted(convert(server, READER, "password2", noteId));

      authorization.clearPermission(noteId);
      assertConverted(convert(server, ATTACKER, "password3", noteId));
    } finally {
      if (notebook.containsNoteById(noteId)) {
        notebook.removeNote(noteId, owner);
      }
    }
  }

  @Test
  void compatibilityHookFailsClosedOutsideAuthorizedDispatch() throws IOException {
    NotebookSocket socket = mock(NotebookSocket.class);

    assertThrows(IOException.class, () -> zepServer.getService(NotebookServer.class).convertNote(
        socket, new Message(OP.CONVERT_NOTE_NBFORMAT)
            .put("noteId", "direct-call")
            .put("noteName", "direct-call")));

    verify(socket, times(0)).send(anyString());
  }

  @Test
  void aclRevocationCannotCompleteInsideAnAdmittedConversion() throws Exception {
    Notebook notebook = zepServer.getService(Notebook.class);
    AuthorizationService authorization = zepServer.getService(AuthorizationService.class);
    NotebookServer server = zepServer.getService(NotebookServer.class);
    AuthenticationInfo owner = new AuthenticationInfo(OWNER);
    String noteId = createPrivateNote(notebook, authorization, owner,
        new HashSet<>(Arrays.asList(OWNER, READER)));
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch noteLoaded = new CountDownLatch(1);
    CountDownLatch resumeConversion = new CountDownLatch(1);
    AtomicReference<Thread> revokerThread = new AtomicReference<>();
    try {
      AuthenticatedTicket ticket = login(READER, "password2");
      NotebookSocket socket = mock(NotebookSocket.class);
      when(socket.getUser()).thenReturn(READER);
      server.setConversionTestHook(new NotebookServer.ConversionTestHook() {
        @Override
        public void afterNoteLoaded(String currentNoteId, Note note) throws IOException {
          noteLoaded.countDown();
          awaitLatch(resumeConversion);
        }
      });

      Future<?> conversion = executor.submit(() ->
          server.onMessage(socket, request(noteId, ticket).toJson()));
      assertTrue(noteLoaded.await(5, TimeUnit.SECONDS));
      Future<?> revocation = executor.submit(() -> {
        revokerThread.set(Thread.currentThread());
        authorization.setReaders(noteId, Collections.singleton(OWNER));
        return null;
      });
      await().atMost(Duration.ofSeconds(5)).until(() ->
          revokerThread.get() != null
              && (revokerThread.get().getState() == Thread.State.WAITING
                  || revokerThread.get().getState() == Thread.State.BLOCKED));
      assertFalse(revocation.isDone());

      resumeConversion.countDown();
      conversion.get(5, TimeUnit.SECONDS);
      revocation.get(5, TimeUnit.SECONDS);

      ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
      verify(socket, times(1)).send(response.capture());
      assertConverted(response.getValue());
      assertGenericDenial(convert(server, READER, "password2", noteId));
    } finally {
      server.setConversionTestHook(null);
      resumeConversion.countDown();
      executor.shutdownNow();
      TicketContainer.instance.removeTicket(READER);
      if (notebook.containsNoteById(noteId)) {
        notebook.removeNote(noteId, owner);
      }
    }
  }

  @Test
  void deletionCannotCompleteInsideAnAdmittedConversion() throws Exception {
    Notebook notebook = zepServer.getService(Notebook.class);
    AuthorizationService authorization = zepServer.getService(AuthorizationService.class);
    NotebookServer server = zepServer.getService(NotebookServer.class);
    AuthenticationInfo owner = new AuthenticationInfo(OWNER);
    String noteId = createPrivateNote(notebook, authorization, owner,
        new HashSet<>(Arrays.asList(OWNER, READER)));
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch noteLoaded = new CountDownLatch(1);
    CountDownLatch resumeConversion = new CountDownLatch(1);
    AtomicReference<Thread> removerThread = new AtomicReference<>();
    try {
      AuthenticatedTicket ticket = login(READER, "password2");
      NotebookSocket socket = mock(NotebookSocket.class);
      when(socket.getUser()).thenReturn(READER);
      server.setConversionTestHook(new NotebookServer.ConversionTestHook() {
        @Override
        public void afterNoteLoaded(String currentNoteId, Note note) throws IOException {
          noteLoaded.countDown();
          awaitLatch(resumeConversion);
        }
      });

      Future<?> conversion = executor.submit(() ->
          server.onMessage(socket, request(noteId, ticket).toJson()));
      assertTrue(noteLoaded.await(5, TimeUnit.SECONDS));
      Future<?> deletion = executor.submit(() -> {
        removerThread.set(Thread.currentThread());
        notebook.removeNote(noteId, owner);
        return null;
      });
      await().atMost(Duration.ofSeconds(5)).until(() ->
          removerThread.get() != null
              && !notebook.containsNoteById(noteId)
              && (removerThread.get().getState() == Thread.State.WAITING
                  || removerThread.get().getState() == Thread.State.BLOCKED));
      assertFalse(deletion.isDone());

      resumeConversion.countDown();
      conversion.get(5, TimeUnit.SECONDS);
      deletion.get(5, TimeUnit.SECONDS);

      ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
      verify(socket, times(1)).send(response.capture());
      assertConverted(response.getValue());
      assertGenericDenial(convert(server, READER, "password2", noteId));
    } finally {
      server.setConversionTestHook(null);
      resumeConversion.countDown();
      executor.shutdownNow();
      TicketContainer.instance.removeTicket(READER);
      if (notebook.containsNoteById(noteId)) {
        notebook.removeNote(noteId, owner);
      }
    }
  }

  @Test
  void completedDeletionBeforeAdmissionReturnsOnlyTheGenericDenial() throws Exception {
    Notebook notebook = zepServer.getService(Notebook.class);
    AuthorizationService authorization = zepServer.getService(AuthorizationService.class);
    NotebookServer server = zepServer.getService(NotebookServer.class);
    AuthenticationInfo owner = new AuthenticationInfo(OWNER);
    String noteId = createPrivateNote(notebook, authorization, owner,
        new HashSet<>(Arrays.asList(OWNER, READER)));
    ExecutorService executor = Executors.newSingleThreadExecutor();
    CountDownLatch beforeAuthorization = new CountDownLatch(1);
    CountDownLatch resumeConversion = new CountDownLatch(1);
    try {
      AuthenticatedTicket ticket = login(READER, "password2");
      NotebookSocket socket = mock(NotebookSocket.class);
      when(socket.getUser()).thenReturn(READER);
      server.setConversionTestHook(new NotebookServer.ConversionTestHook() {
        @Override
        public void beforeAuthorization(String currentNoteId) throws IOException {
          beforeAuthorization.countDown();
          awaitLatch(resumeConversion);
        }
      });

      Future<?> conversion = executor.submit(() ->
          server.onMessage(socket, request(noteId, ticket).toJson()));
      assertTrue(beforeAuthorization.await(5, TimeUnit.SECONDS));
      notebook.removeNote(noteId, owner);
      assertFalse(notebook.containsNoteById(noteId));
      resumeConversion.countDown();
      conversion.get(5, TimeUnit.SECONDS);

      ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
      verify(socket, times(1)).send(response.capture());
      assertGenericDenial(response.getValue());
    } finally {
      server.setConversionTestHook(null);
      resumeConversion.countDown();
      executor.shutdownNow();
      TicketContainer.instance.removeTicket(READER);
      if (notebook.containsNoteById(noteId)) {
        notebook.removeNote(noteId, owner);
      }
    }
  }

  @Test
  void existingNoteWithoutAnAuthorizationRecordIsDenied() throws Exception {
    Notebook notebook = zepServer.getService(Notebook.class);
    AuthorizationService authorization = zepServer.getService(AuthorizationService.class);
    NotebookServer server = zepServer.getService(NotebookServer.class);
    AuthenticationInfo owner = new AuthenticationInfo(OWNER);
    String noteId = createPrivateNote(notebook, authorization, owner,
        new HashSet<>(Arrays.asList(OWNER, READER)));
    try {
      authorization.removeNoteAuth(noteId);
      assertTrue(notebook.containsNoteById(noteId));

      assertGenericDenial(convert(server, READER, "password2", noteId));
    } finally {
      if (notebook.containsNoteById(noteId)) {
        notebook.removeNote(noteId, owner);
      }
    }
  }

  private String createPrivateNote(Notebook notebook, AuthorizationService authorization,
      AuthenticationInfo owner, Set<String> readers) throws Exception {
    String noteId = notebook.createNote(
        "/authenticated-convert-" + System.nanoTime(), "md", owner, true);
    notebook.processNote(noteId, note -> {
      Paragraph paragraph = note.addNewParagraph(owner);
      paragraph.setText("%md " + SOURCE_MARKER);
      paragraph.setResult(new InterpreterResult(
          InterpreterResult.Code.SUCCESS, OUTPUT_MARKER));
      notebook.saveNote(note, owner);
      assertTrue(note.toJson().contains(OUTPUT_MARKER));
      return null;
    });
    Set<String> ownerOnly = Collections.singleton(OWNER);
    authorization.setOwners(noteId, ownerOnly);
    authorization.setReaders(noteId, readers);
    authorization.setWriters(noteId, ownerOnly);
    authorization.setRunners(noteId, ownerOnly);
    return noteId;
  }

  private String convert(NotebookServer server, String user, String password, String noteId)
      throws Exception {
    TicketContainer.instance.removeTicket(user);
    AuthenticatedTicket ticket = login(user, password);
    NotebookSocket socket = mock(NotebookSocket.class);
    when(socket.getUser()).thenReturn(user);

    server.onMessage(socket, request(noteId, ticket).toJson());

    ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
    verify(socket, times(1)).send(response.capture());
    return response.getValue();
  }

  private Message request(String noteId, AuthenticatedTicket ticket) {
    Message request = new Message(OP.CONVERT_NOTE_NBFORMAT)
        .put("noteId", noteId)
        .put("noteName", "private-note");
    request.principal = ticket.principal;
    request.ticket = ticket.ticket;
    return request;
  }

  private AuthenticatedTicket login(String user, String password) throws Exception {
    try (CloseableHttpResponse response = httpGet("/security/ticket", user, password)) {
      assertEquals(200, response.getStatusLine().getStatusCode());
      JsonObject envelope = new JsonParser()
          .parse(EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8))
          .getAsJsonObject();
      JsonObject body = envelope.getAsJsonObject("body");
      assertNotNull(body);
      String principal = body.get("principal").getAsString();
      String ticket = body.get("ticket").getAsString();
      assertEquals(user, principal);
      assertFalse(StringUtils.isBlank(ticket));
      return new AuthenticatedTicket(principal, ticket);
    }
  }

  private void assertGenericDenial(String wire) {
    Message denied = zepServer.getService(NotebookServer.class).deserializeMessage(wire);
    assertEquals(OP.AUTH_INFO, denied.op);
    assertEquals(Collections.singletonMap(
        "info", "Insufficient privileges to convert note."), denied.data);
    assertFalse(wire.contains(SOURCE_MARKER));
    assertFalse(wire.contains(OUTPUT_MARKER));
    assertFalse(wire.contains(OWNER));
    assertFalse(wire.contains(READER));
  }

  private void assertConverted(String wire) {
    Message converted = zepServer.getService(NotebookServer.class).deserializeMessage(wire);
    assertEquals(OP.CONVERTED_NOTE_NBFORMAT, converted.op);
    assertEquals("private-note", converted.get("noteName"));
    assertNotNull(converted.get("nbformat"));
    assertTrue(wire.contains(SOURCE_MARKER));
  }

  private static void awaitLatch(CountDownLatch latch) throws IOException {
    try {
      if (!latch.await(5, TimeUnit.SECONDS)) {
        throw new IOException("Timed out waiting for conversion test barrier");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException(e);
    }
  }

  private static final class AuthenticatedTicket {
    private final String principal;
    private final String ticket;

    private AuthenticatedTicket(String principal, String ticket) {
      this.principal = principal;
      this.ticket = ticket;
    }
  }
}
