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

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.util.EntityUtils;
import org.apache.zeppelin.MiniZeppelinServer;
import org.apache.zeppelin.common.SessionInfo;
import org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.server.JsonResponse;
import org.apache.zeppelin.storage.ConfigStorage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import jakarta.ws.rs.core.Response.Status;

class SessionRestApiTest extends AbstractTestRestApi {
  Gson gson = new Gson();

  private MiniZeppelinServer zepServer;

  private void startServer(boolean authenticated, boolean publicNotebooks) throws Exception {
    zepServer = new MiniZeppelinServer(SessionRestApiTest.class.getSimpleName());
    zepServer.addInterpreter("md");
    if (authenticated) {
      zepServer.addConfigFile("shiro.ini", ZEPPELIN_SHIRO);
    }
    zConf = zepServer.getZeppelinConfiguration();
    zConf.setProperty(ConfVars.ZEPPELIN_NOTEBOOK_PUBLIC.getVarName(),
        Boolean.toString(publicNotebooks));
    zepServer.start(false, UUID.randomUUID().toString());
  }

  @AfterEach
  void destroy() throws Exception {
    zepServer.destroy();
  }

  @Test
  void testGetNotAvailableSession() throws Exception {
    startServer(false, true);
    try (CloseableHttpResponse get = httpGet("/session/testSession")) {
      assertEquals(Status.NOT_FOUND.getStatusCode(), get.getStatusLine().getStatusCode());
    }
  }

  @Test
  void testStartAndStopSession() throws Exception {
    startServer(false, true);
    String interpreter = "testInterpreter";
    SessionInfo info = createSession(interpreter, "", "");

    try (CloseableHttpResponse get = httpGet("/session?interpreter=" + interpreter)) {
      assertEquals(Status.OK.getStatusCode(), get.getStatusLine().getStatusCode());
    }

    try (CloseableHttpResponse get = httpGet("/session/" + info.getSessionId())) {
      assertEquals(Status.OK.getStatusCode(), get.getStatusLine().getStatusCode());
    }

    try (CloseableHttpResponse delete = httpDelete("/session/" + info.getSessionId())) {
      assertEquals(Status.OK.getStatusCode(), delete.getStatusLine().getStatusCode());
    }
  }

  @ParameterizedTest
  @CsvSource({"true, false", "true, true", "false, false", "false, true"})
  void testSessionNoteDefaultPermissions(boolean authenticated, boolean publicNotebooks)
      throws Exception {
    startServer(authenticated, publicNotebooks);
    String noteId = createSession("md", authenticated ? "user1" : "",
        authenticated ? "password2" : "").getNoteId();

    Set<String> owners = authenticated ? Set.of("user1") : Set.of();
    Set<String> grants = publicNotebooks ? Set.of() : owners;
    ConfigStorage storage = zepServer.getService(ConfigStorage.class);
    Map<String, Set<String>> permissions =
        storage.loadNotebookAuthorization().getAuthInfo().get(noteId);
    assertNotNull(permissions);
    assertEquals(owners, permissions.get("owners"));
    assertEquals(grants, permissions.get("readers"));
    assertEquals(grants, permissions.get("writers"));
    assertEquals(grants, permissions.get("runners"));

    AuthorizationService authorization = zepServer.getService(AuthorizationService.class);
    assertTrue(authorization.isOwner(Set.of(authenticated ? "user1" : "anonymous"), noteId));
    Set<String> otherUser = Set.of("user2");
    boolean shared = !authenticated || publicNotebooks;
    assertEquals(!authenticated, authorization.isOwner(otherUser, noteId));
    assertEquals(shared, authorization.hasReadPermission(otherUser, noteId));
    assertEquals(shared, authorization.hasWritePermission(otherUser, noteId));
    assertEquals(shared, authorization.hasRunPermission(otherUser, noteId));
  }

  private SessionInfo createSession(String interpreter, String user, String password)
      throws IOException {
    try (CloseableHttpResponse post = httpPost("/session?interpreter=" + interpreter, "", user,
        password)) {
      assertEquals(Status.OK.getStatusCode(), post.getStatusLine().getStatusCode());
      Type responseType = new TypeToken<JsonResponse<SessionInfo>>() { }.getType();
      JsonResponse<SessionInfo> response = gson.fromJson(
          EntityUtils.toString(post.getEntity(), StandardCharsets.UTF_8), responseType);
      return response.getBody();
    }
  }
}
