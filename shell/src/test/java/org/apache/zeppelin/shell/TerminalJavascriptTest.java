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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.io.Resources;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import javax.script.ScriptEngine;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TerminalJavascriptTest {
  private static final String CHALLENGE =
      "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

  private ScriptEngine engine;

  @BeforeEach
  void setUp() throws Exception {
    try {
      Class<?> factoryClass =
          Class.forName("jdk.nashorn.api.scripting.NashornScriptEngineFactory");
      Object factory = factoryClass.getDeclaredConstructor().newInstance();
      Method getScriptEngine = factoryClass.getMethod("getScriptEngine", String[].class);
      engine = (ScriptEngine) getScriptEngine.invoke(
          factory, (Object) new String[] {"--language=es6"});
    } catch (ClassNotFoundException e) {
      Assumptions.assumeTrue(false, "The terminal JavaScript test requires JDK 11 Nashorn");
    }
    assertNotNull(engine, "The terminal JavaScript test requires JDK 11 Nashorn");
    engine.eval(browserPreamble());
    engine.eval(Resources.toString(
        Resources.getResource("html/js/index.js"), StandardCharsets.UTF_8));
  }

  @Test
  void htermReadyRequestsAuthorizationAndCreatesOnlyOneWebSocket() throws Exception {
    engine.eval("window.onload(); t.onTerminalReady()");

    assertEquals(1, number("postedMessages.length"));
    assertTrue(bool("postedMessages[0].message.type === 'ZEPPELIN_TERMINAL_AUTH_REQUEST'"));
    assertTrue(bool("postedMessages[0].message.noteId === 'note'"));
    assertTrue(bool("postedMessages[0].message.paragraphId === 'paragraph'"));
    assertTrue(bool("postedMessages[0].message.challenge === challenge"));
    assertFalse(bool("'proof' in postedMessages[0].message"));
    assertFalse(bool("'ticket' in postedMessages[0].message"));

    engine.eval("messageHandler({source: window.parent, data: {"
        + "type: 'ZEPPELIN_TERMINAL_AUTH_RESPONSE', noteId: 'other', "
        + "paragraphId: 'paragraph', challenge: challenge, proof: 'proof'}})");
    assertEquals(0, number("webSockets.length"));

    authorizeTerminal();
    authorizeTerminal();

    assertEquals(0, number("timerCount()"));
    assertEquals(1, number("webSockets.length"));
    assertTrue(bool("webSockets[0].url === 'ws://terminal.test/terminal/'"));
    engine.eval("webSockets[0].readyState = WebSocket.OPEN; webSockets[0].onopen()");
    assertTrue(bool("JSON.parse(webSockets[0].sent[0]).type === 'TERMINAL_READY'"));
    assertTrue(bool("JSON.parse(webSockets[0].sent[0]).proof === 'proof'"));
  }

  @Test
  void retriesAreBoundedButADelayedMatchingProofStillConnects() throws Exception {
    engine.eval("TERMINAL_AUTHORIZATION_MAX_REQUESTS = 3; window.onload()");

    assertEquals(1, number("postedMessages.length"));
    assertTrue(bool("runNextTimer()"));
    assertTrue(bool("runNextTimer()"));
    assertEquals(3, number("postedMessages.length"));
    assertEquals(1, number("timerCount()"));

    authorizeTerminal();

    assertEquals(0, number("timerCount()"));
    assertEquals(1, number("webSockets.length"));
  }

  @Test
  void authorizationDeadlineStopsWaitingAndReportsOneFailure() throws Exception {
    engine.eval("TERMINAL_AUTHORIZATION_RETRY_MILLIS = 100; "
        + "TERMINAL_AUTHORIZATION_DEADLINE_MILLIS = 10; window.onload()");

    assertTrue(bool("runNextTimer()"));
    assertEquals(1, number("postedMessages.length"));
    assertEquals(0, number("timerCount()"));
    assertEquals(1, number("overlays.length"));

    authorizeTerminal();
    assertEquals(0, number("webSockets.length"));
  }

  @Test
  void pageTeardownCancelsAuthorizationAndPreventsLateConnection() throws Exception {
    engine.eval("window.onload(); pagehideHandler(); t.onTerminalReady()");

    assertEquals(1, number("postedMessages.length"));
    assertEquals(0, number("timerCount()"));
    assertFalse(bool("runNextTimer()"));

    authorizeTerminal();
    assertEquals(0, number("webSockets.length"));
    assertEquals(0, number("overlays.length"));
  }

  @Test
  void pageTeardownClosesAnExistingWebSocket() throws Exception {
    engine.eval("window.onload()");
    authorizeTerminal();

    engine.eval("pagehideHandler()");

    assertTrue(bool("webSockets[0].closed"));
    assertEquals(0, number("timerCount()"));
  }

  private int number(String expression) throws Exception {
    return ((Number) engine.eval(expression)).intValue();
  }

  private boolean bool(String expression) throws Exception {
    return (Boolean) engine.eval(expression);
  }

  private void authorizeTerminal() throws Exception {
    engine.eval("messageHandler({source: window.parent, data: {"
        + "type: 'ZEPPELIN_TERMINAL_AUTH_RESPONSE', noteId: 'note', "
        + "paragraphId: 'paragraph', challenge: challenge, proof: 'proof'}})");
  }

  private String browserPreamble() {
    return "var challenge = '" + CHALLENGE + "';\n"
        + "var postedMessages = []; var overlays = []; var webSockets = []; "
        + "var timers = {}; var nextTimerId = 1; var timerMillis = 0; "
        + "var messageHandler = null; var pagehideHandler = null;\n"
        + "Object.assign = function(target) { for (var i = 1; i < arguments.length; i++) { "
        + "var source = arguments[i]; if (source === null || source === undefined) { continue; } "
        + "for (var key in source) { if (Object.prototype.hasOwnProperty.call(source, key)) { "
        + "target[key] = source[key]; }}} return target; };\n"
        + "var parentWindow = {postMessage: function(message, origin) {"
        + "postedMessages.push({message: message, origin: origin}); }};\n"
        + "var window = {parent: parentWindow, addEventListener: function(type, handler) { "
        + "if (type === 'message') { messageHandler = handler; } "
        + "if (type === 'pagehide') { pagehideHandler = handler; }}, "
        + "setTimeout: function(callback, delay) { var id = nextTimerId++; "
        + "timers[id] = {callback: callback, due: timerMillis + delay}; return id; }, "
        + "clearTimeout: function(id) { delete timers[id]; }};\n"
        + "function runNextTimer() { var selectedId = null; var selectedDue = Infinity; "
        + "for (var id in timers) { if (Object.prototype.hasOwnProperty.call(timers, id) && "
        + "timers[id].due < selectedDue) { selectedId = id; selectedDue = timers[id].due; }} "
        + "if (selectedId === null) { return false; } var timer = timers[selectedId]; "
        + "delete timers[selectedId]; timerMillis = timer.due; timer.callback(); return true; }\n"
        + "function timerCount() { var count = 0; for (var id in timers) { "
        + "if (Object.prototype.hasOwnProperty.call(timers, id)) { count++; }} return count; }\n"
        + "var location = {hash: '#noteId=note&paragraphId=paragraph&challenge=' + challenge, "
        + "host: 'terminal.test'};\n"
        + "function URLSearchParams(query) { this.values = {}; var pairs = query.split('&'); "
        + "for (var i = 0; i < pairs.length; i++) { var parts = pairs[i].split('='); "
        + "this.values[decodeURIComponent(parts[0])] = decodeURIComponent(parts[1] || ''); }}\n"
        + "URLSearchParams.prototype.get = function(key) { return this.values[key] || null; };\n"
        + "var document = {querySelector: function() { return {}; }};\n"
        + "var lib = {Storage: {Memory: function() {}}, "
        + "init: function(callback) { callback(); }};\n"
        + "var hterm = {defaultStorage: null, Terminal: function() { var self = this; "
        + "this.io = {push: function() { return {}; }, println: function() {}, "
        + "print: function() {}}; this.decorate = function() { self.onTerminalReady(); }; "
        + "this.installKeyboard = function() {}; this.getPrefs = function() { "
        + "return {set: function() {}}; }; this.showOverlay = function(message) { "
        + "overlays.push(message); }; }};\n"
        + "function WebSocket(url) { this.url = url; this.readyState = 0; this.sent = []; "
        + "this.closed = false; webSockets.push(this); } "
        + "WebSocket.OPEN = 1; WebSocket.CLOSED = 3; "
        + "WebSocket.prototype.send = function(message) { this.sent.push(message); }; "
        + "WebSocket.prototype.close = function() { this.closed = true; "
        + "this.readyState = WebSocket.CLOSED; };\n";
  }
}
