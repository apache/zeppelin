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
package org.apache.zeppelin.jupyter.parser;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Safelist;

public final class ImportedHtml {
  private static final Safelist STATIC_HTML = Safelist.relaxed().addTags("del", "hr", "s");

  private ImportedHtml() {
  }

  public static String clean(String html) {
    return Jsoup.clean(html, "", STATIC_HTML, new Document.OutputSettings().prettyPrint(false));
  }

  public static boolean hasRenderableContent(String cleanedHtml) {
    Document document = Jsoup.parseBodyFragment(cleanedHtml == null ? "" : cleanedHtml);
    if (hasNonWhitespace(document.body().text())) {
      return true;
    }
    if (!document.select("hr").isEmpty()) {
      return true;
    }
    for (Element image : document.select("img")) {
      if (hasNonWhitespace(image.attr("src")) || hasNonWhitespace(image.attr("alt"))) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasNonWhitespace(String value) {
    int offset = 0;
    while (offset < value.length()) {
      int codePoint = value.codePointAt(offset);
      if (!Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint)) {
        return true;
      }
      offset += Character.charCount(codePoint);
    }
    return false;
  }
}
