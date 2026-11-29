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

import com.google.common.base.Ticker;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import java.io.Serializable;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.apache.shiro.SecurityUtils;
import org.apache.shiro.session.InvalidSessionException;
import org.apache.shiro.session.Session;
import org.apache.shiro.session.mgt.DefaultSessionKey;
import org.apache.shiro.subject.Subject;

/** Issues WebSocket credentials that are valid only for their issuing Shiro session. */
public class TicketContainer {
  private static final String SESSION_TICKET = TicketContainer.class.getName() + ".ticket";
  private static final long DEFAULT_TTL_MILLIS = TimeUnit.HOURS.toMillis(24);
  public static final Entry ANONYMOUS_ENTRY =
      new Entry("anonymous", "anonymous", Collections.emptySet(), null);
  public static final TicketContainer instance = new TicketContainer(
      Ticker.systemTicker(), DEFAULT_TTL_MILLIS,
      sessionId -> SecurityUtils.getSecurityManager().getSession(new DefaultSessionKey(sessionId)));

  public static class Entry {
    private final String ticket;
    private final String principal;
    private final Set<String> roles;
    private final Serializable sessionId;

    private Entry(String ticket, String principal, Set<String> roles, Serializable sessionId) {
      this.ticket = ticket;
      this.principal = principal;
      this.roles = Set.copyOf(roles);
      this.sessionId = sessionId;
    }

    public String getTicket() {
      return ticket;
    }

    public String getPrincipal() {
      return principal;
    }

    public Set<String> getRoles() {
      return roles;
    }
  }

  private final Cache<String, Entry> tickets;
  private final Function<Serializable, Session> sessionResolver;

  TicketContainer(Ticker ticker, long ttlMillis,
      Function<Serializable, Session> sessionResolver) {
    if (ttlMillis <= 0) {
      throw new IllegalArgumentException("Ticket lifetime must be positive");
    }
    tickets = CacheBuilder.newBuilder()
        .expireAfterWrite(ttlMillis, TimeUnit.MILLISECONDS)
        .ticker(ticker)
        .build();
    this.sessionResolver = sessionResolver;
  }

  public synchronized Entry issue(Subject subject, String principal, Set<String> roles) {
    if (!subject.isAuthenticated()) {
      return null;
    }
    try {
      Session session = subject.getSession();
      Set<String> currentRoles = roles == null ? Collections.emptySet() : Set.copyOf(roles);
      String previousTicket = (String) session.getAttribute(SESSION_TICKET);
      if (previousTicket != null) {
        Entry previous = tickets.getIfPresent(previousTicket);
        if (previous != null && Objects.equals(previous.sessionId, session.getId())
            && previous.principal.equals(principal) && previous.roles.equals(currentRoles)) {
          return previous;
        }
        tickets.invalidate(previousTicket);
      }

      Entry entry = new Entry(UUID.randomUUID().toString(), principal, currentRoles,
          session.getId());
      session.setAttribute(SESSION_TICKET, entry.ticket);
      tickets.put(entry.ticket, entry);
      return entry;
    } catch (InvalidSessionException e) {
      return null;
    }
  }

  public Entry authenticate(String principal, String ticket) {
    if (ANONYMOUS_ENTRY.principal.equals(principal) && ANONYMOUS_ENTRY.ticket.equals(ticket)) {
      return ANONYMOUS_ENTRY;
    }
    Entry entry = ticket == null ? null : tickets.getIfPresent(ticket);
    if (entry == null || !entry.principal.equals(principal)) {
      return null;
    }
    try {
      if (isCurrent(entry)) {
        return entry;
      }
    } catch (InvalidSessionException e) {
      // The session may have stopped between the checks.
    }
    tickets.invalidate(ticket);
    return null;
  }

  private boolean isCurrent(Entry entry) {
    Session session = sessionResolver.apply(entry.sessionId);
    return session != null && tickets.getIfPresent(entry.ticket) == entry
        && Objects.equals(entry.ticket, session.getAttribute(SESSION_TICKET));
  }

  public boolean canReplace(Entry previous, Entry replacement) {
    return previous == replacement || previous != null && replacement != null
        && previous.principal.equals(replacement.principal)
        && Objects.equals(previous.sessionId, replacement.sessionId);
  }

  public synchronized void revoke(Subject subject) {
    try {
      Session session = subject.getSession(false);
      if (session != null) {
        Object ticket = session.removeAttribute(SESSION_TICKET);
        if (ticket != null) {
          tickets.invalidate(ticket);
        }
      }
    } catch (InvalidSessionException e) {
      // An invalid Shiro session already makes its ticket unusable.
    }
  }
}
