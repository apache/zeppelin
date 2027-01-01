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

import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.util.EntityUtils;
import org.apache.zeppelin.MiniZeppelinServer;
import org.apache.zeppelin.common.SessionInfo;
import org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.server.JsonResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static jakarta.ws.rs.core.Response.Status.NOT_FOUND;
import static jakarta.ws.rs.core.Response.Status.OK;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AuthenticatedSessionRestApiTest extends AbstractTestRestApi {
  private static final Type SESSION_RESPONSE = new TypeToken<JsonResponse<SessionInfo>>() { }
      .getType();
  private static final Type SESSION_LIST_RESPONSE =
      new TypeToken<JsonResponse<List<SessionInfo>>>() { }.getType();
  private static MiniZeppelinServer zeppelin;

  @BeforeAll
  static void start() throws Exception {
    zeppelin = new MiniZeppelinServer(AuthenticatedSessionRestApiTest.class.getSimpleName());
    zeppelin.addConfigFile("shiro.ini", ZEPPELIN_SHIRO);
    zeppelin.addInterpreter("md");
    zeppelin.getZeppelinConfiguration().setProperty(
        ConfVars.ZEPPELIN_NOTEBOOK_PUBLIC.getVarName(), "false");
    zeppelin.getZeppelinConfiguration().setProperty(
        ConfVars.ZEPPELIN_OWNER_ROLE.getVarName(), "admin");
    zeppelin.start();
  }

  @AfterAll
  static void stop() throws Exception {
    zeppelin.destroy();
  }

  @Test
  void sessionOperationsAreLimitedToTheirCreator() throws IOException {
    zConf = zeppelin.getZeppelinConfiguration();
    String owner = "user1";
    String ownerPassword = "password2";
    // Both users have role2. Session ownership is tied to the principal.
    String otherUser = "user3";
    String otherPassword = "password4";
    SessionInfo ownedSession = createSession(owner, ownerPassword);
    SessionInfo otherSession = createSession(otherUser, otherPassword);
    String ownedSessionPath = "/session/" + ownedSession.getSessionId();
    String otherSessionPath = "/session/" + otherSession.getSessionId();
    AuthorizationService authorization = zeppelin.getService(AuthorizationService.class);
    assertEquals(Set.of(owner), authorization.getOwners(ownedSession.getNoteId()));
    assertEquals(Set.of(otherUser), authorization.getOwners(otherSession.getNoteId()));

    assertEquals(Set.of(ownedSession.getSessionId()), listedSessions("/session", owner, ownerPassword));
    assertEquals(Set.of(otherSession.getSessionId()),
        listedSessions("/session", otherUser, otherPassword));
    assertEquals(Set.of(ownedSession.getSessionId()),
        listedSessions("/session?interpreter=md", owner, ownerPassword));
    assertEquals(Set.of(otherSession.getSessionId()),
        listedSessions("/session?interpreter=md", otherUser, otherPassword));
    assertEquals(Set.of(), listedSessions("/session?interpreter=shell", owner, ownerPassword));

    try (CloseableHttpResponse response = httpGet(ownedSessionPath, otherUser, otherPassword)) {
      assertEquals(NOT_FOUND.getStatusCode(), response.getStatusLine().getStatusCode());
    }
    try (CloseableHttpResponse response = httpDelete(otherSessionPath, owner, ownerPassword)) {
      assertEquals(NOT_FOUND.getStatusCode(), response.getStatusLine().getStatusCode());
    }
    try (CloseableHttpResponse response = httpGet(otherSessionPath, otherUser, otherPassword)) {
      assertEquals(OK.getStatusCode(), response.getStatusLine().getStatusCode());
      JsonResponse<SessionInfo> result = AbstractRestApi.GSON.fromJson(
          EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8), SESSION_RESPONSE);
      assertEquals(otherSession.getNoteId(), result.getBody().getNoteId());
    }
    assertEquals(Set.of(otherUser), authorization.getOwners(otherSession.getNoteId()));

    assertEquals(Set.of(ownedSession.getSessionId(), otherSession.getSessionId()),
        listedSessions("/session", "admin", "password1"));
    try (CloseableHttpResponse response = httpGet(ownedSessionPath, "admin", "password1")) {
      assertEquals(OK.getStatusCode(), response.getStatusLine().getStatusCode());
    }
    try (CloseableHttpResponse response = httpDelete(otherSessionPath, "admin", "password1")) {
      assertEquals(OK.getStatusCode(), response.getStatusLine().getStatusCode());
    }
    try (CloseableHttpResponse response = httpGet(otherSessionPath, otherUser, otherPassword)) {
      assertEquals(NOT_FOUND.getStatusCode(), response.getStatusLine().getStatusCode());
    }
    try (CloseableHttpResponse response = httpDelete(otherSessionPath, otherUser, otherPassword)) {
      assertEquals(NOT_FOUND.getStatusCode(), response.getStatusLine().getStatusCode());
    }
    assertEquals(Set.of(), listedSessions("/session", otherUser, otherPassword));
    try (CloseableHttpResponse response = httpDelete(ownedSessionPath, owner, ownerPassword)) {
      assertEquals(OK.getStatusCode(), response.getStatusLine().getStatusCode());
    }
  }

  private SessionInfo createSession(String user, String password) throws IOException {
    try (CloseableHttpResponse response = httpPost("/session?interpreter=md", "", user, password)) {
      assertEquals(OK.getStatusCode(), response.getStatusLine().getStatusCode());
      JsonResponse<SessionInfo> result = AbstractRestApi.GSON.fromJson(
          EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8), SESSION_RESPONSE);
      return result.getBody();
    }
  }

  private Set<String> listedSessions(String path, String user, String password) throws IOException {
    try (CloseableHttpResponse response = httpGet(path, user, password)) {
      assertEquals(OK.getStatusCode(), response.getStatusLine().getStatusCode());
      JsonResponse<List<SessionInfo>> result = AbstractRestApi.GSON.fromJson(
          EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8), SESSION_LIST_RESPONSE);
      return result.getBody().stream().map(SessionInfo::getSessionId).collect(Collectors.toSet());
    }
  }
}
