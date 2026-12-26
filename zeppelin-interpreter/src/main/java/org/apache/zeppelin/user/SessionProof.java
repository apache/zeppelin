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

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.apache.commons.lang3.StringUtils;

/** Creates purpose- and context-bound proofs from a server-generated execution key. */
public final class SessionProof {
  private static final String HMAC_ALGORITHM = "HmacSHA256";
  private static final int KEY_BYTES = 32;
  private static final SecureRandom SECURE_RANDOM = new SecureRandom();

  private SessionProof() {
  }

  public static String generateKey() {
    byte[] key = new byte[KEY_BYTES];
    SECURE_RANDOM.nextBytes(key);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(key);
  }

  public static String createTerminalProof(
      String key, String challenge, String noteId, String paragraphId) {
    return create(key, "terminal-websocket-v1", challenge, noteId, paragraphId);
  }

  public static String create(String key, String purpose, String... context) {
    if (StringUtils.isEmpty(key)) {
      throw new IllegalArgumentException("A proof key is required");
    }
    if (StringUtils.isEmpty(purpose)) {
      throw new IllegalArgumentException("A proof purpose is required");
    }

    try {
      Mac mac = Mac.getInstance(HMAC_ALGORITHM);
      mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
      update(mac, purpose);
      for (String component : context) {
        update(mac, component);
      }
      return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Unable to create session proof", e);
    }
  }

  private static void update(Mac mac, String value) {
    if (value == null) {
      throw new IllegalArgumentException("Proof context cannot contain null values");
    }
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    mac.update((byte) (bytes.length >>> 24));
    mac.update((byte) (bytes.length >>> 16));
    mac.update((byte) (bytes.length >>> 8));
    mac.update((byte) bytes.length);
    mac.update(bytes);
  }
}
