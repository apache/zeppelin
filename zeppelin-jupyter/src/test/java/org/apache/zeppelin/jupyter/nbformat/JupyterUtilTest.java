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
package org.apache.zeppelin.jupyter.nbformat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.zeppelin.jupyter.JupyterUtil;
import org.apache.zeppelin.jupyter.zformat.Note;
import org.apache.zeppelin.jupyter.zformat.Paragraph;
import org.apache.zeppelin.jupyter.zformat.TypeData;
import org.junit.jupiter.api.Test;

/**
 *
 */
class JupyterUtilTest {

  @Test
  void getNbFormat() throws Exception {
    InputStream resource = getClass().getResourceAsStream("/basic.ipynb");
    Nbformat nbformat = new JupyterUtil().getNbformat(new InputStreamReader(resource));
    assertTrue(nbformat.getCells().get(0) instanceof CodeCell);

    resource = getClass().getResourceAsStream("/examples.ipynb");
    nbformat = new JupyterUtil().getNbformat(new InputStreamReader(resource));
  }

  @Test
  void getNote() throws Exception {
    InputStream resource = getClass().getResourceAsStream("/examples.ipynb");
    Note n = new JupyterUtil().getNote(new InputStreamReader(resource), "", "%python", "%md");
    assertNotNull(n);
  }

  @Test
  void getNoteAndVerifyData() throws Exception {
    String noteName = "Note converted from Jupyter";
    InputStream resource = getClass().getResourceAsStream("/basic.ipynb");
    Note n = new JupyterUtil().getNote(new InputStreamReader(resource), "", "%python", "%md");
    assertEquals(8, n.getParagraphs().size());
    assertTrue(n.getName().startsWith(noteName));

    Paragraph firstParagraph = n.getParagraphs().get(0);
    assertEquals("%python\nimport numpy as np", firstParagraph.getText());
    assertEquals("FINISHED", firstParagraph.getStatus());
    Map<String, Object> config = firstParagraph.getConfig();

    assertEquals("ace/mode/python", config.get("editorMode"));
    assertFalse((boolean) config.get("editorHide"));

    Paragraph markdownParagraph = n.getParagraphs().get(6);

    assertEquals("%md\n" +
            "<div class=\"alert\" style=\"border: 1px solid #aaa; background: radial-gradient(ellipse at center, #ffffff 50%, #eee 100%);\">\n" +
            "<div class=\"row\">\n" +
            "    <div class=\"col-sm-1\"><img src=\"https://knowledgeanyhow.org/static/images/favicon_32x32.png\" style=\"margin-top: -6px\"/></div>\n" +
            "    <div class=\"col-sm-11\">This notebook was created using <a href=\"https://knowledgeanyhow.org\">IBM Knowledge Anyhow Workbench</a>.  To learn more, visit us at <a href=\"https://knowledgeanyhow.org\">https://knowledgeanyhow.org</a>.</div>\n" +
            "    </div>\n" +
            "</div>", markdownParagraph.getText());
    assertEquals("FINISHED", markdownParagraph.getStatus());

    Map<String, Object> markdownConfig = markdownParagraph.getConfig();
    assertEquals("ace/mode/markdown", markdownConfig.get("editorMode"));
    assertTrue((boolean) markdownConfig.get("editorHide"));
    assertEquals("SUCCESS", markdownParagraph.getResults().getCode());
    List<TypeData> results = markdownParagraph.getResults().getMsg();
    String html = results.get(0).getData();
    assertTrue(html.startsWith("<div class=\"markdown-body tex2jax_ignore\">"));
    assertTrue(html.contains(
        "<img src=\"https://knowledgeanyhow.org/static/images/favicon_32x32.png\">"));
    assertTrue(html.contains(
        "<a href=\"https://knowledgeanyhow.org\">IBM Knowledge Anyhow Workbench</a>"));
    assertFalse(html.contains("style="));
    assertEquals("HTML", results.get(0).getType());
  }

  @Test
  void importsStaticPreviewsAndPreservesCellSource() {
    String notebook = "{\"metadata\":{},\"nbformat\":4,\"nbformat_minor\":2,\"cells\":["
        + "{\"cell_type\":\"markdown\","
        + "\"source\":\"# Heading\\n\\n<iframe title='Preview'></iframe>"
        + "<a href='java&#x73;cript:alert(1)' style='color:red' onclick='alert(1)'>bad</a>\"},"
        + "{\"cell_type\":\"code\",\"source\":\"print(1)\",\"outputs\":["
        + "{\"output_type\":\"execute_result\",\"data\":{\"text/html\":["
        + "\"<table><tr><td>1</td></tr></table>\","
        + "\"<form><button>Example</button></form>\","
        + "\"<a href='java&#x73;cript:alert(1)' style='color:red' onclick='alert(1)'>bad</a>"
        + "<img src='data:image/svg+xml;base64,PHN2Zy8+' onerror='alert(1)'>"
        + "<svg><script>alert(1)</script></svg>\"]}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"text/html\":\"<b>preferred</b>\",\"text/plain\":\"fallback\","
        + "\"application/javascript\":\"alert(1)\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"application/javascript\":\"alert(1)\",\"text/plain\":\"fallback\","
        + "\"text/html\":\"<b>preferred</b>\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"image/png\":\"Yg==\",\"text/html\":[\" \\n\",\"<canvas></canvas>\",\"\\n\"]}},"
        + "{\"output_type\":\"display_data\",\"data\":{\"application/javascript\":\"// example\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{\"text/latex\":\"x < y\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{\"image/png\":[\"YQ==\\r\\n\"]}},"
        + "{\"output_type\":\"display_data\",\"data\":{\"image/svg+xml\":\"<svg/>\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"application/x-unknown\":{\"value\":\"ignored\"}}}]}]}";
    Note note = new JupyterUtil().getNote(new StringReader(notebook), "id", "%python", "%md");

    Paragraph markdown = note.getParagraphs().get(0);
    assertEquals("%md\n# Heading\n\n<iframe title='Preview'></iframe>"
        + "<a href='java&#x73;cript:alert(1)' style='color:red' onclick='alert(1)'>bad</a>",
        markdown.getText());
    String markdownPreview = markdown.getResults().getMsg().get(0).getData();
    assertTrue(markdownPreview.contains("<h1>Heading</h1>"));
    assertFalse(markdownPreview.contains("<iframe"));
    assertFalse(markdownPreview.contains("javascript:"));
    assertFalse(markdownPreview.contains("href="));
    assertFalse(markdownPreview.contains("style="));
    assertFalse(markdownPreview.contains("onclick="));

    Paragraph code = note.getParagraphs().get(1);
    assertEquals("%python\nprint(1)", code.getText());
    List<TypeData> results = code.getResults().getMsg();
    assertEquals(9, results.size());
    assertEquals("HTML", results.get(0).getType());
    String html = results.get(0).getData();
    assertTrue(html.startsWith("<div class=\"tex2jax_ignore\">"));
    assertTrue(html.contains("<td>1</td>"));
    assertFalse(html.contains("<form"));
    assertFalse(html.contains("<button"));
    assertFalse(html.contains("javascript:"));
    assertFalse(html.contains("href="));
    assertFalse(html.contains("style="));
    assertFalse(html.contains("onclick="));
    assertFalse(html.contains("onerror="));
    assertFalse(html.contains("data:image"));
    assertFalse(html.contains("<svg"));
    assertFalse(html.contains("<script"));
    for (int i = 1; i <= 2; i++) {
      assertEquals("HTML", results.get(i).getType());
      assertTrue(results.get(i).getData().contains("<b>preferred</b>"));
      assertFalse(results.get(i).getData().contains("fallback"));
      assertFalse(results.get(i).getData().contains("alert(1)"));
    }
    assertEquals(results.get(1).getData(), results.get(2).getData());
    assertEquals("IMG", results.get(3).getType());
    assertEquals("Yg==", results.get(3).getData());
    assertEquals("TEXT", results.get(4).getType());
    assertEquals("// example", results.get(4).getData());
    assertEquals("TEXT", results.get(5).getType());
    assertEquals("x < y", results.get(5).getData());
    assertEquals("IMG", results.get(6).getType());
    assertEquals("YQ==", results.get(6).getData());
    assertEquals("HTML", results.get(7).getType());
    assertEquals("<img alt=\"\" src=\"data:image/svg+xml;base64,PHN2Zy8+\">",
        results.get(7).getData());
    assertEquals("TEXT", results.get(8).getType());
    assertEquals("", results.get(8).getData());
  }

  @Test
  void fallsBackFromEmptyMimeCandidates() {
    String notebook = "{\"metadata\":{},\"nbformat\":4,\"nbformat_minor\":2,\"cells\":["
        + "{\"cell_type\":\"code\",\"source\":\"print(1)\",\"outputs\":["
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"text/html\":\"<div>&nbsp;<canvas></canvas></div>\","
        + "\"image/png\":\"YQ==\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"text/html\":\"<img src='data:image/svg+xml;base64,PHN2Zy8+'>\","
        + "\"image/png\":\"Yg==\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"image/svg+xml\":[\"\",\" \\n\"],\"image/png\":\"Yw==\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"image/png\":[\"\",\" \\r\\n\"],\"text/latex\":\"x\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"text/latex\":\" \",\"application/javascript\":\"// preview\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"application/javascript\":[\"\",\"\\n\"],\"text/plain\":\"fallback\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"text/html\":\"<img src='https://example.com/preview.png'>\","
        + "\"image/png\":\"ZA==\"}},"
        + "{\"output_type\":\"display_data\",\"data\":{"
        + "\"text/html\":\"<hr>\",\"image/png\":\"ZQ==\"}}]}]}";
    Note note = new JupyterUtil().getNote(new StringReader(notebook), "id", "%python", "%md");

    List<TypeData> results = note.getParagraphs().get(0).getResults().getMsg();
    assertEquals(8, results.size());
    assertEquals("IMG", results.get(0).getType());
    assertEquals("YQ==", results.get(0).getData());
    assertEquals("IMG", results.get(1).getType());
    assertEquals("Yg==", results.get(1).getData());
    assertEquals("IMG", results.get(2).getType());
    assertEquals("Yw==", results.get(2).getData());
    assertEquals("TEXT", results.get(3).getType());
    assertEquals("x", results.get(3).getData());
    assertEquals("TEXT", results.get(4).getType());
    assertEquals("// preview", results.get(4).getData());
    assertEquals("TEXT", results.get(5).getType());
    assertEquals("fallback", results.get(5).getData());
    assertEquals("HTML", results.get(6).getType());
    assertTrue(results.get(6).getData().contains(
        "<img src=\"https://example.com/preview.png\">"));
    assertEquals("HTML", results.get(7).getType());
    assertTrue(results.get(7).getData().contains("<hr>"));
  }

  @Test
  void testgetNbformat() {
    InputStream resource = getClass().getResourceAsStream("/spark_example_notebook.zpln");
    String text = new BufferedReader(
      new InputStreamReader(resource, StandardCharsets.UTF_8))
        .lines()
        .collect(Collectors.joining("\n"));
    JupyterUtil util = new JupyterUtil();
    Nbformat nbformat = util.getNbformat(new StringReader(util.getNbformat(text)));
    assertEquals(7 , nbformat.getCells().size());
    assertEquals(3 , nbformat.getCells().stream().filter(c -> c instanceof MarkdownCell).count());
    assertEquals(4 , nbformat.getCells().stream().filter(c -> c instanceof CodeCell).count());
  }

  @Test
  void testGetNbformatKernelspec() {
    InputStream resource = getClass().getResourceAsStream("/spark_example_notebook.zpln");
    String text = new BufferedReader(
        new InputStreamReader(resource, StandardCharsets.UTF_8))
        .lines()
        .collect(Collectors.joining("\n"));
    JupyterUtil util = new JupyterUtil();
    Nbformat nbformat = util.getNbformat(new StringReader(util.getNbformat(text)));

    Kernelspec kernelspec = nbformat.getMetadata().getKernelspec();
    assertNotNull(kernelspec);
    assertEquals("spark2-scala", kernelspec.getName());
    // display_name is required by the nbformat schema, see ZEPPELIN-6153
    assertEquals(JupyterUtil.KERNEL_DISPLAY_NAME, kernelspec.getDisplayName());
  }
}
