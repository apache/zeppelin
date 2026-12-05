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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.io.File;
import java.util.Collections;

import org.apache.zeppelin.MiniZeppelinServer;
import org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.service.ServiceContext;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.Test;

class NotebookImportTest {

  @Test
  void storesStaticJupyterPreview() throws Exception {
    String json = "{\"op\":\"IMPORT_NOTE\",\"data\":{\"note\":{\"name\":\"Imported preview\","
        + "\"metadata\":{},\"nbformat\":4,\"nbformat_minor\":2,\"cells\":["
        + "{\"cell_type\":\"markdown\","
        + "\"source\":\"# Preview\\n\\n<iframe title='Example'></iframe>"
        + "<a href='java&#x73;cript:alert(1)' onclick='alert(1)'>bad</a>\"},"
        + "{\"cell_type\":\"code\",\"source\":\"print(1)\",\"outputs\":["
        + "{\"output_type\":\"execute_result\",\"data\":{\"text/html\":"
        + "\"<table><tr><td>1</td></tr></table><script>alert(1)</script>"
        + "<img src='x' style='color:red' onerror='alert(1)'>\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"application/javascript\":\"alert(1)\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{\"text/latex\":\"x < y\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{\"image/png\":\"YQ==\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{\"image/svg+xml\":"
        + "\"<svg><script>alert(1)</script></svg>\"}}]}]}}}";
    try (MiniZeppelinServer server = new MiniZeppelinServer(getClass().getSimpleName())) {
      server.getZeppelinConfiguration().setProperty(ConfVars.ZEPPELIN_SEARCH_ENABLE.getVarName(),
          "false");
      server.getZeppelinConfiguration().setProperty(ConfVars.ZEPPELIN_INTERPRETER_DIR.getVarName(),
          new File("src/test/resources/interpreter").getAbsolutePath());
      server.start();
      NotebookServer notebookServer = server.getService(NotebookServer.class);
      Notebook notebook = server.getService(Notebook.class);
      ServiceContext context =
          new ServiceContext(AuthenticationInfo.ANONYMOUS, Collections.emptySet());
      String noteId = notebookServer.importNote(mock(NotebookSocket.class), context,
          notebookServer.deserializeMessage(json));

      assertNotNull(noteId);
      Paragraph[] paragraphs = notebook.processNote(noteId, true, note -> {
        assertNotNull(note);
        return note.getParagraphs().toArray(new Paragraph[0]);
      });
      Paragraph markdown = paragraphs[0];
      assertEquals("%md\n# Preview\n\n<iframe title='Example'></iframe>"
          + "<a href='java&#x73;cript:alert(1)' onclick='alert(1)'>bad</a>",
          markdown.getText());
      assertEquals(InterpreterResult.Type.HTML, markdown.getReturn().message().get(0).getType());
      String preview = markdown.getReturn().message().get(0).getData();
      assertTrue(preview.contains("<h1>Preview</h1>"));
      assertFalse(preview.contains("<iframe"));
      assertFalse(preview.contains("javascript:"));
      assertFalse(preview.contains("href="));
      assertFalse(preview.contains("onclick="));

      Paragraph code = paragraphs[1];
      assertEquals("%python\nprint(1)", code.getText());
      assertEquals(5, code.getReturn().message().size());
      assertEquals(InterpreterResult.Type.HTML, code.getReturn().message().get(0).getType());
      String html = code.getReturn().message().get(0).getData();
      assertTrue(html.startsWith("<div class=\"tex2jax_ignore\">"));
      assertTrue(html.contains("<td>1</td>"));
      assertFalse(html.contains("<script"));
      assertFalse(html.contains("style="));
      assertFalse(html.contains("onerror="));
      assertEquals(InterpreterResult.Type.TEXT, code.getReturn().message().get(1).getType());
      assertEquals("alert(1)", code.getReturn().message().get(1).getData());
      assertEquals(InterpreterResult.Type.TEXT, code.getReturn().message().get(2).getType());
      assertEquals("x < y", code.getReturn().message().get(2).getData());
      assertEquals(InterpreterResult.Type.IMG, code.getReturn().message().get(3).getType());
      assertEquals("YQ==", code.getReturn().message().get(3).getData());
      assertEquals(InterpreterResult.Type.HTML, code.getReturn().message().get(4).getType());
      assertTrue(code.getReturn().message().get(4).getData()
          .startsWith("<img alt=\"\" src=\"data:image/svg+xml;base64,"));
      assertFalse(code.getReturn().message().get(4).getData().contains("<script"));
    }
  }
}
