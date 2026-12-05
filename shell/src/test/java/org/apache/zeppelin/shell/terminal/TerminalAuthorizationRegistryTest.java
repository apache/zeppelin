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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalAuthorizationRegistryTest {
  private static final Clock FIXED_CLOCK =
      Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC);

  @Test
  void proofCanBeClaimedOnlyOnce() {
    TerminalAuthorizationRegistry registry = newRegistry(1_000);
    String challenge = registry.issue("note", "paragraph", "owner", "execution-key");
    String proof = terminalProof("execution-key", challenge, "note", "paragraph");

    assertTrue(registry.claim(challenge, proof, "note", "paragraph"));
    assertFalse(registry.claim(challenge, proof, "note", "paragraph"));
  }

  @Test
  void proofIsBoundToExecutionKeyAndExactNoteAndParagraph() {
    TerminalAuthorizationRegistry registry = newRegistry(1_000);
    String challenge = registry.issue("note", "paragraph", "owner", "execution-key");
    String proof = terminalProof("execution-key", challenge, "note", "paragraph");

    assertFalse(registry.claim(challenge,
        terminalProof("other-key", challenge, "note", "paragraph"), "note", "paragraph"));
    assertFalse(registry.claim(challenge, proof, "other-note", "paragraph"));
    assertFalse(registry.claim(challenge, proof, "note", "other-paragraph"));
    assertTrue(registry.claim(challenge, proof, "note", "paragraph"));
  }

  @Test
  void rerunRevokesOnlyTheSameOwnersPreviousChallenge() {
    TerminalAuthorizationRegistry registry = newRegistry(1_000);
    String oldAliceChallenge =
        registry.issue("note", "paragraph", "alice", "alice-old-key");
    String bobChallenge =
        registry.issue("note", "paragraph", "bob", "bob-key");
    String newAliceChallenge =
        registry.issue("note", "paragraph", "alice", "alice-new-key");

    assertNotEquals(oldAliceChallenge, newAliceChallenge);
    assertEquals(2, registry.size());
    assertFalse(registry.claim(
        oldAliceChallenge,
        terminalProof("alice-old-key", oldAliceChallenge, "note", "paragraph"),
        "note", "paragraph"));
    assertTrue(registry.claim(
        bobChallenge,
        terminalProof("bob-key", bobChallenge, "note", "paragraph"),
        "note", "paragraph"));
    assertTrue(registry.claim(
        newAliceChallenge,
        terminalProof("alice-new-key", newAliceChallenge, "note", "paragraph"),
        "note", "paragraph"));
  }

  @Test
  void differentOwnersKeepIndependentChallengesForTheSameParagraph() {
    TerminalAuthorizationRegistry registry = newRegistry(1_000);
    String aliceChallenge =
        registry.issue("note", "paragraph", "alice", "alice-key");
    String bobChallenge =
        registry.issue("note", "paragraph", "bob", "bob-key");

    assertEquals(2, registry.size());
    assertTrue(registry.claim(
        aliceChallenge,
        terminalProof("alice-key", aliceChallenge, "note", "paragraph"),
        "note", "paragraph"));
    assertTrue(registry.claim(
        bobChallenge,
        terminalProof("bob-key", bobChallenge, "note", "paragraph"),
        "note", "paragraph"));
  }

  @Test
  void missingExecutionOwnerFailsClosed() {
    TerminalAuthorizationRegistry registry = newRegistry(1_000);

    assertThrows(IllegalArgumentException.class,
        () -> registry.issue("note", "paragraph", null, "execution-key"));
    assertThrows(IllegalArgumentException.class,
        () -> registry.issue("note", "paragraph", "", "execution-key"));
  }

  @Test
  void expiredChallengeCannotBeClaimed() {
    TerminalAuthorizationRegistry registry = newRegistry(0);
    String challenge = registry.issue("note", "paragraph", "owner", "execution-key");

    assertFalse(registry.claim(challenge,
        terminalProof("execution-key", challenge, "note", "paragraph"), "note", "paragraph"));
    assertEquals(0, registry.size());
  }

  @Test
  void challengeIsScopedToTheIssuingListener() {
    TerminalAuthorizationRegistry listener = newRegistry(1_000);
    TerminalAuthorizationRegistry otherListener = newRegistry(1_000);
    String challenge = listener.issue("note", "paragraph", "owner", "execution-key");
    String proof = terminalProof("execution-key", challenge, "note", "paragraph");

    assertFalse(otherListener.claim(challenge, proof, "note", "paragraph"));
    assertTrue(listener.claim(challenge, proof, "note", "paragraph"));
  }

  @Test
  void concurrentClaimsAllowOnlyOneSession() throws Exception {
    TerminalAuthorizationRegistry registry = newRegistry(1_000);
    String challenge = registry.issue("note", "paragraph", "owner", "execution-key");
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
