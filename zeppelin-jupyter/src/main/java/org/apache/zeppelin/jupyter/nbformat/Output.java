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

import com.google.gson.annotations.SerializedName;
import org.apache.commons.lang3.StringUtils;
import org.apache.zeppelin.jupyter.parser.ImportedHtml;
import org.apache.zeppelin.jupyter.types.JupyterOutputType;
import org.apache.zeppelin.jupyter.types.ZeppelinOutputType;
import org.apache.zeppelin.jupyter.zformat.TypeData;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 *
 */
public abstract class Output {

  private static final JupyterOutputType[] DISPLAY_PRIORITY = {
      JupyterOutputType.TEXT_HTML,
      JupyterOutputType.SVG_XML,
      JupyterOutputType.IMAGE_PNG,
      JupyterOutputType.LATEX,
      JupyterOutputType.APPLICATION_JAVASCRIPT,
      JupyterOutputType.TEXT_PLAIN
  };

  @SerializedName("output_type")
  private String outputType;

  private static final transient String lineSeparator = System.lineSeparator();

  public static List<String> verifyEndOfLine(List<String> content) {
    if (null == content || content.size() == 1) {
      // one-liners don't have line separator
      return content;
    }
    for (int i = 0; i < content.size(); i++) {
      String line = content.get(i);
      // verify to end with line separator except the last element
      if (null != line && !line.endsWith(lineSeparator) && i != (content.size() - 1)) {
        content.set(i, line + lineSeparator);
      }
    }
    return content;
  }

  protected JupyterOutputType getType(Map<String, Object> data) {
    if (data != null) {
      for (JupyterOutputType type : DISPLAY_PRIORITY) {
        if (data.containsKey(type.toString())) {
          String outputData = getOutputData(data, type);
          if (StringUtils.isBlank(outputData)) {
            continue;
          }
          if (type == JupyterOutputType.TEXT_HTML
              && !ImportedHtml.hasRenderableContent(ImportedHtml.clean(outputData))) {
            continue;
          }
          return type;
        }
      }
    }
    return JupyterOutputType.TEXT_PLAIN;
  }


  protected TypeData getZeppelinResult(Map<String, Object> data, JupyterOutputType type) {
    String outputData = getOutputData(data, type);
    if (type == JupyterOutputType.IMAGE_PNG) {
      outputData = outputData.replace("\r", "").replace("\n", "");
    } else if (type == JupyterOutputType.SVG_XML) {
      // SVG uses the browser's image renderer on both web clients.
      String base64 = Base64.getEncoder()
          .encodeToString(outputData.getBytes(StandardCharsets.UTF_8));
      outputData = "<img alt=\"\" src=\"data:image/svg+xml;base64," + base64 + "\">";
    } else if (type == JupyterOutputType.TEXT_HTML) {
      // MathJax also interprets content, so skip it for untrusted saved output.
      outputData = "<div class=\"tex2jax_ignore\">" + ImportedHtml.clean(outputData) + "</div>";
    }
    return new TypeData(type.getZeppelinType().toString(), outputData);
  }

  private String getOutputData(Map<String, Object> data, JupyterOutputType type) {
    Object outputsObject = data == null ? null : data.get(type.toString());
    List<String> outputsRaws = new ArrayList<>();
    if (outputsObject instanceof String) {
      outputsRaws.add((String) outputsObject);
    } else if (outputsObject instanceof List<?>) {
      for (Object output : (List<?>) outputsObject) {
        if (output instanceof String) {
          outputsRaws.add((String) output);
        }
      }
    }
    List<String> outputs = verifyEndOfLine(outputsRaws);
    return StringUtils.join(outputs, "");
  }

  public abstract ZeppelinOutputType getTypeOfZeppelin();
  public abstract TypeData toZeppelinResult();
}
