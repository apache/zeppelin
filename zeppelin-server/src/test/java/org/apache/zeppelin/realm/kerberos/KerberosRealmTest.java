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

package org.apache.zeppelin.realm.kerberos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;
import java.util.Properties;

import jakarta.ws.rs.core.Cookie;

import org.apache.hadoop.security.authentication.client.KerberosAuthenticator;
import org.apache.hadoop.security.authentication.server.AuthenticationToken;
import org.apache.hadoop.security.authentication.util.RandomSignerSecretProvider;
import org.apache.hadoop.security.authentication.util.Signer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class KerberosRealmTest {
  private Signer originalSigner;
  private RandomSignerSecretProvider secretProvider;
  private Signer signer;

  @BeforeEach
  void setUp() throws Exception {
    originalSigner = getStaticSigner();
    secretProvider = new RandomSignerSecretProvider();
    secretProvider.init(new Properties(), null, 3600);
    signer = new Signer(secretProvider);
    setStaticSigner(signer);
  }

  @AfterEach
  void tearDown() throws Exception {
    setStaticSigner(originalSigner);
    secretProvider.destroy();
  }

  @Test
  void rejectsUnsignedAuthorizationCookie() {
    AuthenticationToken token = validToken("alice");

    assertThrows(org.apache.shiro.authc.AuthenticationException.class,
        () -> KerberosRealm.getKerberosTokenFromCookies(authorizationCookie(token.toString())));
  }

  @Test
  void rejectsAuthorizationCookieWithModifiedPrincipal() throws Exception {
    AuthenticationToken token = validToken("alice");
    String signedToken = signer.sign(token.toString());
    String modifiedToken = signedToken.replace("u=alice", "u=bob");

    assertThrows(org.apache.shiro.authc.AuthenticationException.class,
        () -> KerberosRealm.getKerberosTokenFromCookies(authorizationCookie(modifiedToken)));
  }

  @Test
  void acceptsSignedAuthorizationCookie() throws Exception {
    AuthenticationToken token = validToken("alice");

    KerberosToken kerberosToken = KerberosRealm.getKerberosTokenFromCookies(
        authorizationCookie(signer.sign(token.toString())));

    assertEquals("alice", kerberosToken.getPrincipal());
    assertEquals(token.toString(), kerberosToken.getCredentials());
  }

  @Test
  void rejectsAuthorizationCookieWhenSignerIsUnavailable() throws Exception {
    String signedToken = signer.sign(validToken("alice").toString());
    setStaticSigner(null);

    assertThrows(org.apache.shiro.authc.AuthenticationException.class,
        () -> KerberosRealm.getKerberosTokenFromCookies(
            authorizationCookie(signedToken)));
  }

  private static AuthenticationToken validToken(String user) {
    AuthenticationToken token = new AuthenticationToken(user, user + "@EXAMPLE.COM", "kerberos");
    token.setExpires(System.currentTimeMillis() + 3600000);
    return token;
  }

  private static Map<String, Cookie> authorizationCookie(String token) {
    Cookie cookie = new Cookie(KerberosAuthenticator.AUTHORIZATION,
        KerberosAuthenticator.NEGOTIATE + " " + token);
    return Collections.singletonMap(KerberosAuthenticator.AUTHORIZATION, cookie);
  }

  private static Signer getStaticSigner() throws Exception {
    Field field = KerberosRealm.class.getDeclaredField("signer");
    field.setAccessible(true);
    return (Signer) field.get(null);
  }

  private static void setStaticSigner(Signer signer) throws Exception {
    Field field = KerberosRealm.class.getDeclaredField("signer");
    field.setAccessible(true);
    field.set(null, signer);
  }
}
