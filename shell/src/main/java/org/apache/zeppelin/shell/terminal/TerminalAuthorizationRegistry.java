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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.zeppelin.user.SessionProof;

/** Issues and atomically consumes short-lived capabilities for terminal WebSocket sessions. */
public class TerminalAuthorizationRegistry {
  static final long DEFAULT_CHALLENGE_TTL_MILLIS = TimeUnit.MINUTES.toMillis(2);

  private static final int CHALLENGE_BYTES = 32;
  private static final int ENCODED_VALUE_LENGTH = 43;

  private final SecureRandom secureRandom;
  private final Clock clock;
  private final long challengeTtlMillis;
  private final Map<String, PendingAuthorization> pendingAuthorizations = new HashMap<>();
  private final Map<String, String> terminalIdToChallengeDigest = new HashMap<>();

  TerminalAuthorizationRegistry() {
    this(new SecureRandom(), Clock.systemUTC(), DEFAULT_CHALLENGE_TTL_MILLIS);
  }

  TerminalAuthorizationRegistry(SecureRandom secureRandom, Clock clock, long challengeTtlMillis) {
    this.secureRandom = secureRandom;
    this.clock = clock;
    this.challengeTtlMillis = challengeTtlMillis;
  }

  public synchronized String issue(String noteId, String paragraphId, String executionProofKey) {
    removeExpired();

    String terminalId = formatId(noteId, paragraphId);
    String previousChallengeDigest = terminalIdToChallengeDigest.remove(terminalId);
    if (previousChallengeDigest != null) {
      pendingAuthorizations.remove(previousChallengeDigest);
    }

    byte[] challengeBytes = new byte[CHALLENGE_BYTES];
    secureRandom.nextBytes(challengeBytes);
    String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(challengeBytes);
    String expectedProof =
        SessionProof.createTerminalProof(executionProofKey, challenge, noteId, paragraphId);
    String challengeDigest = digestKey(challenge);
    pendingAuthorizations.put(challengeDigest,
        new PendingAuthorization(
            noteId, paragraphId, sha256(expectedProof), clock.millis() + challengeTtlMillis));
    terminalIdToChallengeDigest.put(terminalId, challengeDigest);
    return challenge;
  }

  public synchronized boolean claim(
      String challenge, String proof, String noteId, String paragraphId) {
    if (challenge == null || challenge.length() != ENCODED_VALUE_LENGTH
        || proof == null || proof.length() != ENCODED_VALUE_LENGTH
        || noteId == null || paragraphId == null) {
      return false;
    }

    removeExpired();
    String challengeDigest = digestKey(challenge);
    PendingAuthorization authorization = pendingAuthorizations.get(challengeDigest);
    if (authorization == null
        || !authorization.noteId.equals(noteId)
        || !authorization.paragraphId.equals(paragraphId)
        || !MessageDigest.isEqual(authorization.proofDigest, sha256(proof))) {
      return false;
    }

    pendingAuthorizations.remove(challengeDigest);
    terminalIdToChallengeDigest.remove(formatId(noteId, paragraphId), challengeDigest);
    return true;
  }

  synchronized int size() {
    removeExpired();
    return pendingAuthorizations.size();
  }

  private void removeExpired() {
    long now = clock.millis();
    Iterator<Map.Entry<String, PendingAuthorization>> iterator =
        pendingAuthorizations.entrySet().iterator();
    while (iterator.hasNext()) {
      Map.Entry<String, PendingAuthorization> entry = iterator.next();
      if (entry.getValue().expiresAtMillis <= now) {
        terminalIdToChallengeDigest.remove(
            formatId(entry.getValue().noteId, entry.getValue().paragraphId));
        iterator.remove();
      }
    }
  }

  private static String digestKey(String value) {
    return Base64.getEncoder().encodeToString(sha256(value));
  }

  private static byte[] sha256(String value) {
    try {
      MessageDigest messageDigest = MessageDigest.getInstance("SHA-256");
      return messageDigest.digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  private static String formatId(String noteId, String paragraphId) {
    return noteId + "@" + paragraphId;
  }

  private static final class PendingAuthorization {
    private final String noteId;
    private final String paragraphId;
    private final byte[] proofDigest;
    private final long expiresAtMillis;

    private PendingAuthorization(
        String noteId, String paragraphId, byte[] proofDigest, long expiresAtMillis) {
      this.noteId = noteId;
      this.paragraphId = paragraphId;
      this.proofDigest = proofDigest;
      this.expiresAtMillis = expiresAtMillis;
    }
  }
}
