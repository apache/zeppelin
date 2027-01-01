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
import java.util.function.Supplier;
import org.apache.shiro.SecurityUtils;
import org.apache.shiro.mgt.SecurityManager;
import org.apache.shiro.session.InvalidSessionException;
import org.apache.shiro.session.Session;
import org.apache.shiro.session.mgt.DefaultSessionKey;
import org.apache.shiro.subject.Subject;

/** Issues WebSocket credentials that are valid only for their issuing Shiro session. */
public class TicketContainer {
  private static final String SESSION_TICKET = TicketContainer.class.getName() + ".ticket";
  private static final long DEFAULT_TTL_MILLIS = TimeUnit.HOURS.toMillis(24);
  public static final Entry ANONYMOUS_ENTRY =
      new Entry("anonymous", "anonymous", Collections.emptySet(), null, null);
  public static final TicketContainer instance = new TicketContainer(
      Ticker.systemTicker(), DEFAULT_TTL_MILLIS, SecurityUtils::getSecurityManager);

  public static class Entry {
    private final String ticket;
    private final String principal;
    private final Set<String> roles;
    private final Serializable sessionId;
    private final SecurityManager issuingSecurityManager;
    private final Object useMonitor = new Object();

    private Entry(String ticket, String principal, Set<String> roles, Serializable sessionId,
        SecurityManager issuingSecurityManager) {
      this.ticket = ticket;
      this.principal = principal;
      this.roles = Set.copyOf(roles);
      this.sessionId = sessionId;
      this.issuingSecurityManager = issuingSecurityManager;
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
  private final Supplier<SecurityManager> securityManagerSupplier;

  TicketContainer(Ticker ticker, long ttlMillis,
      Supplier<SecurityManager> securityManagerSupplier) {
    if (ttlMillis <= 0) {
      throw new IllegalArgumentException("Ticket lifetime must be positive");
    }
    tickets = CacheBuilder.newBuilder()
        .expireAfterWrite(ttlMillis, TimeUnit.MILLISECONDS)
        .ticker(ticker)
        .build();
    this.securityManagerSupplier = Objects.requireNonNull(securityManagerSupplier);
  }

  public synchronized Entry issue(Subject subject, String principal, Set<String> roles) {
    if (!subject.isAuthenticated()) {
      return null;
    }
    try {
      Session session = subject.getSession();
      SecurityManager issuingSecurityManager = securityManagerSupplier.get();
      Set<String> currentRoles = roles == null ? Collections.emptySet() : Set.copyOf(roles);
      String previousTicket = (String) session.getAttribute(SESSION_TICKET);
      if (previousTicket != null) {
        Entry previous = tickets.getIfPresent(previousTicket);
        if (previous != null && Objects.equals(previous.sessionId, session.getId())
            && previous.issuingSecurityManager == issuingSecurityManager
            && previous.principal.equals(principal) && previous.roles.equals(currentRoles)) {
          return previous;
        }
        if (previous != null) {
          synchronized (previous.useMonitor) {
            tickets.invalidate(previousTicket);
            return issueNew(
                session, principal, currentRoles, issuingSecurityManager);
          }
        }
        tickets.invalidate(previousTicket);
      }

      return issueNew(session, principal, currentRoles, issuingSecurityManager);
    } catch (InvalidSessionException e) {
      return null;
    }
  }

  private Entry issueNew(Session session, String principal, Set<String> roles,
      SecurityManager issuingSecurityManager) {
    Entry entry = new Entry(UUID.randomUUID().toString(), principal, roles,
        session.getId(), issuingSecurityManager);
    session.setAttribute(SESSION_TICKET, entry.ticket);
    tickets.put(entry.ticket, entry);
    return entry;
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
      synchronized (entry.useMonitor) {
        if (isCurrent(entry)) {
          return entry;
        }
      }
    } catch (InvalidSessionException e) {
      // The session may have stopped between the checks.
    }
    tickets.invalidate(ticket);
    return null;
  }

  public boolean runIfValid(String principal, String ticket, Runnable action) {
    Objects.requireNonNull(action);
    if (ANONYMOUS_ENTRY.principal.equals(principal) && ANONYMOUS_ENTRY.ticket.equals(ticket)) {
      action.run();
      return true;
    }
    Entry entry = ticket == null ? null : tickets.getIfPresent(ticket);
    if (entry == null || !entry.principal.equals(principal)) {
      return false;
    }
    try {
      synchronized (entry.useMonitor) {
        if (!isCurrent(entry)) {
          tickets.invalidate(ticket);
          return false;
        }
        // Keep explicit issue/revoke operations from completing between admission and the action.
        // Shiro-managed expiry is evaluated at this admission point.
        action.run();
        return true;
      }
    } catch (InvalidSessionException e) {
      tickets.invalidate(ticket);
      return false;
    }
  }

  private boolean isCurrent(Entry entry) {
    Session session = entry.issuingSecurityManager.getSession(
        new DefaultSessionKey(entry.sessionId));
    return session != null && tickets.getIfPresent(entry.ticket) == entry
        && Objects.equals(entry.ticket, session.getAttribute(SESSION_TICKET));
  }

  public boolean canReplace(Entry previous, Entry replacement) {
    return previous == replacement || previous != null && replacement != null
        && previous.principal.equals(replacement.principal)
        && Objects.equals(previous.sessionId, replacement.sessionId)
        && previous.issuingSecurityManager == replacement.issuingSecurityManager;
  }

  public synchronized void revoke(Subject subject) {
    try {
      Session session = subject.getSession(false);
      if (session != null) {
        Object ticket = session.getAttribute(SESSION_TICKET);
        Entry entry = ticket == null ? null : tickets.getIfPresent(ticket);
        if (entry != null) {
          synchronized (entry.useMonitor) {
            session.removeAttribute(SESSION_TICKET);
            tickets.invalidate(ticket);
          }
        } else if (ticket != null) {
          session.removeAttribute(SESSION_TICKET);
        }
      }
    } catch (InvalidSessionException e) {
      // An invalid Shiro session already makes its ticket unusable.
    }
  }
}
