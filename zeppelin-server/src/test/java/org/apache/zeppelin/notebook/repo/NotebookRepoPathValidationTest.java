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
package org.apache.zeppelin.notebook.repo;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NotebookRepoPathValidationTest {

  @ParameterizedTest
  @ValueSource(strings = {
      "/../etc/passwd",
      "/foo/../../etc/passwd",
      "/foo/../bar",
      "/foo/./bar",
      "/./bar",
      "/foo/..",
      "/..",
      "/.",
      // URL-encoded variants must be rejected after decoding.
      "/%2e%2e/etc/passwd",
      "/foo/%2E%2E/bar",
      "/%2e/foo",
      // Double-encoded.
      "/%252e%252e/etc/passwd",
  })
  void rejectTraversalSegments_rejects_traversal(String malicious) {
    assertThrows(IOException.class,
        () -> NotebookPathValidator.rejectTraversalSegments(malicious),
        "expected rejection for: " + malicious);
  }

  @ParameterizedTest
  @ValueSource(strings = {"//folder/note", "/%2ffolder/note", "/%252Ffolder/note"})
  void rejectsMultipleLeadingSlashes(String path) {
    assertThrows(IOException.class, () -> NotebookPathValidator.rejectTraversalSegments(path));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "/MyNote",
      "/folder/MyNote",
      "/folder/sub-folder/My Note With Spaces",
      "/한글노트",
      "/foo.bar.baz",
      // ".." and "." are rejected only as exact segments — names containing
      // dots remain valid.
      "/...",
      "/foo/...",
      "/foo..bar",
  })
  void rejectTraversalSegments_accepts_normal_paths(String safe) throws IOException {
    NotebookPathValidator.rejectTraversalSegments(safe);
  }

  @Test
  void rejectTraversalSegments_rejects_null() {
    assertThrows(IOException.class, () -> NotebookPathValidator.rejectTraversalSegments(null));
  }

  @Test
  void rejectTraversalSegments_rejects_excessive_encoding_layers() {
    // Six layers of "..", past the 5-layer decode cap.
    String payload = "/%252525252e%252525252e/etc";
    assertThrows(IOException.class, () -> NotebookPathValidator.rejectTraversalSegments(payload));
  }

  @Test
  void decodeRepeatedly_returns_input_when_already_decoded() throws IOException {
    assertEquals("/foo bar", NotebookPathValidator.decodeRepeatedly("/foo bar"));
  }

  @Test
  void decodeRepeatedly_decodes_until_stable() throws IOException {
    assertEquals("/..", NotebookPathValidator.decodeRepeatedly("/%252e%252e"));
  }

  @Test
  void decodeRepeatedly_throws_on_too_many_layers() {
    String payload = "/%2525252525252525252e";
    assertThrows(IOException.class, () -> NotebookPathValidator.decodeRepeatedly(payload));
  }

  @Test
  void decodeRepeatedly_wraps_malformed_percent_encoding_as_io_exception() {
    // Trailing "%" without two hex digits makes URLDecoder.decode raise
    // IllegalArgumentException; the validator must convert it to IOException
    // so callers get a single, declared failure mode.
    assertThrows(IOException.class, () -> NotebookPathValidator.decodeRepeatedly("/foo%"));
    assertThrows(IOException.class, () -> NotebookPathValidator.decodeRepeatedly("/foo%ZZ"));
  }

  @Test
  void decodeRepeatedly_accepts_max_decode_layers() throws IOException {
    // Exactly five layers of "%2e" wrapping ("%252525252e") must decode
    // cleanly; the constant means *layers*, not raw loop iterations.
    assertEquals("/..", NotebookPathValidator.decodeRepeatedly("/%252525252e%252525252e"));
  }

  @Test
  void normalizePath_adds_leading_slash() throws IOException {
    assertEquals("/folder/note", NotebookPathValidator.normalizePath("folder/note"));
  }

  @Test
  void normalizePath_keeps_existing_leading_slash() throws IOException {
    assertEquals("/folder/note", NotebookPathValidator.normalizePath("/folder/note"));
  }

  @Test
  void normalizePath_decodes_url_encoding() throws IOException {
    assertEquals("/folder/My Note", NotebookPathValidator.normalizePath("/folder/My%20Note"));
  }

  @Test
  void normalizePath_decodes_repeated_url_encoding() throws IOException {
    assertEquals("/folder/My Note", NotebookPathValidator.normalizePath("/folder/My%2520Note"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "/foo/../bar",
      "/foo..bar",
      "/...",
      "/%2e%2e/bar",
      "/%252e%252e/bar"
  })
  void normalizePath_rejects_double_dot(String path) {
    assertThrows(IOException.class, () -> NotebookPathValidator.normalizePath(path));
  }

  @Test
  void normalizePath_rejects_null() {
    assertThrows(IOException.class, () -> NotebookPathValidator.normalizePath(null));
  }

  @Test
  void requireAbsoluteFolderPath_accepts_absolute_path() {
    assertDoesNotThrow(
        () -> NotebookPathValidator.requireAbsoluteFolderPath("/folder/subfolder"));
  }

  @Test
  void requireAbsoluteFolderPath_accepts_root_path() {
    assertDoesNotThrow(
        () -> NotebookPathValidator.requireAbsoluteFolderPath("/"));
  }

  @Test
  void requireAbsoluteFolderPath_rejects_relative_path() {
    assertThrows(IOException.class,
        () -> NotebookPathValidator.requireAbsoluteFolderPath("folder/subfolder"));
  }

  @Test
  void requireAbsoluteFolderPath_rejects_null() {
    assertThrows(IOException.class,
        () -> NotebookPathValidator.requireAbsoluteFolderPath(null));
  }
}
