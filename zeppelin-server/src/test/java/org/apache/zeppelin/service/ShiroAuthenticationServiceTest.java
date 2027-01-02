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
package org.apache.zeppelin.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.security.Principal;
import java.sql.Connection;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.naming.ldap.LdapContext;

import org.apache.commons.lang3.StringUtils;
import org.apache.shiro.authc.UsernamePasswordToken;
import org.apache.shiro.mgt.DefaultSecurityManager;
import org.apache.shiro.realm.jdbc.JdbcRealm;
import org.apache.shiro.realm.ldap.LdapContextFactory;
import org.apache.shiro.subject.SimplePrincipalCollection;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.lang.util.LifecycleUtils;
import org.apache.shiro.util.ThreadContext;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.NoteManager;
import org.apache.zeppelin.realm.RoleMappingLdapRealm;
import org.apache.zeppelin.realm.jwt.KnoxJwtRealm;
import org.apache.zeppelin.service.shiro.AbstractShiroTest;
import org.apache.zeppelin.storage.ConfigStorage;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ShiroAuthenticationServiceTest extends AbstractShiroTest {

  Subject subject;
  ShiroAuthenticationService shiroSecurityService;
  ZeppelinConfiguration zConf;

  @BeforeEach
  void setup() throws Exception {
    subject = mock(Subject.class);
    zConf = mock(ZeppelinConfiguration.class);
    when(zConf.getShiroPath()).thenReturn(StringUtils.EMPTY);
    setSubject(subject);
    shiroSecurityService = new ShiroAuthenticationService(zConf);
  }

  @Test
  void testGetMatchedUsersWithJdbcRealm() throws Exception {

    // given in-memory jdbcRealm with some users
    JdbcRealm realm = new JdbcRealm();
    JdbcDataSource dataSource = new JdbcDataSource();
    dataSource.setURL("jdbc:h2:mem:test;DB_CLOSE_DELAY=-1");
    dataSource.setUser("sa");
    realm.setDataSource(dataSource);

    LifecycleUtils.init(realm);
    DefaultSecurityManager securityManager = new DefaultSecurityManager(realm);
    ThreadContext.bind(securityManager);

    try (Connection conn = dataSource.getConnection(); Statement stmt = conn.createStatement()) {
      stmt.execute("CREATE TABLE users (username VARCHAR PRIMARY KEY, password VARCHAR)");
      stmt.execute("INSERT INTO users VALUES ('admin', '')");
      stmt.execute("INSERT INTO users VALUES ('admin1', '')");
      stmt.execute("INSERT INTO users VALUES ('test', '')");
    }

    // when
    List<String> users = shiroSecurityService.getMatchedUsers("adm", 1);

    // then
    assertEquals(1, users.size());
    assertEquals("admin", users.get(0));
  }

  @Test
  void canGetPrincipalName() {
    String expectedName = "java.security.Principal.getName()";
    setupPrincipalName(expectedName);
    assertEquals(expectedName, shiroSecurityService.getPrincipal());
  }

  @Test
  void testUsernameForceLowerCase() throws IOException, InterruptedException {
    String expectedName = "java.security.Principal.getName()";
    when(zConf.isUsernameForceLowerCase()).thenReturn(true);
    setupPrincipalName(expectedName);
    assertEquals(expectedName.toLowerCase(), shiroSecurityService.getPrincipal());
  }

  @Test
  void testKnoxGetRoles() {
    setupPrincipalName("test");

    KnoxJwtRealm realm = spy(new KnoxJwtRealm());
    LifecycleUtils.init(realm);
    Set<String> testRoles = new HashSet<String>();
    testRoles.add("role1");
    testRoles.add("role2");

    when(realm.mapGroupPrincipals("test")).thenReturn(testRoles);

    DefaultSecurityManager securityManager = new DefaultSecurityManager(realm);
    ThreadContext.bind(securityManager);

    Set<String> roles = shiroSecurityService.getAssociatedRoles();
    assertEquals(testRoles, roles);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void mappedLdapRoleAllowsReadingRoleRestrictedNote(boolean ldapFirst) throws Exception {
    RoleMappingLdapRealm realm = new RoleMappingLdapRealm();
    realm.setUserDnTemplate("uid={0},ou=people,dc=example,dc=org");
    realm.setRolesByUsername(Map.of("alice", "analyst"));
    LdapContextFactory contextFactory = mock(LdapContextFactory.class);
    String dn = "uid=alice,ou=people,dc=example,dc=org";
    LdapContext context = mock(LdapContext.class);
    when(contextFactory.getLdapContext(eq(dn), aryEq("password".toCharArray())))
        .thenReturn(context);
    when(contextFactory.getSystemLdapContext()).thenReturn(mock(LdapContext.class));
    realm.setContextFactory(contextFactory);

    KnoxJwtRealm knox = spy(new KnoxJwtRealm());
    LifecycleUtils.init(knox);
    doReturn(Set.of("research")).when(knox).mapGroupPrincipals("alice");
    DefaultSecurityManager securityManager =
        new DefaultSecurityManager(ldapFirst ? List.of(realm, knox) : List.of(knox, realm));
    Subject alice = new Subject.Builder(securityManager).buildSubject();
    setSubject(alice);
    try {
      alice.login(new UsernamePasswordToken("alice", "password"));
      verify(contextFactory).getLdapContext(eq(dn), aryEq("password".toCharArray()));

      NoteManager notes = mock(NoteManager.class);
      when(notes.getNotesInfo()).thenReturn(Map.of());
      AuthorizationService authorization =
          new AuthorizationService(notes, zConf, mock(ConfigStorage.class));
      String noteId = "analyst-only";
      authorization.createNoteAuth(noteId, new AuthenticationInfo("owner"));
      authorization.setReaders(noteId, Set.of("analyst"));

      Set<String> roles = shiroSecurityService.getAssociatedRoles();
      assertEquals(Set.of("analyst", "research"), roles);
      Set<String> entities = new HashSet<>(roles);
      entities.add(shiroSecurityService.getPrincipal());
      assertTrue(authorization.isReader(noteId, entities));
      entities.remove("analyst");
      assertFalse(authorization.isReader(noteId, entities));
    } finally {
      alice.logout();
      LifecycleUtils.destroy(securityManager);
    }
  }

  @Test
  void mappedLdapDefaultRoleDoesNotApplyToAnotherRealm() {
    RoleMappingLdapRealm ldap = new RoleMappingLdapRealm();
    ldap.setDefaultRole("guest");
    KnoxJwtRealm knox = spy(new KnoxJwtRealm());
    LifecycleUtils.init(knox);
    doReturn(Set.of("analyst")).when(knox).mapGroupPrincipals("alice");

    when(subject.isAuthenticated()).thenReturn(true);
    when(subject.getPrincipal()).thenReturn("alice");
    SimplePrincipalCollection principals = new SimplePrincipalCollection("alice", knox.getName());
    when(subject.getPrincipals()).thenReturn(principals);
    DefaultSecurityManager securityManager = new DefaultSecurityManager(List.of(ldap, knox));
    ThreadContext.bind(securityManager);
    try {
      assertEquals(Set.of("analyst"), shiroSecurityService.getAssociatedRoles());
    } finally {
      LifecycleUtils.destroy(securityManager);
    }
  }

  @AfterEach
  public void tearDownSubject() {
    clearSubject();
  }

  private void setupPrincipalName(String expectedName) {
    when(subject.isAuthenticated()).thenReturn(true);
    when(subject.getPrincipal()).thenReturn(new TestPrincipal(expectedName));
  }

  public class TestPrincipal implements Principal {

    private String username;

    public TestPrincipal(String username) {
      this.username = username;
    }

    public String getUsername() {
      return username;
    }

    @Override
    public String getName() {
      return String.valueOf(username);
    }
  }
}
