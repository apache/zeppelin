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

package org.apache.zeppelin.user;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionProofTest {
  @Test
  void generatedKeysAreRandomAndUrlSafe() {
    String first = SessionProof.generateKey();
    String second = SessionProof.generateKey();

    assertTrue(first.matches("[A-Za-z0-9_-]{43}"));
    assertNotEquals(first, second);
  }

  @Test
  void proofIsDeterministicAndUrlSafe() {
    String proof = SessionProof.create(
        "ticket", "terminal-websocket-v1", "challenge", "note", "paragraph");

    assertEquals(proof, SessionProof.create(
        "ticket", "terminal-websocket-v1", "challenge", "note", "paragraph"));
    assertTrue(proof.matches("[A-Za-z0-9_-]{43}"));
  }

  @Test
  void keyPurposeAndContextAreBoundIntoProof() {
    String proof = SessionProof.create(
        "ticket", "terminal-websocket-v1", "challenge", "note", "paragraph");

    assertNotEquals(proof, SessionProof.create(
        "other-ticket", "terminal-websocket-v1", "challenge", "note", "paragraph"));
    assertNotEquals(proof, SessionProof.create(
        "ticket", "other-purpose", "challenge", "note", "paragraph"));
    assertNotEquals(proof, SessionProof.create(
        "ticket", "terminal-websocket-v1", "challenge", "other-note", "paragraph"));
  }

  @Test
  void missingSecretOrContextFailsClosed() {
    assertThrows(IllegalArgumentException.class,
        () -> SessionProof.create(null, "purpose", "context"));
    assertThrows(IllegalArgumentException.class,
        () -> SessionProof.create("ticket", "purpose", (String) null));
  }
}
