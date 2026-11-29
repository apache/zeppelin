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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.common.base.Ticker;
import java.io.Serializable;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.apache.shiro.session.ExpiredSessionException;
import org.apache.shiro.session.Session;
import org.apache.shiro.subject.Subject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TicketContainerTest {
  private static final long TTL_MILLIS = 1_000;

  private final TestTicker ticker = new TestTicker();
  private final Map<Serializable, Session> sessions = new HashMap<>();
  private final Set<Serializable> expiredSessions = new HashSet<>();
  private TicketContainer container;

  @BeforeEach
  void setUp() {
    container = new TicketContainer(ticker, TTL_MILLIS, sessionId -> {
      if (expiredSessions.contains(sessionId)) {
        throw new ExpiredSessionException();
      }
      return sessions.get(sessionId);
    });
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

  private SessionFixture authenticatedSession(String id) {
    Map<String, Object> attributes = new HashMap<>();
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
    return new SessionFixture(subject);
  }

  private static class SessionFixture {
    private final Subject subject;

    private SessionFixture(Subject subject) {
      this.subject = subject;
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

