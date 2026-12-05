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

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.zeppelin.MiniZeppelinServer;
import org.apache.zeppelin.interpreter.InterpreterOption;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

class InterpreterRestartShiroAuthorizationTest extends AbstractTestRestApi {
  private static final String SHIRO_WITH_CUSTOM_INTERPRETER_OPERATORS =
      "[users]\n" +
          "operator = operator-password, operator_role\n" +
          "analyst = analyst-password, analyst_role\n" +
          "named-operator = named-password, analyst_role\n" +
          "[main]\n" +
          "anyofrolesuser = org.apache.zeppelin.utils.AnyOfRolesUserAuthorizationFilter\n" +
          "sessionManager = org.apache.shiro.web.session.mgt.DefaultWebSessionManager\n" +
          "securityManager.sessionManager = $sessionManager\n" +
          "shiro.loginUrl = /api/login\n" +
          "[roles]\n" +
          "operator_role = *\n" +
          "analyst_role = *\n" +
          "[urls]\n" +
          "/api/version = anon\n" +
          "/api/cluster/address = anon\n" +
          "/api/interpreter/setting/restart/** = authc\n" +
          "/api/interpreter/** = authc, anyofrolesuser[operator_role, named-operator]\n" +
          "/** = authc";

  private static MiniZeppelinServer zepServer;
  private static String settingId;

  @BeforeAll
  static void init() throws Exception {
    zepServer = new MiniZeppelinServer(
        InterpreterRestartShiroAuthorizationTest.class.getSimpleName());
    zepServer.addConfigFile("shiro.ini", SHIRO_WITH_CUSTOM_INTERPRETER_OPERATORS);
    zepServer.copyBinDir();
    zepServer.addInterpreter("md");
    zepServer.start();
    InterpreterSetting setting = zepServer.getService(InterpreterSettingManager.class)
        .createNewSetting("restart", "md", new ArrayList<>(),
            new InterpreterOption(InterpreterOption.SHARED, InterpreterOption.SHARED),
            new HashMap<>());
    settingId = setting.getId();
  }

  @AfterAll
  static void destroy() throws Exception {
    zepServer.destroy();
  }

  @BeforeEach
  void setUp() {
    zConf = zepServer.getZeppelinConfiguration();
  }

  @Test
  void settingNamedRestartUsesTopLevelGlobalRouteForCustomOperator() throws IOException {
    assertEquals("restart", settingId);
    try (CloseableHttpResponse response = httpPut(
        "/interpreter/restart/" + settingId, "",
        "operator", "operator-password")) {
      assertThat(response, isAllowed());
    }
  }

  @Test
  void ordinaryAuthenticatedRoleCannotUseGlobalRestartEndpoint() throws IOException {
    try (CloseableHttpResponse response = httpPut(
        "/interpreter/restart/" + settingId, "",
        "analyst", "analyst-password")) {
      assertThat(response, isForbidden());
    }
  }

  @Test
  void explicitlyConfiguredUserCanUseGlobalRestartEndpoint() throws IOException {
    try (CloseableHttpResponse response = httpPut(
        "/interpreter/restart/" + settingId, "",
        "named-operator", "named-password")) {
      assertThat(response, isAllowed());
    }
  }

  @Test
  void noteRestartUrlRemainsAvailableToOrdinaryAuthenticatedRoles() throws IOException {
    try (CloseableHttpResponse response = httpPut(
        "/interpreter/setting/restart/" + settingId, "{}",
        "analyst", "analyst-password")) {
      assertThat(response, isBadRequest());
    }
  }
}
