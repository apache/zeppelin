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

package org.apache.zeppelin.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response.Status;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.util.EntityUtils;
import org.apache.zeppelin.MiniZeppelinServer;
import org.apache.zeppelin.common.SessionInfo;
import org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.server.JsonResponse;
import org.apache.zeppelin.service.AuthenticationService;
import org.apache.zeppelin.service.SessionManagerService;
import org.apache.zeppelin.storage.ConfigStorage;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SessionRestApiTest extends AbstractTestRestApi {

  private final Gson gson = new Gson();
  private static MiniZeppelinServer zepServer;
  private static org.apache.zeppelin.conf.ZeppelinConfiguration serverConf;
  private static Notebook notebook;
  private static InterpreterSettingManager interpreterSettingManager;
  private static ConfigStorage storage;

  @BeforeAll
  static void init() throws Exception {
    zepServer = new MiniZeppelinServer(SessionRestApiTest.class.getSimpleName());
    zepServer.copyBinDir();
    zepServer.addInterpreter("md");
    zepServer.addConfigFile("shiro.ini", ZEPPELIN_SHIRO);
    serverConf = zepServer.getZeppelinConfiguration();
    serverConf.setProperty(ConfVars.ZEPPELIN_NOTEBOOK_PUBLIC.getVarName(), "false");
    zepServer.start(false, UUID.randomUUID().toString());
    notebook = zepServer.getService(Notebook.class);
    interpreterSettingManager = zepServer.getService(InterpreterSettingManager.class);
    storage = zepServer.getService(ConfigStorage.class);
  }

  @AfterAll
  static void destroy() throws Exception {
    zepServer.destroy();
  }

  @BeforeEach
  void setUp() {
    zConf = serverConf;
  }

  @Test
  void testGetNotAvailableSession() throws Exception {
    try (CloseableHttpResponse get =
             httpGet("/session/testSession", "user1", "password2")) {
      assertEquals(Status.NOT_FOUND.getStatusCode(), get.getStatusLine().getStatusCode());
    }
  }

  @Test
  void testAuthenticatedPrivateSessionLifecycle() throws Exception {
    String user = "user1";
    String password = "password2";
    SessionInfo info = createSession("md", user, password);

    Set<String> owners = Set.of("user1");
    Map<String, Set<String>> permissions =
        storage.loadNotebookAuthorization().getAuthInfo().get(info.getNoteId());
    assertNotNull(permissions);
    assertEquals(owners, permissions.get("owners"));
    assertEquals(owners, permissions.get("readers"));
    assertEquals(owners, permissions.get("writers"));
    assertEquals(owners, permissions.get("runners"));

    AuthorizationService authorization = zepServer.getService(AuthorizationService.class);
    assertTrue(authorization.isOwner(Set.of("user1"), info.getNoteId()));
    Set<String> otherUser = Set.of("user2");
    assertFalse(authorization.isOwner(otherUser, info.getNoteId()));
    assertFalse(authorization.hasReadPermission(otherUser, info.getNoteId()));
    assertFalse(authorization.hasWritePermission(otherUser, info.getNoteId()));
    assertFalse(authorization.hasRunPermission(otherUser, info.getNoteId()));

    assertTrue(hasNote(info.getNoteId()));
    runMarkdownInSession(notebook, info, user, password);
    assertNotNull(interpreterSettingManager.getInterpreterGroupById(info.getSessionId()));

    try (CloseableHttpResponse deniedDelete =
             httpDelete("/session/" + info.getSessionId(), "user2", "password3")) {
      assertEquals(Status.FORBIDDEN.getStatusCode(),
          deniedDelete.getStatusLine().getStatusCode());
    }
    assertTrue(hasNote(info.getNoteId()));
    assertTrue(storage.loadNotebookAuthorization().getAuthInfo().containsKey(info.getNoteId()));
    assertNotNull(interpreterSettingManager.getInterpreterGroupById(info.getSessionId()));

    try (CloseableHttpResponse delete =
             httpDelete("/session/" + info.getSessionId(), user, password)) {
      assertEquals(Status.OK.getStatusCode(), delete.getStatusLine().getStatusCode());
    }
    assertFalse(hasNote(info.getNoteId()));
    assertFalse(storage.loadNotebookAuthorization().getAuthInfo().containsKey(info.getNoteId()));
    assertNull(interpreterSettingManager.getInterpreterGroupById(info.getSessionId()));
  }

  @Test
  void testLegacyDescriptorsAndInjectConstructor() throws Exception {
    Constructor<SessionRestApi> legacyConstructor = SessionRestApi.class.getConstructor(
        Notebook.class, InterpreterSettingManager.class,
        org.apache.zeppelin.conf.ZeppelinConfiguration.class);
    assertNull(legacyConstructor.getAnnotation(Inject.class));

    Constructor<SessionRestApi> injectConstructor = SessionRestApi.class.getConstructor(
        Notebook.class, InterpreterSettingManager.class,
        org.apache.zeppelin.conf.ZeppelinConfiguration.class, AuthenticationService.class);
    assertNotNull(injectConstructor.getAnnotation(Inject.class));

    Method legacyCreate = SessionManagerService.class.getMethod("createSession", String.class);
    assertEquals(SessionInfo.class, legacyCreate.getReturnType());
    Method legacyStop = SessionManagerService.class.getMethod("stopSession", String.class);
    assertEquals(void.class, legacyStop.getReturnType());
  }

  private void runMarkdownInSession(
      Notebook notebook, SessionInfo info, String user, String password) throws Exception {
    Paragraph paragraph = notebook.processNote(info.getNoteId(), note -> {
      Paragraph created = note.addNewParagraph(new AuthenticationInfo(user));
      created.setText("%md\nhello");
      return created;
    });

    String path = "/notebook/run/" + info.getNoteId() + "/" + paragraph.getId()
        + "?sessionId=" + info.getSessionId();
    try (CloseableHttpResponse run = httpPost(path, "", user, password)) {
      assertEquals(Status.OK.getStatusCode(), run.getStatusLine().getStatusCode());
      Type responseType = new TypeToken<Map<String, Object>>() { }.getType();
      Map<String, Object> response = gson.fromJson(
          EntityUtils.toString(run.getEntity(), StandardCharsets.UTF_8), responseType);
      assertEquals("OK", response.get("status"));
      assertEquals("SUCCESS", ((Map<?, ?>) response.get("body")).get("code"));
    }
  }

  private boolean hasNote(String noteId) {
    return notebook.getNotesInfo().stream().anyMatch(note -> noteId.equals(note.getId()));
  }

  private SessionInfo createSession(String interpreter, String user, String password)
      throws IOException {
    try (CloseableHttpResponse post = httpPost(
        "/session?interpreter=" + interpreter, "", user, password)) {
      assertEquals(Status.OK.getStatusCode(), post.getStatusLine().getStatusCode());
      Type responseType = new TypeToken<JsonResponse<SessionInfo>>() { }.getType();
      JsonResponse<SessionInfo> response = gson.fromJson(
          EntityUtils.toString(post.getEntity(), StandardCharsets.UTF_8), responseType);
      return response.getBody();
    }
  }
}
