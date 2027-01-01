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
package org.apache.zeppelin.ticket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.common.base.Ticker;
import java.io.Serializable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import org.apache.shiro.SecurityUtils;
import org.apache.shiro.UnavailableSecurityManagerException;
import org.apache.shiro.mgt.SecurityManager;
import org.apache.shiro.session.ExpiredSessionException;
import org.apache.shiro.session.Session;
import org.apache.shiro.session.mgt.SessionKey;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TicketContainerTest {
  private static final long TTL_MILLIS = 1_000;

  private final TestTicker ticker = new TestTicker();
  private final Map<Serializable, Session> sessions = new HashMap<>();
  private final Set<Serializable> expiredSessions = new HashSet<>();
  private SecurityManager securityManager;
  private TicketContainer container;

  @BeforeEach
  void setUp() {
    securityManager = mock(SecurityManager.class);
    when(securityManager.getSession(any(SessionKey.class))).thenAnswer(invocation -> {
      Serializable sessionId = ((SessionKey) invocation.getArgument(0)).getSessionId();
      if (expiredSessions.contains(sessionId)) {
        throw new ExpiredSessionException();
      }
      return sessions.get(sessionId);
    });
    container = new TicketContainer(ticker, TTL_MILLIS, () -> securityManager);
  }

  @Test
  void acceptsAnonymousTicket() {
    assertSame(TicketContainer.ANONYMOUS_ENTRY,
        container.authenticate("anonymous", "anonymous"));
  }

  @Test
  void refusesTicketForUnauthenticatedSubject() {
    Subject subject = mock(Subject.class);

    assertNull(container.issue(subject, "alice", Set.of("users")));
  }

  @Test
  void reusesTicketAcrossConnectionsInOneSession() {
    SessionFixture fixture = authenticatedSession("session-1");

    TicketContainer.Entry first = container.issue(fixture.subject, "alice", Set.of("users"));
    TicketContainer.Entry second = container.issue(fixture.subject, "alice", Set.of("users"));

    assertSame(first, second);
    assertSame(first, container.authenticate("alice", first.getTicket()));
    assertTrue(container.canReplace(first, second));
  }

  @Test
  void issuesIndependentTicketsForSeparateSessions() {
    SessionFixture firstSession = authenticatedSession("session-1");
    SessionFixture secondSession = authenticatedSession("session-2");

    TicketContainer.Entry first =
        container.issue(firstSession.subject, "alice", Set.of("users"));
    TicketContainer.Entry second =
        container.issue(secondSession.subject, "alice", Set.of("users"));

    assertNotEquals(first.getTicket(), second.getTicket());
    assertFalse(container.canReplace(first, second));
  }

  @Test
  void refusesReplacementAcrossSecurityManagersWithSameSessionId() {
    SecurityManager otherSecurityManager = mock(SecurityManager.class);
    TicketContainer otherContainer =
        new TicketContainer(ticker, TTL_MILLIS, () -> otherSecurityManager);
    SessionFixture firstSession = authenticatedSession("shared-session-id");
    SessionFixture otherSession = authenticatedSession("shared-session-id");

    TicketContainer.Entry first =
        container.issue(firstSession.subject, "alice", Set.of("users"));
    TicketContainer.Entry other =
        otherContainer.issue(otherSession.subject, "alice", Set.of("users"));

    assertFalse(container.canReplace(first, other));
  }

  @Test
  void rotatesTicketWhenRolesChange() {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry elevated =
        container.issue(fixture.subject, "alice", Set.of("users", "admin"));

    TicketContainer.Entry reduced =
        container.issue(fixture.subject, "alice", Set.of("users"));

    assertNotEquals(elevated.getTicket(), reduced.getTicket());
    assertEquals(Set.of("users"), reduced.getRoles());
    assertNull(container.authenticate("alice", elevated.getTicket()));
    assertSame(reduced, container.authenticate("alice", reduced.getTicket()));
    assertTrue(container.canReplace(elevated, reduced));
  }

  @Test
  void expiresAndRotatesTicketAfterAbsoluteLifetime() {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry expired =
        container.issue(fixture.subject, "alice", Set.of("users"));

    ticker.advance(TTL_MILLIS, TimeUnit.MILLISECONDS);

    assertNull(container.authenticate("alice", expired.getTicket()));
    TicketContainer.Entry replacement =
        container.issue(fixture.subject, "alice", Set.of("users"));
    assertNotEquals(expired.getTicket(), replacement.getTicket());
  }

  @Test
  void rejectsTicketAfterLogout() {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry ticket =
        container.issue(fixture.subject, "alice", Set.of("users"));

    container.revoke(fixture.subject);

    assertNull(container.authenticate("alice", ticket.getTicket()));
  }

  @Test
  void rejectsTicketAfterSessionDestruction() {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry ticket =
        container.issue(fixture.subject, "alice", Set.of("users"));

    sessions.remove("session-1");

    assertNull(container.authenticate("alice", ticket.getTicket()));
  }

  @Test
  void rejectsTicketAfterShiroSessionExpiry() {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry ticket =
        container.issue(fixture.subject, "alice", Set.of("users"));

    expiredSessions.add("session-1");

    assertNull(container.authenticate("alice", ticket.getTicket()));
  }

  @Test
  void rejectsPrincipalMismatch() {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry ticket =
        container.issue(fixture.subject, "alice", Set.of("users"));

    assertNull(container.authenticate("mallory", ticket.getTicket()));
  }

  @Test
  void resolvesTicketWithIssuingSecurityManager() {
    SecurityManager issuingSecurityManager = securityManager;
    SecurityManager unrelatedSecurityManager = mock(SecurityManager.class);
    SecurityManager previousThreadSecurityManager = ThreadContext.unbindSecurityManager();
    SecurityManager previousStaticSecurityManager = null;
    try {
      previousStaticSecurityManager = SecurityUtils.getSecurityManager();
    } catch (UnavailableSecurityManagerException ignored) {
      // No process-wide security manager was configured before this test.
    }

    try {
      SecurityUtils.setSecurityManager(unrelatedSecurityManager);
      ThreadContext.bind(issuingSecurityManager);
      TicketContainer contextBoundContainer =
          new TicketContainer(ticker, TTL_MILLIS, SecurityUtils::getSecurityManager);
      SessionFixture fixture = authenticatedSession("session-1");
      TicketContainer.Entry ticket =
          contextBoundContainer.issue(fixture.subject, "alice", Set.of("users"));

      ThreadContext.unbindSecurityManager();

      assertSame(ticket, contextBoundContainer.authenticate("alice", ticket.getTicket()));
      verify(issuingSecurityManager).getSession(any(SessionKey.class));
      verify(unrelatedSecurityManager, never()).getSession(any(SessionKey.class));

      sessions.remove("session-1");
      assertNull(contextBoundContainer.authenticate("alice", ticket.getTicket()));
    } finally {
      ThreadContext.unbindSecurityManager();
      SecurityUtils.setSecurityManager(previousStaticSecurityManager);
      if (previousThreadSecurityManager != null) {
        ThreadContext.bind(previousThreadSecurityManager);
      }
    }
  }

  @Test
  void revokeWaitsForAnAdmittedTicketUse() throws Exception {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry ticket =
        container.issue(fixture.subject, "alice", Set.of("users"));
    CountDownLatch actionStarted = new CountDownLatch(1);
    CountDownLatch releaseAction = new CountDownLatch(1);
    CountDownLatch revokeStarted = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);

    Future<Boolean> use = executor.submit(() -> container.runIfValid(
        "alice", ticket.getTicket(), () -> {
          actionStarted.countDown();
          try {
            if (!releaseAction.await(5, TimeUnit.SECONDS)) {
              throw new AssertionError("Timed out waiting to release ticket use");
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while using ticket", e);
          }
        }));
    try {
      assertTrue(actionStarted.await(5, TimeUnit.SECONDS));
      Future<?> revoke = executor.submit(() -> {
        revokeStarted.countDown();
        container.revoke(fixture.subject);
      });
      assertTrue(revokeStarted.await(5, TimeUnit.SECONDS));
      assertThrows(TimeoutException.class, () -> revoke.get(100, TimeUnit.MILLISECONDS));

      releaseAction.countDown();
      assertTrue(use.get(5, TimeUnit.SECONDS));
      revoke.get(5, TimeUnit.SECONDS);
      assertNull(container.authenticate("alice", ticket.getTicket()));
    } finally {
      releaseAction.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void concurrentIssuersJoinTheSamePredecessorDrain() throws Exception {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry elevated =
        container.issue(fixture.subject, "alice", Set.of("users", "admin"));
    CountDownLatch actionStarted = new CountDownLatch(1);
    CountDownLatch releaseAction = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(3);

    Future<Boolean> use = executor.submit(() -> container.runIfValid(
        "alice", elevated.getTicket(), () -> awaitLatch(actionStarted, releaseAction)));
    try {
      assertTrue(actionStarted.await(5, TimeUnit.SECONDS));
      Future<TicketContainer.Entry> firstIssue = executor.submit(
          () -> container.issue(fixture.subject, "alice", Set.of("users")));
      awaitCondition(() -> container.authenticate("alice", elevated.getTicket()) == null);
      CountDownLatch secondIssueStarted = new CountDownLatch(1);
      Future<TicketContainer.Entry> secondIssue = executor.submit(() -> {
        secondIssueStarted.countDown();
        return container.issue(fixture.subject, "alice", Set.of("users"));
      });
      assertTrue(secondIssueStarted.await(5, TimeUnit.SECONDS));

      assertThrows(TimeoutException.class,
          () -> firstIssue.get(100, TimeUnit.MILLISECONDS));
      assertThrows(TimeoutException.class,
          () -> secondIssue.get(100, TimeUnit.MILLISECONDS));

      releaseAction.countDown();
      assertTrue(use.get(5, TimeUnit.SECONDS));
      TicketContainer.Entry replacement = firstIssue.get(5, TimeUnit.SECONDS);
      assertSame(replacement, secondIssue.get(5, TimeUnit.SECONDS));
      assertEquals(Set.of("users"), replacement.getRoles());
    } finally {
      releaseAction.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void concurrentRevokersJoinTheSamePredecessorDrain() throws Exception {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry ticket =
        container.issue(fixture.subject, "alice", Set.of("users"));
    CountDownLatch actionStarted = new CountDownLatch(1);
    CountDownLatch releaseAction = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(3);

    Future<Boolean> use = executor.submit(() -> container.runIfValid(
        "alice", ticket.getTicket(), () -> awaitLatch(actionStarted, releaseAction)));
    try {
      assertTrue(actionStarted.await(5, TimeUnit.SECONDS));
      Future<?> firstRevoke = executor.submit(() -> container.revoke(fixture.subject));
      awaitCondition(() -> container.authenticate("alice", ticket.getTicket()) == null);
      CountDownLatch secondRevokeStarted = new CountDownLatch(1);
      Future<?> secondRevoke = executor.submit(() -> {
        secondRevokeStarted.countDown();
        container.revoke(fixture.subject);
      });
      assertTrue(secondRevokeStarted.await(5, TimeUnit.SECONDS));

      assertThrows(TimeoutException.class,
          () -> firstRevoke.get(100, TimeUnit.MILLISECONDS));
      assertThrows(TimeoutException.class,
          () -> secondRevoke.get(100, TimeUnit.MILLISECONDS));

      releaseAction.countDown();
      assertTrue(use.get(5, TimeUnit.SECONDS));
      firstRevoke.get(5, TimeUnit.SECONDS);
      secondRevoke.get(5, TimeUnit.SECONDS);
      assertNull(container.authenticate("alice", ticket.getTicket()));
    } finally {
      releaseAction.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void revokeAndConcurrentIssueCannotResurrectTheSessionTicket() throws Exception {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry ticket =
        container.issue(fixture.subject, "alice", Set.of("users"));
    CountDownLatch actionStarted = new CountDownLatch(1);
    CountDownLatch releaseAction = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(3);

    Future<Boolean> use = executor.submit(() -> container.runIfValid(
        "alice", ticket.getTicket(), () -> awaitLatch(actionStarted, releaseAction)));
    try {
      assertTrue(actionStarted.await(5, TimeUnit.SECONDS));
      Future<?> revoke = executor.submit(() -> container.revoke(fixture.subject));
      awaitCondition(() -> container.authenticate("alice", ticket.getTicket()) == null);
      CountDownLatch concurrentIssueStarted = new CountDownLatch(1);
      Future<TicketContainer.Entry> concurrentIssue = executor.submit(() -> {
        concurrentIssueStarted.countDown();
        return container.issue(fixture.subject, "alice", Set.of("users"));
      });
      assertTrue(concurrentIssueStarted.await(5, TimeUnit.SECONDS));

      assertThrows(TimeoutException.class, () -> revoke.get(100, TimeUnit.MILLISECONDS));
      assertThrows(TimeoutException.class,
          () -> concurrentIssue.get(100, TimeUnit.MILLISECONDS));

      releaseAction.countDown();
      assertTrue(use.get(5, TimeUnit.SECONDS));
      revoke.get(5, TimeUnit.SECONDS);
      assertNull(concurrentIssue.get(5, TimeUnit.SECONDS));
      assertNull(container.issue(fixture.subject, "alice", Set.of("users")));
    } finally {
      releaseAction.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void revokedTombstoneDoesNotBlockAFreshSessionForTheSamePrincipal() {
    SessionFixture revoked = authenticatedSession("session-1");
    container.issue(revoked.subject, "alice", Set.of("users"));
    container.revoke(revoked.subject);

    assertNull(container.issue(revoked.subject, "alice", Set.of("users")));

    SessionFixture fresh = authenticatedSession("session-2");
    assertNotNull(container.issue(fresh.subject, "alice", Set.of("users")));
  }

  @Test
  void transitionDrainDoesNotBlockAnIndependentSession() throws Exception {
    SessionFixture first = authenticatedSession("session-1");
    SessionFixture second = authenticatedSession("session-2");
    TicketContainer.Entry firstTicket =
        container.issue(first.subject, "alice", Set.of("users", "admin"));
    CountDownLatch actionStarted = new CountDownLatch(1);
    CountDownLatch releaseAction = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(3);

    Future<Boolean> use = executor.submit(() -> container.runIfValid(
        "alice", firstTicket.getTicket(), () -> awaitLatch(actionStarted, releaseAction)));
    try {
      assertTrue(actionStarted.await(5, TimeUnit.SECONDS));
      Future<TicketContainer.Entry> rotation = executor.submit(
          () -> container.issue(first.subject, "alice", Set.of("users")));
      awaitCondition(() -> container.authenticate("alice", firstTicket.getTicket()) == null);

      Future<TicketContainer.Entry> independent = executor.submit(
          () -> container.issue(second.subject, "bob", Set.of("users")));
      assertEquals("bob", independent.get(1, TimeUnit.SECONDS).getPrincipal());
      assertThrows(TimeoutException.class,
          () -> rotation.get(100, TimeUnit.MILLISECONDS));

      releaseAction.countDown();
      assertTrue(use.get(5, TimeUnit.SECONDS));
      assertEquals(Set.of("users"), rotation.get(5, TimeUnit.SECONDS).getRoles());
    } finally {
      releaseAction.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void expiredKnownEntryCannotAdmitAnotherUse() {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry ticket =
        container.issue(fixture.subject, "alice", Set.of("users"));
    boolean[] actionRan = {false};

    ticker.advance(TTL_MILLIS, TimeUnit.MILLISECONDS);

    assertFalse(container.runIfValid(
        "alice", ticket.getTicket(), () -> actionRan[0] = true));
    assertFalse(actionRan[0]);
    assertNull(container.authenticate("alice", ticket.getTicket()));
  }

  @Test
  void reentrantRetirementFailsBeforeChangingSessionOrCache() {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry ticket =
        container.issue(fixture.subject, "alice", Set.of("users", "admin"));

    assertTrue(container.runIfValid("alice", ticket.getTicket(), () -> {
      assertThrows(IllegalStateException.class,
          () -> container.issue(fixture.subject, "alice", Set.of("users")));
      assertThrows(IllegalStateException.class, () -> container.revoke(fixture.subject));
    }));

    assertSame(ticket, container.authenticate("alice", ticket.getTicket()));
    assertTrue(fixture.attributes.containsValue(ticket.getTicket()));
  }

  @Test
  void failedRotationLeavesNoUsableOldOrReplacementTicket() {
    SessionFixture fixture = authenticatedSession("session-1");
    TicketContainer.Entry ticket =
        container.issue(fixture.subject, "alice", Set.of("users", "admin"));
    doThrow(new InvalidSessionException()).when(fixture.session).setAttribute(
        anyString(), org.mockito.ArgumentMatchers.any());

    assertNull(container.issue(fixture.subject, "alice", Set.of("users")));

    assertNull(container.authenticate("alice", ticket.getTicket()));
  }

  @Test
  @SuppressWarnings("deprecation")
  void legacyJvmDescriptorsLinkWithoutRestoringPrincipalOnlyIssuance() throws Throwable {
    MethodHandles.Lookup lookup = MethodHandles.lookup();
    MethodHandle constructor = lookup.findConstructor(
        TicketContainer.class, MethodType.methodType(void.class));
    lookup.findVirtual(TicketContainer.class, "isValid",
        MethodType.methodType(boolean.class, String.class, String.class));
    lookup.findVirtual(TicketContainer.class, "getTicketEntry",
        MethodType.methodType(TicketContainer.Entry.class, String.class, Set.class));
    lookup.findVirtual(TicketContainer.class, "getTicket",
        MethodType.methodType(String.class, String.class, Set.class));
    lookup.findVirtual(TicketContainer.class, "getTicketEntry",
        MethodType.methodType(TicketContainer.Entry.class, String.class));
    lookup.findVirtual(TicketContainer.class, "removeTicket",
        MethodType.methodType(void.class, String.class));
    MethodHandle entryConstructor = lookup.findConstructor(TicketContainer.Entry.class,
        MethodType.methodType(void.class, String.class, String.class, Set.class));
    MethodHandle lastAccessTime = lookup.findGetter(
        TicketContainer.Entry.class, "lastAccessTime", long.class);

    TicketContainer legacy = (TicketContainer) constructor.invoke();
    TicketContainer.Entry linkedEntry =
        (TicketContainer.Entry) entryConstructor.invoke("ticket", "alice", Set.of("users"));
    assertTrue((long) lastAccessTime.invoke(linkedEntry) > 0);
    assertSame(TicketContainer.ANONYMOUS_ENTRY,
        legacy.getTicketEntry("anonymous", Set.of()));
    assertSame(TicketContainer.ANONYMOUS_ENTRY, legacy.getTicketEntry("anonymous"));
    assertEquals("anonymous", legacy.getTicket("anonymous", Set.of()));

    Subject previous = ThreadContext.unbindSubject();
    try {
      assertNull(legacy.getTicketEntry("background-user", Set.of("users")));
      legacy.removeTicket("background-user");
    } finally {
      if (previous != null) {
        ThreadContext.bind(previous);
      }
    }
  }

  @Test
  @SuppressWarnings("deprecation")
  void legacyPrincipalLookupReturnsOnlyTheCurrentSessionsExactEntry() {
    SessionFixture first = authenticatedSession("session-1");
    SessionFixture second = authenticatedSession("session-2");
    TicketContainer.Entry firstEntry =
        container.issue(first.subject, "alice", Set.of("users"));
    TicketContainer.Entry secondEntry =
        container.issue(second.subject, "alice", Set.of("users"));

    Subject previous = ThreadContext.unbindSubject();
    try {
      ThreadContext.bind(first.subject);
      assertSame(firstEntry, container.getTicketEntry("alice"));
      assertSame(firstEntry, container.getTicketEntry("alice", Set.of("users")));
      assertEquals(firstEntry.getTicket(), container.getTicket("alice", Set.of("users")));
      assertNull(container.getTicketEntry("bob"));
      assertNull(container.getTicketEntry("bob", Set.of("users")));
      assertNull(container.getTicketEntry("alice", Set.of("admin")));
      assertNull(container.getTicket("alice", Set.of("admin")));
      assertNull(container.getTicketEntry(firstEntry.getTicket()));

      ThreadContext.bind(second.subject);
      assertSame(secondEntry, container.getTicketEntry("alice"));
      assertNotEquals(firstEntry.getTicket(), secondEntry.getTicket());
    } finally {
      ThreadContext.unbindSubject();
      if (previous != null) {
        ThreadContext.bind(previous);
      }
    }
  }

  @Test
  @SuppressWarnings("deprecation")
  void legacyRemovalMatchesTheCanonicalSessionEntryPrincipal() {
    SessionFixture fixture = authenticatedSession("session-1");
    when(fixture.subject.getPrincipal()).thenReturn("ALICE");
    TicketContainer.Entry entry =
        container.issue(fixture.subject, "alice", Set.of("users"));

    Subject previous = ThreadContext.unbindSubject();
    try {
      ThreadContext.bind(fixture.subject);
      container.removeTicket("ALICE");
      assertSame(entry, container.authenticate("alice", entry.getTicket()));

      container.removeTicket("alice");
      assertNull(container.authenticate("alice", entry.getTicket()));
    } finally {
      ThreadContext.unbindSubject();
      if (previous != null) {
        ThreadContext.bind(previous);
      }
    }
  }

  private static void awaitLatch(CountDownLatch started, CountDownLatch release) {
    started.countDown();
    try {
      if (!release.await(5, TimeUnit.SECONDS)) {
        throw new AssertionError("Timed out waiting to release ticket use");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError("Interrupted while using ticket", e);
    }
  }

  private static void awaitCondition(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() >= deadline) {
        throw new TimeoutException("Timed out waiting for ticket transition");
      }
      Thread.yield();
    }
  }

  private SessionFixture authenticatedSession(String id) {
    Map<String, Object> attributes = new ConcurrentHashMap<>();
    Session session = mock(Session.class);
    when(session.getId()).thenReturn(id);
    when(session.getAttribute(anyString())).thenAnswer(
        invocation -> attributes.get(invocation.getArgument(0)));
    doAnswer(invocation -> {
      attributes.put(invocation.getArgument(0), invocation.getArgument(1));
      return null;
    })
        .when(session).setAttribute(anyString(), org.mockito.ArgumentMatchers.any());
    when(session.removeAttribute(anyString())).thenAnswer(
        invocation -> attributes.remove(invocation.getArgument(0)));

    Subject subject = mock(Subject.class);
    when(subject.isAuthenticated()).thenReturn(true);
    when(subject.getSession()).thenReturn(session);
    when(subject.getSession(false)).thenReturn(session);
    sessions.put(id, session);
    return new SessionFixture(subject, session, attributes);
  }

  private static class SessionFixture {
    private final Subject subject;
    private final Session session;
    private final Map<String, Object> attributes;

    private SessionFixture(
        Subject subject, Session session, Map<String, Object> attributes) {
      this.subject = subject;
      this.session = session;
      this.attributes = attributes;
    }
  }

  private static class TestTicker extends Ticker {
    private long nanoseconds;

    @Override
    public long read() {
      return nanoseconds;
    }

    private void advance(long duration, TimeUnit unit) {
      nanoseconds += unit.toNanos(duration);
    }
  }
}

