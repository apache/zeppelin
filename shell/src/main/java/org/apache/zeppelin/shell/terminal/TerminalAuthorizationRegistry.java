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
import java.util.Objects;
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
  private final Map<TerminalScope, String> terminalScopeToChallengeDigest = new HashMap<>();

  TerminalAuthorizationRegistry() {
    this(new SecureRandom(), Clock.systemUTC(), DEFAULT_CHALLENGE_TTL_MILLIS);
  }

  TerminalAuthorizationRegistry(SecureRandom secureRandom, Clock clock, long challengeTtlMillis) {
    this.secureRandom = secureRandom;
    this.clock = clock;
    this.challengeTtlMillis = challengeTtlMillis;
  }

  public synchronized String issue(
      String noteId, String paragraphId, String executionOwner, String executionProofKey) {
    if (executionOwner == null || executionOwner.isEmpty()) {
      throw new IllegalArgumentException("A terminal execution owner is required");
    }
    removeExpired();

    TerminalScope terminalScope = new TerminalScope(noteId, paragraphId, executionOwner);
    String previousChallengeDigest = terminalScopeToChallengeDigest.remove(terminalScope);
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
            terminalScope, sha256(expectedProof), clock.millis() + challengeTtlMillis));
    terminalScopeToChallengeDigest.put(terminalScope, challengeDigest);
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
        || !authorization.scope.noteId.equals(noteId)
        || !authorization.scope.paragraphId.equals(paragraphId)
        || !MessageDigest.isEqual(authorization.proofDigest, sha256(proof))) {
      return false;
    }

    pendingAuthorizations.remove(challengeDigest);
    terminalScopeToChallengeDigest.remove(authorization.scope, challengeDigest);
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
        terminalScopeToChallengeDigest.remove(entry.getValue().scope, entry.getKey());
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

  private static final class TerminalScope {
    private final String noteId;
    private final String paragraphId;
    private final String executionOwner;

    private TerminalScope(String noteId, String paragraphId, String executionOwner) {
      this.noteId = Objects.requireNonNull(noteId, "noteId");
      this.paragraphId = Objects.requireNonNull(paragraphId, "paragraphId");
      this.executionOwner = executionOwner;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof TerminalScope)) {
        return false;
      }
      TerminalScope that = (TerminalScope) other;
      return noteId.equals(that.noteId)
          && paragraphId.equals(that.paragraphId)
          && executionOwner.equals(that.executionOwner);
    }

    @Override
    public int hashCode() {
      return Objects.hash(noteId, paragraphId, executionOwner);
    }
  }

  private static final class PendingAuthorization {
    private final TerminalScope scope;
    private final byte[] proofDigest;
    private final long expiresAtMillis;

    private PendingAuthorization(
        TerminalScope scope, byte[] proofDigest, long expiresAtMillis) {
      this.scope = scope;
      this.proofDigest = proofDigest;
      this.expiresAtMillis = expiresAtMillis;
    }
  }
}
