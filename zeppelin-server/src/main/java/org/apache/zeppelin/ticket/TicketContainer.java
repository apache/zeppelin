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
import com.google.common.cache.RemovalNotification;
import java.io.Serializable;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.apache.shiro.SecurityUtils;
import org.apache.shiro.mgt.SecurityManager;
import org.apache.shiro.session.InvalidSessionException;
import org.apache.shiro.session.Session;
import org.apache.shiro.session.mgt.DefaultSessionKey;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;

/** Issues WebSocket credentials that are valid only for their issuing Shiro session. */
public class TicketContainer {
  private static final String SESSION_TICKET = TicketContainer.class.getName() + ".ticket";
  private static final String SESSION_REVOKED = TicketContainer.class.getName() + ".revoked";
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
    private final Map<Thread, Integer> usesByThread = new IdentityHashMap<>();
    private int activeUses;
    private boolean retiring;

    /**
     * Retained for binary compatibility with extensions compiled against the legacy API. Ticket
     * validity is no longer based on this timestamp.
     */
    @Deprecated
    public final long lastAccessTime;

    private Entry(String ticket, String principal, Set<String> roles, Serializable sessionId,
        SecurityManager issuingSecurityManager) {
      this.ticket = ticket;
      this.principal = principal;
      this.roles = Set.copyOf(roles);
      this.sessionId = sessionId;
      this.issuingSecurityManager = issuingSecurityManager;
      this.lastAccessTime = Calendar.getInstance().getTimeInMillis();
    }

    /** Retained for binary compatibility with the legacy package-visible constructor. */
    @Deprecated
    Entry(String ticket, String principal, Set<String> roles) {
      this(ticket, principal, roles, null, null);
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

    private boolean acquireUse() {
      synchronized (useMonitor) {
        if (retiring) {
          return false;
        }
        activeUses++;
        usesByThread.merge(Thread.currentThread(), 1, Integer::sum);
        return true;
      }
    }

    private void beginRetirement(boolean rejectReentrant) {
      synchronized (useMonitor) {
        if (rejectReentrant && usesByThread.containsKey(Thread.currentThread())) {
          throw new IllegalStateException("Cannot retire a ticket from its admitted operation");
        }
        retiring = true;
        if (activeUses == 0) {
          useMonitor.notifyAll();
        }
      }
    }

    private void releaseUse(Thread owner) {
      synchronized (useMonitor) {
        Integer depth = usesByThread.get(owner);
        if (depth == null || depth == 0 || activeUses == 0) {
          throw new IllegalStateException("Ticket operation is not active");
        }
        if (depth == 1) {
          usesByThread.remove(owner);
        } else {
          usesByThread.put(owner, depth - 1);
        }
        activeUses--;
        if (activeUses == 0) {
          useMonitor.notifyAll();
        }
      }
    }

    private void awaitDrained() {
      boolean interrupted = false;
      synchronized (useMonitor) {
        while (activeUses != 0) {
          try {
            useMonitor.wait();
          } catch (InterruptedException e) {
            interrupted = true;
          }
        }
      }
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }

    private boolean isRetiring() {
      synchronized (useMonitor) {
        return retiring;
      }
    }

    private void rejectReentrantWait() {
      synchronized (useMonitor) {
        if (usesByThread.containsKey(Thread.currentThread())) {
          throw new IllegalStateException("Cannot retire a ticket from its admitted operation");
        }
      }
    }

    private boolean isRetiredAndDrained() {
      synchronized (useMonitor) {
        return retiring && activeUses == 0;
      }
    }
  }

  private final Cache<String, Entry> tickets;
  private final Map<String, Entry> knownTickets = new ConcurrentHashMap<>();
  private final Supplier<SecurityManager> securityManagerSupplier;
  private final Object lifecycleLock = new Object();
  // Accessed only while holding lifecycleLock. Waiting always happens after releasing it.
  private final Map<SessionIdentity, Transition> sessionTransitions = new HashMap<>();

  private static final class SessionIdentity {
    private final SecurityManager securityManager;
    private final Serializable sessionId;

    private SessionIdentity(SecurityManager securityManager, Serializable sessionId) {
      this.securityManager = securityManager;
      this.sessionId = sessionId;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof SessionIdentity)) {
        return false;
      }
      SessionIdentity that = (SessionIdentity) other;
      return securityManager == that.securityManager && Objects.equals(sessionId, that.sessionId);
    }

    @Override
    public int hashCode() {
      return 31 * System.identityHashCode(securityManager) + Objects.hashCode(sessionId);
    }
  }

  private static final class Transition {
    private final Entry predecessor;
    private final CountDownLatch completed = new CountDownLatch(1);
    // Written under lifecycleLock and read by the transition owner under the same lock.
    private boolean revokeRequested;
    // Published by CountDownLatch completion.
    private boolean revoked;
    private RuntimeException failure;

    private Transition(Entry predecessor, boolean revokeRequested) {
      this.predecessor = predecessor;
      this.revokeRequested = revokeRequested;
    }

    private void await() {
      boolean interrupted = false;
      while (true) {
        try {
          completed.await();
          break;
        } catch (InterruptedException e) {
          interrupted = true;
        }
      }
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }

    private void complete(boolean revoked, RuntimeException failure) {
      this.revoked = revoked;
      this.failure = failure;
      completed.countDown();
    }
  }

  /**
   * Retained for source and binary compatibility. New instances keep the session-bound ticket
   * contract rather than minting principal-global credentials.
   */
  @Deprecated
  public TicketContainer() {
    this(Ticker.systemTicker(), DEFAULT_TTL_MILLIS, SecurityUtils::getSecurityManager);
  }

  TicketContainer(Ticker ticker, long ttlMillis,
      Supplier<SecurityManager> securityManagerSupplier) {
    if (ttlMillis <= 0) {
      throw new IllegalArgumentException("Ticket lifetime must be positive");
    }
    tickets = CacheBuilder.newBuilder()
        .expireAfterWrite(ttlMillis, TimeUnit.MILLISECONDS)
        .ticker(ticker)
        .removalListener(
            (RemovalNotification<String, Entry> notification) -> onTicketRemoval(notification))
        .build();
    this.securityManagerSupplier = Objects.requireNonNull(securityManagerSupplier);
  }

  public Entry issue(Subject subject, String principal, Set<String> roles) {
    if (!subject.isAuthenticated()) {
      return null;
    }

    Session session;
    SecurityManager issuingSecurityManager;
    Serializable sessionId;
    Set<String> currentRoles = roles == null ? Collections.emptySet() : Set.copyOf(roles);
    try {
      session = subject.getSession();
      issuingSecurityManager = securityManagerSupplier.get();
      sessionId = session.getId();
    } catch (InvalidSessionException e) {
      return null;
    }
    SessionIdentity sessionIdentity =
        new SessionIdentity(issuingSecurityManager, sessionId);

    while (true) {
      Transition joinedTransition = null;
      Transition ownedTransition = null;
      Entry replacement = null;
      try {
        synchronized (lifecycleLock) {
          String previousTicket = (String) session.getAttribute(SESSION_TICKET);
          joinedTransition = sessionTransitions.get(sessionIdentity);
          if (joinedTransition == null && previousTicket != null) {
            joinedTransition = findTransitionForTicket(previousTicket);
          }
          if (joinedTransition != null) {
            joinedTransition.predecessor.rejectReentrantWait();
          } else {
            if (Boolean.TRUE.equals(session.getAttribute(SESSION_REVOKED))) {
              return null;
            }
            Entry previous = previousTicket == null ? null : knownTickets.get(previousTicket);
            if (previous != null && !previous.isRetiring()
                && tickets.getIfPresent(previousTicket) == previous
                && Objects.equals(previous.sessionId, session.getId())
                && previous.issuingSecurityManager == issuingSecurityManager
                && previous.principal.equals(principal) && previous.roles.equals(currentRoles)
                && !previous.isRetiring()) {
              return previous;
            }

            if (previous == null) {
              if (previousTicket != null) {
                tickets.invalidate(previousTicket);
              }
              return publishReplacement(
                  session, principal, currentRoles, issuingSecurityManager);
            }

            // Reject a same-thread retirement before changing cache or session state.
            previous.beginRetirement(true);
            tickets.invalidate(previousTicket);
            ownedTransition = new Transition(previous, false);
            sessionTransitions.put(sessionIdentity, ownedTransition);
            replacement = new Entry(UUID.randomUUID().toString(), principal, currentRoles,
                session.getId(), issuingSecurityManager);
          }
        }
      } catch (InvalidSessionException e) {
        return null;
      }

      if (joinedTransition != null) {
        joinedTransition.await();
        if (joinedTransition.failure != null) {
          throw joinedTransition.failure;
        }
        if (joinedTransition.revoked) {
          return null;
        }
        // The predecessor is drained. Re-check the now-current entry and requested roles.
        continue;
      }

      return finishIssueTransition(
          sessionIdentity, ownedTransition, session, replacement);
    }
  }

  private Entry finishIssueTransition(SessionIdentity sessionIdentity, Transition transition,
      Session session, Entry replacement) {
    awaitRetirement(transition.predecessor);

    Entry result = null;
    RuntimeException failure = null;
    boolean revoked = false;
    synchronized (lifecycleLock) {
      try {
        if (transition.revokeRequested) {
          removeSessionTicketIfEqualUnderLifecycle(session, transition.predecessor.ticket);
          revoked = true;
        } else {
          result = publishReplacement(session, replacement);
        }
      } catch (InvalidSessionException e) {
        revoked = true;
      } catch (RuntimeException e) {
        failure = e;
      } finally {
        sessionTransitions.remove(sessionIdentity, transition);
      }
    }
    transition.complete(revoked || result == null, failure);
    if (failure != null) {
      throw failure;
    }
    return result;
  }

  private Entry publishReplacement(Session session, String principal, Set<String> roles,
      SecurityManager issuingSecurityManager) {
    return publishReplacement(session, new Entry(UUID.randomUUID().toString(), principal, roles,
        session.getId(), issuingSecurityManager));
  }

  private Entry publishReplacement(Session session, Entry replacement) {
    try {
      session.setAttribute(SESSION_TICKET, replacement.ticket);
      knownTickets.put(replacement.ticket, replacement);
      tickets.put(replacement.ticket, replacement);
      return replacement;
    } catch (RuntimeException e) {
      removeSessionTicketIfEqualUnderLifecycle(session, replacement.ticket);
      retireWithoutWaiting(replacement);
      throw e;
    }
  }

  public Entry authenticate(String principal, String ticket) {
    if (ANONYMOUS_ENTRY.principal.equals(principal) && ANONYMOUS_ENTRY.ticket.equals(ticket)) {
      return ANONYMOUS_ENTRY;
    }
    Entry entry = lookup(principal, ticket);
    return entry != null && runIfValid(principal, ticket, () -> { }) ? entry : null;
  }

  public boolean runIfValid(String principal, String ticket, Runnable action) {
    Objects.requireNonNull(action);
    if (ANONYMOUS_ENTRY.principal.equals(principal) && ANONYMOUS_ENTRY.ticket.equals(ticket)) {
      action.run();
      return true;
    }
    Entry entry = lookup(principal, ticket);
    if (entry == null || !entry.acquireUse()) {
      return false;
    }
    Thread admissionOwner = Thread.currentThread();
    try {
      if (!isCurrent(entry)) {
        retireWithoutWaiting(entry);
        return false;
      }
      // No container or entry monitor is held while the admitted effect executes. Rotation and
      // revoke mark the entry retiring, block new admissions, and wait for this use to close.
      action.run();
      return true;
    } catch (InvalidSessionException e) {
      retireWithoutWaiting(entry);
      return false;
    } finally {
      entry.releaseUse(admissionOwner);
      removeRetiredIfDrained(entry);
    }
  }

  private Entry lookup(String principal, String ticket) {
    Entry entry = ticket == null ? null : knownTickets.get(ticket);
    return entry == null || !entry.principal.equals(principal) ? null : entry;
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

  public void revoke(Subject subject) {
    Session session;
    try {
      session = subject.getSession(false);
      if (session == null) {
        return;
      }
    } catch (InvalidSessionException e) {
      // An invalid Shiro session already makes its ticket unusable.
      return;
    }

    SessionIdentity sessionIdentity = null;
    Transition transition;
    boolean ownsTransition = false;
    try {
      synchronized (lifecycleLock) {
        Object ticket = session.getAttribute(SESSION_TICKET);
        Map.Entry<SessionIdentity, Transition> existingTransition =
            findTransitionRegistrationForTicket(ticket);
        transition = existingTransition == null ? null : existingTransition.getValue();
        if (transition != null) {
          sessionIdentity = existingTransition.getKey();
          transition.predecessor.rejectReentrantWait();
          session.setAttribute(SESSION_REVOKED, Boolean.TRUE);
          transition.revokeRequested = true;
        } else {
          Entry entry = ticket == null ? null : knownTickets.get(ticket);
          if (entry == null) {
            session.setAttribute(SESSION_REVOKED, Boolean.TRUE);
            if (ticket != null) {
              session.removeAttribute(SESSION_TICKET);
            }
            return;
          }
          sessionIdentity = new SessionIdentity(entry.issuingSecurityManager, entry.sessionId);
          // Reject a same-thread retirement before changing cache or session state.
          entry.beginRetirement(true);
          session.setAttribute(SESSION_REVOKED, Boolean.TRUE);
          tickets.invalidate(ticket);
          transition = new Transition(entry, true);
          sessionTransitions.put(sessionIdentity, transition);
          ownsTransition = true;
        }
      }
    } catch (InvalidSessionException e) {
      return;
    }

    if (!ownsTransition) {
      transition.await();
      if (transition.failure != null) {
        throw transition.failure;
      }
      return;
    }

    awaitRetirement(transition.predecessor);
    synchronized (lifecycleLock) {
      removeSessionTicketIfEqualUnderLifecycle(session, transition.predecessor.ticket);
      sessionTransitions.remove(sessionIdentity, transition);
    }
    transition.complete(true, null);
  }

  private Transition findTransitionForTicket(String ticket) {
    Map.Entry<SessionIdentity, Transition> registration =
        findTransitionRegistrationForTicket(ticket);
    return registration == null ? null : registration.getValue();
  }

  private Map.Entry<SessionIdentity, Transition> findTransitionRegistrationForTicket(
      Object ticket) {
    if (ticket == null) {
      return null;
    }
    for (Map.Entry<SessionIdentity, Transition> registration : sessionTransitions.entrySet()) {
      if (Objects.equals(ticket, registration.getValue().predecessor.ticket)) {
        return registration;
      }
    }
    return null;
  }

  /** Legacy validity bridge. */
  @Deprecated
  public boolean isValid(String principal, String ticket) {
    return authenticate(principal, ticket) != null;
  }

  /**
   * Legacy lookup bridge. Caller-supplied identities and roles are not authoritative, so this
   * method can only return the already-issued entry for the current exact Shiro session. It never
   * mints or rotates a ticket.
   */
  @Deprecated
  public Entry getTicketEntry(String principal, Set<String> roles) {
    if (ANONYMOUS_ENTRY.principal.equals(principal)) {
      return ANONYMOUS_ENTRY;
    }
    Subject subject = currentSubject();
    Entry entry = currentSessionEntryReference(subject);
    Set<String> expectedRoles = roles == null ? Collections.emptySet() : Set.copyOf(roles);
    return entry != null && Objects.equals(principal, entry.principal)
        && expectedRoles.equals(entry.roles)
        && authenticate(entry.principal, entry.ticket) == entry ? entry : null;
  }

  /** Legacy lookup bridge; returns {@code null} without a matching current session entry. */
  @Deprecated
  public String getTicket(String principal, Set<String> roles) {
    Entry entry = getTicketEntry(principal, roles);
    return entry == null ? null : entry.ticket;
  }

  /**
   * Legacy principal lookup bridge. It can expose only the exact ticket owned by the current
   * thread-bound subject's session; principal-global lookup is intentionally not restored.
   */
  @Deprecated
  public Entry getTicketEntry(String principal) {
    if (ANONYMOUS_ENTRY.principal.equals(principal)) {
      return ANONYMOUS_ENTRY;
    }
    Subject subject = currentSubject();
    Entry entry = currentSessionEntryReference(subject);
    return entry != null && Objects.equals(principal, entry.principal)
        && authenticate(entry.principal, entry.ticket) == entry ? entry : null;
  }

  /**
   * Legacy revocation bridge. It revokes only the current subject's matching session and never
   * removes another session merely because it has the same principal.
   */
  @Deprecated
  public void removeTicket(String principal) {
    Subject subject = currentSubject();
    Entry entry = currentSessionEntryReference(subject);
    if (entry != null && Objects.equals(principal, entry.principal)) {
      revoke(subject);
    }
  }

  private Entry currentSessionEntryReference(Subject subject) {
    if (subject == null) {
      return null;
    }
    try {
      Session session = subject.getSession(false);
      if (session == null) {
        return null;
      }
      Object ticket = session.getAttribute(SESSION_TICKET);
      Entry entry = ticket == null ? null : knownTickets.get(ticket);
      if (entry == null
          || !Objects.equals(entry.sessionId, session.getId())
          || entry.issuingSecurityManager != securityManagerSupplier.get()) {
        return null;
      }
      return entry;
    } catch (RuntimeException e) {
      return null;
    }
  }

  private Subject currentSubject() {
    try {
      Subject subject = ThreadContext.getSubject();
      return subject != null && subject.isAuthenticated() ? subject : null;
    } catch (RuntimeException e) {
      return null;
    }
  }

  private void onTicketRemoval(RemovalNotification<String, Entry> notification) {
    Entry entry = notification.getValue();
    if (entry != null) {
      entry.beginRetirement(false);
      removeRetiredIfDrained(entry);
    }
  }

  private void removeSessionTicketIfEqualUnderLifecycle(Session session, String ticket) {
    if (session == null) {
      return;
    }
    try {
      if (Objects.equals(ticket, session.getAttribute(SESSION_TICKET))) {
        session.removeAttribute(SESSION_TICKET);
      }
    } catch (RuntimeException ignored) {
      // A failed or invalid session cannot authenticate the retired ticket.
    }
  }

  private void retireWithoutWaiting(Entry entry) {
    entry.beginRetirement(false);
    tickets.invalidate(entry.ticket);
    removeRetiredIfDrained(entry);
  }

  private void awaitRetirement(Entry entry) {
    entry.awaitDrained();
    knownTickets.remove(entry.ticket, entry);
  }

  private void removeRetiredIfDrained(Entry entry) {
    if (entry != ANONYMOUS_ENTRY && entry.isRetiredAndDrained()) {
      knownTickets.remove(entry.ticket, entry);
    }
  }
}
