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

package org.apache.zeppelin.shell.terminal.websocket;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import org.apache.zeppelin.shell.terminal.TerminalAuthorizationRegistry;
import org.apache.zeppelin.shell.terminal.TerminalManager;
import org.apache.zeppelin.shell.terminal.TerminalSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.websocket.CloseReason;
import jakarta.websocket.CloseReason.CloseCodes;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.OnClose;
import jakarta.websocket.OnError;
import jakarta.websocket.OnMessage;
import jakarta.websocket.OnOpen;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpoint;
import java.io.IOException;
import java.util.Map;

@ServerEndpoint(value = "/")
public class TerminalSocket {
  public static final String AUTHORIZATION_REGISTRY_PROPERTY = "zeppelin.terminal.authorization";

  private static final Logger LOGGER = LoggerFactory.getLogger(TerminalSocket.class);
  private static final Gson GSON = new Gson();
  private static final long AUTHORIZATION_IDLE_TIMEOUT_MILLIS = 10_000;
  private static final long TERMINAL_IDLE_TIMEOUT_MILLIS = 60 * 60 * 1000;

  private final TerminalManager terminalManager = TerminalManager.getInstance();
  private TerminalAuthorizationRegistry authorizationRegistry;
  private TerminalSession terminalSession;
  private Session webSocketSession;
  private String noteId;
  private String paragraphId;

  @OnOpen
  public void onWebSocketConnect(Session session, EndpointConfig config) {
    webSocketSession = session;
    authorizationRegistry = (TerminalAuthorizationRegistry)
        config.getUserProperties().get(AUTHORIZATION_REGISTRY_PROPERTY);
    session.setMaxIdleTimeout(AUTHORIZATION_IDLE_TIMEOUT_MILLIS);
  }

  @OnMessage
  public void onWebSocketText(String message) {
    Map<String, String> fields;
    try {
      fields = GSON.fromJson(message, new TypeToken<Map<String, String>>() {}.getType());
    } catch (JsonParseException e) {
      closeConnection(CloseCodes.VIOLATED_POLICY);
      return;
    }

    String type = fields == null ? null : fields.get("type");
    if (type == null) {
      closeConnection(CloseCodes.VIOLATED_POLICY);
      return;
    }
    if (terminalSession == null) {
      authorize(type, fields);
      return;
    }

    switch (type) {
      case "TERMINAL_COMMAND":
        terminalSession.onCommand(fields.get("command"));
        break;
      case "TERMINAL_RESIZE":
        terminalSession.onTerminalResize(fields.get("columns"), fields.get("rows"));
        break;
      default:
        closeConnection(CloseCodes.VIOLATED_POLICY);
    }
  }

  private void authorize(String type, Map<String, String> fields) {
    String requestedNoteId = fields.get("noteId");
    String requestedParagraphId = fields.get("paragraphId");
    if (!"TERMINAL_READY".equals(type) || authorizationRegistry == null
        || !authorizationRegistry.claim(
            fields.get("challenge"), fields.get("proof"), requestedNoteId, requestedParagraphId)) {
      closeConnection(CloseCodes.VIOLATED_POLICY);
      return;
    }
    webSocketSession.setMaxIdleTimeout(TERMINAL_IDLE_TIMEOUT_MILLIS);
    try {
      terminalSession = new TerminalSession(webSocketSession);
    } catch (IOException e) {
      LOGGER.warn("Unable to start terminal session", e);
      closeConnection(CloseCodes.UNEXPECTED_CONDITION);
      return;
    }
    terminalManager.addTerminalSession(this, terminalSession);
    noteId = requestedNoteId;
    paragraphId = requestedParagraphId;
    terminalManager.onWebSocketConnect(noteId, paragraphId);
  }

  @OnClose
  public void onWebSocketClose(CloseReason reason) {
    if (terminalSession != null) {
      terminalManager.onWebSocketClose(this, noteId, paragraphId);
    }
  }

  @OnError
  public void onWebSocketError(Throwable cause) {
    if (terminalSession != null) {
      LOGGER.warn("Terminal WebSocket error", cause);
      terminalManager.onWebSocketError(this, noteId, paragraphId);
    }
  }

  private void closeConnection(CloseCodes code) {
    if (webSocketSession == null || !webSocketSession.isOpen()) {
      return;
    }
    try {
      webSocketSession.close(new CloseReason(code, "Terminal session closed"));
    } catch (IOException e) {
      LOGGER.debug("Unable to close terminal WebSocket", e);
    }
  }
}
