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

package org.apache.zeppelin.service.assistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.apache.zeppelin.user.Credentials;
import org.apache.zeppelin.user.UsernamePassword;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AssistantModuleTest {

  @TempDir
  Path directory;
  private final Credentials credentials = new Credentials();
  private final List<String> headers = new CopyOnWriteArrayList<>();
  private final Set<String> roles = Set.of("reader");
  private final AuthenticationInfo alice = new AuthenticationInfo("alice");
  private final AuthenticationInfo bob = new AuthenticationInfo("bob");
  private HttpServer server;

  @BeforeEach
  void startProvider() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/v1/responses", request -> {
      try {
        headers.add(request.getRequestHeaders().getFirst("Authorization"));
        request.getRequestBody().readAllBytes();
        byte[] response = ("event: response.completed\n"
            + "data: {\"type\":\"response.completed\",\"sequence_number\":1,\"response\":{}}\n\n")
            .getBytes(StandardCharsets.UTF_8);
        request.getResponseHeaders().set("Content-Type", "text/event-stream");
        request.sendResponseHeaders(200, response.length);
        request.getResponseBody().write(response);
      } finally {
        request.close();
      }
    });
    server.start();
  }

  @AfterEach
  void stopProvider() {
    server.stop(0);
  }

  private AssistantModule module(boolean personalKeys, String sharedKey) throws IOException {
    var notebook = mock(Notebook.class);
    when(notebook.processNote(eq("note"), any())).thenAnswer(invocation ->
        ((Notebook.NoteProcessor<?>) invocation.getArgument(1)).process(new Note()));
    var authorization = mock(AuthorizationService.class);
    when(authorization.isReader("note", roles)).thenReturn(true);
    return new AssistantModule(true, "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
        sharedKey, personalKeys, credentials, "test-model", directory.toString(),
        notebook, null, authorization);
  }

  private void setKey(AuthenticationInfo user, String key) {
    credentials.putAssistantKey(user.getUser(), new UsernamePassword("api", key));
  }

  private int send(Assistant assistant, Conversation conversation, AuthenticationInfo user)
      throws Exception {
    var results = new ArrayList<Integer>();
    assistant.sendMessage("note", conversation.getId(), "hello", user, roles, (type, payload) -> {
      if (type == AssistantEventType.RUN_COMPLETED) {
        results.add(200);
      }
      if (type == AssistantEventType.RUN_FAILED) {
        results.add(((AssistantEventPayload.RunFailed) payload).error.status);
      }
    }).get(15, TimeUnit.SECONDS);
    assertEquals(1, results.size());
    return results.get(0);
  }

  @Test
  void usesTheSenderKeyAndPicksUpChangesOnTheNextRun() throws Exception {
    setKey(alice, "first-key");
    setKey(bob, "second-key");
    try (var module = module(true, "")) {
      var assistant = module.assistant;
      var first = assistant.createConversation("note", "first", alice, roles);
      var second = assistant.createConversation("note", "second", bob, roles);
      assertEquals(403, send(assistant, first, bob));
      assertTrue(headers.isEmpty());
      assertEquals(200, send(assistant, first, alice));
      assertEquals(200, send(assistant, second, bob));
      setKey(alice, "rotated-key");
      assertEquals(200, send(assistant, first, alice));
      credentials.removeCredentialEntity("alice", Credentials.ASSISTANT_ENTITY);
      assertEquals(428, send(assistant, first, alice));
      assertEquals(List.of("Bearer first-key", "Bearer second-key", "Bearer rotated-key"), headers);
      String history = Files.readString(directory.resolve("note").resolve(first.getId() + ".json"));
      assertFalse(history.contains("first-key"));
      assertFalse(history.contains("rotated-key"));
    }
  }

  @Test
  void anonymousUsersCannotUseAStoredKey() throws Exception {
    var anonymous = AuthenticationInfo.ANONYMOUS;
    setKey(anonymous, "unused-key");
    try (var module = module(true, "")) {
      var conversation = Conversation.create("note", "title", anonymous.getUser());
      module.repository.create(conversation);
      assertEquals(403, send(module.assistant, conversation, anonymous));
      assertTrue(headers.isEmpty());
    }
  }

  @Test
  void missingKeyDoesNotUseTheServerKeyOrSaveThePrompt() throws Exception {
    try (var module = module(true, "shared-key")) {
      var assistant = module.assistant;
      var conversation = assistant.createConversation("note", "title", alice, roles);
      assertEquals(428, send(assistant, conversation, alice));
      assertTrue(headers.isEmpty());
      assertTrue(assistant.getConversation("note", conversation.getId(), roles)
          .getMessages().isEmpty());
    }
  }

  @Test
  void sharedModeStillRequiresAndReusesTheServerKey() throws Exception {
    try (var disabled = module(false, "")) {
      assertTrue(disabled.assistant instanceof DisabledAssistant);
    }
    setKey(alice, "ignored-key");
    try (var module = module(false, "shared-key")) {
      var assistant = module.assistant;
      var conversation = assistant.createConversation("note", "title", alice, roles);
      assertEquals(200, send(assistant, conversation, alice));
      assertEquals(200, send(assistant, conversation, alice));
      assertEquals(List.of("Bearer shared-key", "Bearer shared-key"), headers);
    }
  }
}
