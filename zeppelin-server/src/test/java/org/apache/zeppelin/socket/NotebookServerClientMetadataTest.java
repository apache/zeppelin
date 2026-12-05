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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.InterpreterOption;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.ticket.TicketContainer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NotebookServerClientMetadataTest {
  private final NotebookServer server = new NotebookServer();
  private final ZeppelinConfiguration conf = ZeppelinConfiguration.load();

  @Test
  void interpreterDiscoveryReturnsOnlyMetadataForEveryRole() throws IOException {
    InterpreterOption restricted = new Gson().fromJson(
        "{\"setPermission\":true,\"owners\":[\"data-team\"]}", InterpreterOption.class);
    InterpreterSetting standard = interpreter("standard", new InterpreterOption());
    InterpreterSetting team = interpreter("team", restricted);
    InterpreterSettingManager settings = mock(InterpreterSettingManager.class);
    when(settings.get()).thenReturn(List.of(standard, team));
    Notebook notebook = mock(Notebook.class);
    when(notebook.getInterpreterSettingManager()).thenReturn(settings);
    server.setNotebook(() -> notebook);

    assertEquals(metadata(standard), discoverInterpreters("catalog-reader", Set.of()));
    assertEquals(metadata(standard, team),
        discoverInterpreters("catalog-team-member", Set.of("data-team")));
    assertEquals(metadata(standard, team), discoverInterpreters("data-team", Set.of()));
    assertEquals(metadata(standard), discoverInterpreters("catalog-admin", Set.of("admin")));
  }

  private InterpreterSetting interpreter(String name, InterpreterOption option) {
    return new InterpreterSetting.Builder().setName(name).setGroup("test").setOption(option)
        .setConf(conf).setProperties(Map.of("custom.setting", "private fixture value")).create();
  }

  private JsonArray discoverInterpreters(String principal, Set<String> roles) throws IOException {
    return responseFor(principal, roles, OP.GET_INTERPRETER_SETTINGS, OP.INTERPRETER_SETTINGS)
        .getAsJsonArray("interpreterSettings");
  }

  private JsonArray metadata(InterpreterSetting... settings) {
    JsonArray expected = new JsonArray();
    for (InterpreterSetting setting : settings) {
      expected.add(new Gson().toJsonTree(
          Map.of("id", setting.getId(), "name", setting.getName(), "group", setting.getGroup())));
    }
    return expected;
  }

  private JsonObject responseFor(String principal, Set<String> roles, OP request, OP response)
      throws IOException {
    server.setZeppelinConfiguration(conf);
    NotebookSocket socket = mock(NotebookSocket.class);
    when(socket.getUser()).thenReturn(principal);
    Message message = new Message(request);
    message.principal = principal;
    message.ticket = TicketContainer.instance.getTicket(principal, roles);
    try {
      server.onMessage(socket, message.toJson());
      ArgumentCaptor<String> wire = ArgumentCaptor.forClass(String.class);
      verify(socket).send(wire.capture());
      JsonObject reply = JsonParser.parseString(wire.getValue()).getAsJsonObject();
      assertEquals(response.name(), reply.get("op").getAsString());
      return reply.getAsJsonObject("data");
    } finally {
      TicketContainer.instance.removeTicket(principal);
    }
  }
}
