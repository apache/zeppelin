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

package org.apache.zeppelin.shell;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import jakarta.websocket.ClientEndpointConfig;
import jakarta.websocket.ClientEndpointConfig.Builder;
import jakarta.websocket.ClientEndpointConfig.Configurator;
import org.apache.zeppelin.interpreter.InterpreterContext;
import org.apache.zeppelin.interpreter.InterpreterException;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.shell.terminal.TerminalSocketTest;
import org.apache.zeppelin.user.SessionProof;
import org.eclipse.jetty.util.component.LifeCycle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import jakarta.websocket.ContainerProvider;
import jakarta.websocket.Session;
import jakarta.websocket.WebSocketContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalInterpreterTest extends BaseInterpreterTest {
  private TerminalInterpreter terminal;
  private InterpreterContext intpContext;
  private InterpreterResult result;
  private static final String EXECUTION_PROOF_KEY = "execution-proof-key";

  private String terminalChallenge;
  private String terminalProof;

  @Override
  @BeforeEach
  public void setUp() throws InterpreterException {
    TerminalSocketTest.ReceivedMsg.clear();
    Properties p = new Properties();
    intpContext = getIntpContext();
    intpContext.getAuthenticationInfo().setExecutionProofKey(EXECUTION_PROOF_KEY);

    terminal = new TerminalInterpreter(p);
    terminal.open();

    if (System.getProperty("os.name").startsWith("Windows")) {
      result = terminal.interpret("dir", intpContext);
    } else {
      result = terminal.interpret("ls", intpContext);
    }
    assertEquals(InterpreterResult.Code.SUCCESS, result.code());
    Matcher challengeMatcher = Pattern.compile("challenge=([A-Za-z0-9_-]+)")
        .matcher(intpContext.out.getOutputAt(0).toString());
    assertTrue(challengeMatcher.find());
    terminalChallenge = challengeMatcher.group(1);
    terminalProof = SessionProof.createTerminalProof(
        EXECUTION_PROOF_KEY, terminalChallenge, "noteId", "paragraphId");
  }

  @Override
  @AfterEach
  public void tearDown() throws InterpreterException {
    terminal.close();
  }

  @Test
  void testOnlyPublicTerminalChallengeIsPlacedInFragment() {
    String output = intpContext.out.getOutputAt(0).toString();

    assertTrue(output.contains("#noteId=noteId"));
    assertTrue(output.contains("challenge=" + terminalChallenge));
    assertFalse(output.contains("?noteId="));
    assertFalse(output.contains("token="));
    assertFalse(output.contains("proof="));
    assertFalse(output.contains(EXECUTION_PROOF_KEY));
  }

  @Test
  void testTerminalFailsClosedWithoutExecutionProofKey() throws InterpreterException {
    TerminalInterpreter interpreter = new TerminalInterpreter(new Properties());
    InterpreterContext context = getIntpContext();
    interpreter.open();
    try {
      InterpreterResult missingProofKeyResult = interpreter.interpret("ls", context);

      assertEquals(InterpreterResult.Code.ERROR, missingProofKeyResult.code());
      assertFalse(interpreter.terminalThreadIsRunning());
    } finally {
      interpreter.close();
    }
  }

  @Test
  void testTerminalFailsClosedWithoutExecutionOwner() throws InterpreterException {
    TerminalInterpreter interpreter = new TerminalInterpreter(new Properties());
    InterpreterContext context = getIntpContext();
    context.getAuthenticationInfo().setUser(null);
    context.getAuthenticationInfo().setExecutionProofKey(EXECUTION_PROOF_KEY);
    interpreter.open();
    try {
      InterpreterResult missingOwnerResult = interpreter.interpret("ls", context);

      assertEquals(InterpreterResult.Code.ERROR, missingOwnerResult.code());
      assertFalse(interpreter.terminalThreadIsRunning());
    } finally {
      interpreter.close();
    }
  }

  @Test
  void testInvalidCommand() throws Exception {
    verifyTerminalOutput("invalid_command\r", "invalid_command: command not found");
  }

  @Test
  void testValidCommand() throws Exception {
    verifyTerminalOutput("echo 'terminal_'verified\r", "terminal_verified");
  }

  private void verifyTerminalOutput(String command, String expected) throws Exception {
    WebSocketContainer container = ContainerProvider.getWebSocketContainer();
    try (Session session = container.connectToServer(TerminalSocketTest.class,
        getOriginRequestHeaderConfig(terminalOrigin()), terminalUri())) {
      session.getBasicRemote().sendText(new Gson().toJson(Map.of(
          "type", "TERMINAL_READY", "noteId", "noteId", "paragraphId", "paragraphId",
          "challenge", terminalChallenge, "proof", terminalProof)));
      await(() -> !TerminalSocketTest.ReceivedMsg.isEmpty());

      session.getBasicRemote().sendText(new Gson().toJson(Map.of(
          "type", "TERMINAL_COMMAND", "command", command)));
      await(() -> TerminalSocketTest.ReceivedMsg.stream()
          .map(message -> JsonParser.parseString(message).getAsJsonObject())
          .filter(message -> "TERMINAL_PRINT".equals(message.get("type").getAsString()))
          .map(message -> message.get("text").getAsString())
          .collect(Collectors.joining())
          .contains(expected));
    } finally {
      if (container instanceof LifeCycle) {
        ((LifeCycle) container).stop();
      }
    }
  }

  @Test
  void testInvalidOrigin() throws Exception {
    WebSocketContainer container = ContainerProvider.getWebSocketContainer();
    try {
      Exception failure = assertThrows(Exception.class,
          () -> container.connectToServer(TerminalSocketTest.class,
              getOriginRequestHeaderConfig("http://invalid-origin"), terminalUri()));
      assertTrue(failure.getMessage().contains("403"), failure.toString());
    } finally {
      if (container instanceof LifeCycle) {
        ((LifeCycle) container).stop();
      }
    }
  }

  private String terminalOrigin() {
    return "http://" + terminal.getTerminalHostIp() + ":" + terminal.getTerminalPort();
  }

  private URI terminalUri() {
    return URI.create("ws://" + terminal.getTerminalHostIp()
        + ":" + terminal.getTerminalPort() + "/terminal/");
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
      Thread.sleep(50);
    }
    assertTrue(condition.getAsBoolean(), "Timed out waiting for terminal output");
  }

  private static ClientEndpointConfig getOriginRequestHeaderConfig(String origin) {
    Configurator configurator = new Configurator() {
      @Override
      public void beforeRequest(Map<String, List<String>> headers) {
        headers.put("Origin", Arrays.asList(origin));
      }
    };
    ClientEndpointConfig clientEndpointConfig = Builder.create()
        .configurator(configurator)
        .build();
    return clientEndpointConfig;
  }
}
