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

package org.apache.zeppelin.notebook;

import org.apache.commons.lang3.StringUtils;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.storage.ConfigStorage;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.inject.Inject;
import java.io.IOException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;

/**
 * This class is responsible for maintain notes authorization info. And provide api for
 * setting and querying note authorization info.
 */
public class AuthorizationService {

  private static final Logger LOGGER = LoggerFactory.getLogger(AuthorizationService.class);
  private final ZeppelinConfiguration zConf;
  private final ConfigStorage configStorage;

  // contains roles for each user (username --> roles)
  private Map<String, Set<String>> userRoles = new ConcurrentHashMap<>();

  // cached note permission info. (noteId --> NoteAuth)
  private Map<String, NoteAuth> notesAuth = new ConcurrentHashMap<>();

  private final ReentrantReadWriteLock permissionPublicationLock =
      new ReentrantReadWriteLock();
  private final Map<String, Object> notePermissionLocks = new ConcurrentHashMap<>();
  private final AtomicLong permissionGeneration = new AtomicLong();

  @FunctionalInterface
  public interface PermissionAction<E extends Exception> {
    boolean run() throws E;
  }

  @Inject
  public AuthorizationService(NoteManager noteManager, ZeppelinConfiguration zConf,
      ConfigStorage storage) {
    LOGGER.info("Injected AuthorizationService: {}", this);
    this.zConf = zConf;
    this.configStorage = storage;
    try {
      // init notesAuth by reading notebook-authorization.json
      NotebookAuthorizationInfoSaving authorizationInfoSaving = configStorage.loadNotebookAuthorization();
      if (authorizationInfoSaving != null) {
        for (Map.Entry<String, Map<String, Set<String>>> entry : authorizationInfoSaving.getAuthInfo().entrySet()) {
          String noteId = entry.getKey();
          Map<String, Set<String>> permissions = entry.getValue();
          notesAuth.put(noteId, new NoteAuth(noteId, permissions, zConf));
        }
      }

      // initialize NoteAuth for the notes without permission set explicitly.
      for (String noteId : noteManager.getNotesInfo().keySet()) {
        if (!notesAuth.containsKey(noteId)) {
          notesAuth.put(noteId, new NoteAuth(noteId, zConf));
        }
      }
    } catch (IOException e) {
      throw new RuntimeException("Fail to create ConfigStorage", e);
    }
  }

  /**
   * Create NoteAuth, this method only create NoteAuth in memory, you need to call method
   * saveNoteAuth to persistent it to storage.
   * @param noteId
   * @param subject
   * @throws IOException
   */
  public void createNoteAuth(String noteId, AuthenticationInfo subject) {
    NoteAuth noteAuth = new NoteAuth(noteId, subject, zConf);
    permissionPublicationLock.writeLock().lock();
    try {
      synchronized (permissionLock(noteId)) {
        this.notesAuth.put(noteId, noteAuth);
        permissionGeneration.incrementAndGet();
      }
    } finally {
      permissionPublicationLock.writeLock().unlock();
    }
  }

  /**
   * Persistent NoteAuth
   *
   * @throws IOException
   */
  public synchronized void saveNoteAuth() throws IOException {
    NotebookAuthorizationInfoSaving snapshot;
    permissionPublicationLock.readLock().lock();
    try {
      snapshot = new NotebookAuthorizationInfoSaving(this.notesAuth);
    } finally {
      permissionPublicationLock.readLock().unlock();
    }
    // ConfigStorage may block. Keep persistence outside the ACL publication barrier.
    configStorage.save(snapshot);
  }

  public void removeNoteAuth(String noteId) {
    permissionPublicationLock.writeLock().lock();
    try {
      synchronized (permissionLock(noteId)) {
        if (this.notesAuth.remove(noteId) != null) {
          permissionGeneration.incrementAndGet();
        }
      }
    } finally {
      permissionPublicationLock.writeLock().unlock();
    }
  }

  // skip empty user and remove the white space around user name.
  private Set<String> normalizeUsers(Set<String> users) {
    Set<String> returnUser = new HashSet<>();
    for (String user : users) {
      if (!user.trim().isEmpty()) {
        returnUser.add(user.trim());
      }
    }
    return returnUser;
  }

  public void setOwners(String noteId, Set<String> entities) throws IOException {
    setOwners(noteId, entities, true);
  }

  public void setReaders(String noteId, Set<String> entities) throws IOException {
    setReaders(noteId, entities, true);
  }

  public void setWriters(String noteId, Set<String> entities) throws IOException {
    setWriters(noteId, entities, true);
  }

  public void setRunners(String noteId, Set<String> entities) throws IOException {
    setRunners(noteId, entities, true);
  }

  public void setRoles(String user, Set<String> roles) {
    setRoles(user, roles, true);
  }

  public void clearPermission(String noteId) throws IOException {
    clearPermission(noteId, true);
  }

  public void setOwners(String noteId, Set<String> entities, boolean broadcast) throws IOException {
    Set<String> normalized = normalizeUsers(entities);
    mutatePermission(noteId, noteAuth -> noteAuth.setOwners(normalized));
  }

  public void setReaders(String noteId, Set<String> entities, boolean broadcast) throws IOException {
    Set<String> normalized = normalizeUsers(entities);
    mutatePermission(noteId, noteAuth -> noteAuth.setReaders(normalized));
  }

  public void setRunners(String noteId, Set<String> entities, boolean broadcast) throws IOException {
    Set<String> normalized = normalizeUsers(entities);
    mutatePermission(noteId, noteAuth -> noteAuth.setRunners(normalized));
  }

  public void setWriters(String noteId, Set<String> entities, boolean broadcast) throws IOException {
    Set<String> normalized = normalizeUsers(entities);
    mutatePermission(noteId, noteAuth -> noteAuth.setWriters(normalized));
  }

  public void updatePermissions(String noteId, Set<String> readers, Set<String> runners,
      Set<String> writers, Set<String> owners) throws IOException {
    Set<String> normalizedReaders = normalizeUsers(readers);
    Set<String> normalizedRunners = normalizeUsers(runners);
    Set<String> normalizedWriters = normalizeUsers(writers);
    Set<String> normalizedOwners = normalizeUsers(owners);
    mutatePermission(noteId, noteAuth -> {
      noteAuth.setReaders(normalizedReaders);
      noteAuth.setRunners(normalizedRunners);
      noteAuth.setWriters(normalizedWriters);
      noteAuth.setOwners(normalizedOwners);
    });
  }

  public void setRoles(String user, Set<String> roles, boolean broadcast) {
    if (StringUtils.isBlank(user)) {
      LOGGER.warn("Setting roles for empty user");
      return;
    }
    roles = normalizeUsers(roles);
    userRoles.put(user, roles);
  }

  public void clearPermission(String noteId, boolean broadcast) throws IOException {
    updatePermissions(noteId, new HashSet<>(), new HashSet<>(), new HashSet<>(),
        new HashSet<>());
  }

  public <E extends Exception> boolean runIfReader(Set<String> userAndRoles, String noteId,
      PermissionAction<E> action) throws E {
    permissionPublicationLock.readLock().lock();
    try {
      synchronized (permissionLock(noteId)) {
        // A deleted note has no authorization record. Empty permissions normally mean public,
        // so check existence explicitly to keep a pre-delete delivery snapshot fail closed.
        return notesAuth.containsKey(noteId)
            && hasReadPermission(userAndRoles, noteId) && action.run();
      }
    } finally {
      permissionPublicationLock.readLock().unlock();
    }
  }

  public long getPermissionGeneration() {
    return permissionGeneration.get();
  }

  public <E extends Exception> boolean runIfPermissionGeneration(long expectedGeneration,
      PermissionAction<E> action) throws E {
    permissionPublicationLock.readLock().lock();
    try {
      return permissionGeneration.get() == expectedGeneration && action.run();
    } finally {
      permissionPublicationLock.readLock().unlock();
    }
  }

  private void mutatePermission(String noteId, NoteAuthMutation mutation) throws IOException {
    permissionPublicationLock.writeLock().lock();
    try {
      synchronized (permissionLock(noteId)) {
        NoteAuth noteAuth = notesAuth.get(noteId);
        if (noteAuth == null) {
          throw new IOException("No noteAuth found for noteId: " + noteId);
        }
        mutation.apply(noteAuth);
        permissionGeneration.incrementAndGet();
      }
    } finally {
      permissionPublicationLock.writeLock().unlock();
    }
  }

  private Object permissionLock(String noteId) {
    return notePermissionLocks.computeIfAbsent(noteId, ignored -> new Object());
  }

  @FunctionalInterface
  private interface NoteAuthMutation {
    void apply(NoteAuth noteAuth);
  }

  public Set<String> getOwners(String noteId) {
    return readPermission(noteId, NoteAuth::getOwners);
  }

  public Set<String> getReaders(String noteId) {
    return readPermission(noteId, NoteAuth::getReaders);
  }

  public Set<String> getRunners(String noteId) {
    return readPermission(noteId, NoteAuth::getRunners);
  }

  public Set<String> getWriters(String noteId) {
    return readPermission(noteId, NoteAuth::getWriters);
  }

  private Set<String> readPermission(String noteId,
      Function<NoteAuth, Set<String>> permission) {
    permissionPublicationLock.readLock().lock();
    try {
      synchronized (permissionLock(noteId)) {
        NoteAuth noteAuth = notesAuth.get(noteId);
        if (noteAuth == null) {
          LOGGER.warn("No noteAuth found for noteId: {}", noteId);
          return new HashSet<>();
        }
        return new HashSet<>(permission.apply(noteAuth));
      }
    } finally {
      permissionPublicationLock.readLock().unlock();
    }
  }

  public Set<String> getRoles(String user) {
    return userRoles.getOrDefault(user, new HashSet<>());
  }

  public boolean isOwner(String noteId, Set<String> entities) {
    permissionPublicationLock.readLock().lock();
    try {
      synchronized (permissionLock(noteId)) {
        return isMember(entities, getOwners(noteId)) || isAdmin(entities);
      }
    } finally {
      permissionPublicationLock.readLock().unlock();
    }
  }

  public boolean isWriter(String noteId, Set<String> entities) {
    permissionPublicationLock.readLock().lock();
    try {
      synchronized (permissionLock(noteId)) {
        return isMember(entities, getWriters(noteId)) ||
                isMember(entities, getOwners(noteId)) ||
                isAdmin(entities);
      }
    } finally {
      permissionPublicationLock.readLock().unlock();
    }
  }

  public boolean isReader(String noteId, Set<String> entities) {
    permissionPublicationLock.readLock().lock();
    try {
      synchronized (permissionLock(noteId)) {
        return isMember(entities, getReaders(noteId)) ||
                isMember(entities, getOwners(noteId)) ||
                isMember(entities, getWriters(noteId)) ||
                isMember(entities, getRunners(noteId)) ||
                isAdmin(entities);
      }
    } finally {
      permissionPublicationLock.readLock().unlock();
    }
  }

  /**
   * Delivery/list predicate that differs from the legacy empty-ACL semantics by requiring the
   * authorization record to be published first. This prevents a newly visible note id/path from
   * being treated as public in the interval before createNoteAuth completes.
   */
  public boolean isReaderForDelivery(String noteId, Set<String> entities) {
    permissionPublicationLock.readLock().lock();
    try {
      synchronized (permissionLock(noteId)) {
        return notesAuth.containsKey(noteId) && isReader(noteId, entities);
      }
    } finally {
      permissionPublicationLock.readLock().unlock();
    }
  }

  public boolean isRunner(String noteId, Set<String> entities) {
    permissionPublicationLock.readLock().lock();
    try {
      synchronized (permissionLock(noteId)) {
        return isMember(entities, getRunners(noteId)) ||
                isMember(entities, getWriters(noteId)) ||
                isMember(entities, getOwners(noteId)) ||
                isAdmin(entities);
      }
    } finally {
      permissionPublicationLock.readLock().unlock();
    }
  }

  private boolean isAdmin(Set<String> entities) {
    String adminRole = zConf.getString(ZeppelinConfiguration.ConfVars.ZEPPELIN_OWNER_ROLE);
    if (StringUtils.isBlank(adminRole)) {
      return false;
    }
    return entities.contains(adminRole);
  }

  // return true if b is empty or if (a intersection b) is non-empty
  private boolean isMember(Set<String> a, Set<String> b) {
    Set<String> intersection = new HashSet<>(b);
    intersection.retainAll(a);
    return (b.isEmpty() || (intersection.size() > 0));
  }

  public boolean isOwner(Set<String> userAndRoles, String noteId) {
    if (zConf.isAnonymousAllowed()) {
      LOGGER.debug("Zeppelin runs in anonymous mode, everybody is owner");
      return true;
    }
    if (userAndRoles == null) {
      return false;
    }
    return isOwner(noteId, userAndRoles);
  }

  //TODO(zjffdu) merge this hasWritePermission with isWriter ?
  public boolean hasWritePermission(Set<String> userAndRoles, String noteId) {
    if (zConf.isAnonymousAllowed()) {
      LOGGER.debug("Zeppelin runs in anonymous mode, everybody is writer");
      return true;
    }
    if (userAndRoles == null) {
      return false;
    }
    return isWriter(noteId, userAndRoles);
  }

  public boolean hasReadPermission(Set<String> userAndRoles, String noteId) {
    if (zConf.isAnonymousAllowed()) {
      LOGGER.debug("Zeppelin runs in anonymous mode, everybody is reader");
      return true;
    }
    if (userAndRoles == null) {
      return false;
    }
    return isReader(noteId, userAndRoles);
  }

  public boolean hasRunPermission(Set<String> userAndRoles, String noteId) {
    if (zConf.isAnonymousAllowed()) {
      LOGGER.debug("Zeppelin runs in anonymous mode, everybody is reader");
      return true;
    }
    if (userAndRoles == null) {
      return false;
    }
    return isRunner(noteId, userAndRoles);
  }

  public boolean isPublic() {
    return zConf.isNotebookPublic();
  }

}
