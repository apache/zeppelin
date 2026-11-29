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

package org.apache.zeppelin.shell.terminal;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.zeppelin.user.SessionProof;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalAuthorizationRegistryTest {
  private static final Clock FIXED_CLOCK =
      Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC);

  @Test
  void proofCanBeClaimedOnlyOnce() {
    TerminalAuthorizationRegistry registry = newRegistry(1_000);
    String challenge = registry.issue("note", "paragraph", "execution-key");
    String proof = terminalProof("execution-key", challenge, "note", "paragraph");

    assertTrue(registry.claim(challenge, proof, "note", "paragraph"));
    assertFalse(registry.claim(challenge, proof, "note", "paragraph"));
  }

  @Test
  void proofIsBoundToExecutionKeyAndExactNoteAndParagraph() {
    TerminalAuthorizationRegistry registry = newRegistry(1_000);
    String challenge = registry.issue("note", "paragraph", "execution-key");
    String proof = terminalProof("execution-key", challenge, "note", "paragraph");

    assertFalse(registry.claim(challenge,
        terminalProof("other-key", challenge, "note", "paragraph"), "note", "paragraph"));
    assertFalse(registry.claim(challenge, proof, "other-note", "paragraph"));
    assertFalse(registry.claim(challenge, proof, "note", "other-paragraph"));
    assertTrue(registry.claim(challenge, proof, "note", "paragraph"));
  }

  @Test
  void issuingNewChallengeRevokesPreviousChallenge() {
    TerminalAuthorizationRegistry registry = newRegistry(1_000);
    String oldChallenge = registry.issue("note", "paragraph", "execution-key");
    String newChallenge = registry.issue("note", "paragraph", "execution-key");

    assertNotEquals(oldChallenge, newChallenge);
    assertFalse(registry.claim(oldChallenge,
        terminalProof("execution-key", oldChallenge, "note", "paragraph"), "note", "paragraph"));
    assertTrue(registry.claim(newChallenge,
        terminalProof("execution-key", newChallenge, "note", "paragraph"), "note", "paragraph"));
  }

  @Test
  void expiredChallengeCannotBeClaimed() {
    TerminalAuthorizationRegistry registry = newRegistry(0);
    String challenge = registry.issue("note", "paragraph", "execution-key");

    assertFalse(registry.claim(challenge,
        terminalProof("execution-key", challenge, "note", "paragraph"), "note", "paragraph"));
    assertEquals(0, registry.size());
  }

  @Test
  void challengeIsScopedToTheIssuingListener() {
    TerminalAuthorizationRegistry listener = newRegistry(1_000);
    TerminalAuthorizationRegistry otherListener = newRegistry(1_000);
    String challenge = listener.issue("note", "paragraph", "execution-key");
    String proof = terminalProof("execution-key", challenge, "note", "paragraph");

    assertFalse(otherListener.claim(challenge, proof, "note", "paragraph"));
    assertTrue(listener.claim(challenge, proof, "note", "paragraph"));
  }

  @Test
  void concurrentClaimsAllowOnlyOneSession() throws Exception {
    TerminalAuthorizationRegistry registry = newRegistry(1_000);
    String challenge = registry.issue("note", "paragraph", "execution-key");
    String proof = terminalProof("execution-key", challenge, "note", "paragraph");
    ExecutorService executor = Executors.newFixedThreadPool(2);
    Callable<Boolean> claim =
        () -> registry.claim(challenge, proof, "note", "paragraph");

    try {
      List<Future<Boolean>> results = executor.invokeAll(Arrays.asList(claim, claim));
      int successfulClaims = 0;
      for (Future<Boolean> result : results) {
        if (result.get()) {
          successfulClaims++;
        }
      }
      assertEquals(1, successfulClaims);
    } finally {
      executor.shutdownNow();
      assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  private TerminalAuthorizationRegistry newRegistry(long tokenTtlMillis) {
    return new TerminalAuthorizationRegistry(new SecureRandom(), FIXED_CLOCK, tokenTtlMillis);
  }

  private String terminalProof(
      String executionProofKey, String challenge, String noteId, String paragraphId) {
    return SessionProof.createTerminalProof(
        executionProofKey, challenge, noteId, paragraphId);
  }
}
