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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * This class is responsible for maintain notes authorization info. And provide api for
 * setting and querying note authorization info.
 */
public class AuthorizationService {

  private static final Logger LOGGER = LoggerFactory.getLogger(AuthorizationService.class);
  private static final Set<String> EMPTY_SET = new HashSet<>();
  private static final int NOTE_AUTH_LOCK_STRIPES = 64;

  private final ZeppelinConfiguration zConf;
  private final ConfigStorage configStorage;

  // contains roles for each user (username --> roles)
  private Map<String, Set<String>> userRoles = new ConcurrentHashMap<>();

  // cached note permission info. (noteId --> NoteAuth)
  private Map<String, NoteAuth> notesAuth = new ConcurrentHashMap<>();
  private final ReentrantReadWriteLock[] noteAuthLocks = createNoteAuthLocks();

  @FunctionalInterface
  public interface AuthorizedOperation {
    void run() throws IOException;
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
    ReentrantReadWriteLock.WriteLock lock = getNoteAuthLock(noteId).writeLock();
    lock.lock();
    try {
      NoteAuth noteAuth = new NoteAuth(noteId, subject, zConf);
      this.notesAuth.put(noteId, noteAuth);
    } finally {
      lock.unlock();
    }
  }

  /**
   * Persistent NoteAuth
   *
   * @throws IOException
   */
  public synchronized void saveNoteAuth() throws IOException {
    lockAllNoteAuthReads();
    NotebookAuthorizationInfoSaving snapshot;
    try {
      snapshot = new NotebookAuthorizationInfoSaving(this.notesAuth);
    } finally {
      unlockAllNoteAuthReads();
    }
    configStorage.save(snapshot);
  }

  public void removeNoteAuth(String noteId) {
    ReentrantReadWriteLock.WriteLock lock = getNoteAuthLock(noteId).writeLock();
    lock.lock();
    try {
      this.notesAuth.remove(noteId);
    } finally {
      lock.unlock();
    }
  }

  private static ReentrantReadWriteLock[] createNoteAuthLocks() {
    ReentrantReadWriteLock[] locks = new ReentrantReadWriteLock[NOTE_AUTH_LOCK_STRIPES];
    for (int i = 0; i < locks.length; i++) {
      locks[i] = new ReentrantReadWriteLock(true);
    }
    return locks;
  }

  private ReentrantReadWriteLock getNoteAuthLock(String noteId) {
    int hash = noteId == null ? 0 : noteId.hashCode();
    return noteAuthLocks[Math.floorMod(hash, noteAuthLocks.length)];
  }

  private void lockAllNoteAuthReads() {
    for (ReentrantReadWriteLock lock : noteAuthLocks) {
      lock.readLock().lock();
    }
  }

  private void unlockAllNoteAuthReads() {
    for (int i = noteAuthLocks.length - 1; i >= 0; i--) {
      noteAuthLocks[i].readLock().unlock();
    }
  }

  /**
   * Run one note mutation against a coherent permission tuple. Permission changes for the same
   * note wait until the operation has completed.
   */
  public boolean runIfWriter(String noteId, Set<String> userAndRoles,
                             AuthorizedOperation operation) throws IOException {
    ReentrantReadWriteLock.ReadLock lock = getNoteAuthLock(noteId).readLock();
    lock.lock();
    try {
      if (!notesAuth.containsKey(noteId) || !hasWritePermission(userAndRoles, noteId)) {
        return false;
      }
      operation.run();
      return true;
    } finally {
      lock.unlock();
    }
  }

  public boolean runIfReader(String noteId, Set<String> userAndRoles,
                             AuthorizedOperation operation) throws IOException {
    ReentrantReadWriteLock.ReadLock lock = getNoteAuthLock(noteId).readLock();
    lock.lock();
    try {
      if (!notesAuth.containsKey(noteId) || !hasReadPermission(userAndRoles, noteId)) {
        return false;
      }
      operation.run();
      return true;
    } finally {
      lock.unlock();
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

  public void setPermissions(String noteId, Set<String> owners, Set<String> readers,
                             Set<String> runners, Set<String> writers) throws IOException {
    ReentrantReadWriteLock.WriteLock lock = getNoteAuthLock(noteId).writeLock();
    lock.lock();
    try {
      NoteAuth noteAuth = notesAuth.get(noteId);
      if (noteAuth == null) {
        throw new IOException("No noteAuth found for noteId: " + noteId);
      }
      noteAuth.setOwners(normalizeUsers(owners));
      noteAuth.setReaders(normalizeUsers(readers));
      noteAuth.setRunners(normalizeUsers(runners));
      noteAuth.setWriters(normalizeUsers(writers));
    } finally {
      lock.unlock();
    }
  }

  public void setOwners(String noteId, Set<String> entities, boolean broadcast) throws IOException {
    ReentrantReadWriteLock.WriteLock lock = getNoteAuthLock(noteId).writeLock();
    lock.lock();
    try {
      entities = normalizeUsers(entities);
      NoteAuth noteAuth = notesAuth.get(noteId);
      if (noteAuth == null) {
        throw new IOException("No noteAuth found for noteId: " + noteId);
      }
      noteAuth.setOwners(entities);
    } finally {
      lock.unlock();
    }
  }

  public void setReaders(String noteId, Set<String> entities, boolean broadcast) throws IOException {
    ReentrantReadWriteLock.WriteLock lock = getNoteAuthLock(noteId).writeLock();
    lock.lock();
    try {
      entities = normalizeUsers(entities);
      NoteAuth noteAuth = notesAuth.get(noteId);
      if (noteAuth == null) {
        throw new IOException("No noteAuth found for noteId: " + noteId);
      }
      noteAuth.setReaders(entities);
    } finally {
      lock.unlock();
    }
  }

  public void setRunners(String noteId, Set<String> entities, boolean broadcast) throws IOException {
    ReentrantReadWriteLock.WriteLock lock = getNoteAuthLock(noteId).writeLock();
    lock.lock();
    try {
      entities = normalizeUsers(entities);
      NoteAuth noteAuth = notesAuth.get(noteId);
      if (noteAuth == null) {
        throw new IOException("No noteAuth found for noteId: " + noteId);
      }
      noteAuth.setRunners(entities);
    } finally {
      lock.unlock();
    }
  }

  public void setWriters(String noteId, Set<String> entities, boolean broadcast) throws IOException {
    ReentrantReadWriteLock.WriteLock lock = getNoteAuthLock(noteId).writeLock();
    lock.lock();
    try {
      entities = normalizeUsers(entities);
      NoteAuth noteAuth = notesAuth.get(noteId);
      if (noteAuth == null) {
        throw new IOException("No noteAuth found for noteId: " + noteId);
      }
      noteAuth.setWriters(entities);
    } finally {
      lock.unlock();
    }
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
    ReentrantReadWriteLock.WriteLock lock = getNoteAuthLock(noteId).writeLock();
    lock.lock();
    try {
      NoteAuth noteAuth = notesAuth.get(noteId);
      if (noteAuth == null) {
        throw new IOException("No noteAuth found for noteId: " + noteId);
      }
      noteAuth.setReaders(new HashSet<>());
      noteAuth.setRunners(new HashSet<>());
      noteAuth.setWriters(new HashSet<>());
      noteAuth.setOwners(new HashSet<>());
    } finally {
      lock.unlock();
    }
  }

  public Set<String> getOwners(String noteId) {
    ReentrantReadWriteLock.ReadLock lock = getNoteAuthLock(noteId).readLock();
    lock.lock();
    try {
      NoteAuth noteAuth = notesAuth.get(noteId);
      if (noteAuth == null) {
        LOGGER.warn("No noteAuth found for noteId: {}", noteId);
        return EMPTY_SET;
      }
      return new HashSet<>(noteAuth.getOwners());
    } finally {
      lock.unlock();
    }
  }

  public Set<String> getReaders(String noteId) {
    ReentrantReadWriteLock.ReadLock lock = getNoteAuthLock(noteId).readLock();
    lock.lock();
    try {
      NoteAuth noteAuth = notesAuth.get(noteId);
      if (noteAuth == null) {
        LOGGER.warn("No noteAuth found for noteId: {}", noteId);
        return EMPTY_SET;
      }
      return new HashSet<>(noteAuth.getReaders());
    } finally {
      lock.unlock();
    }
  }

  public Set<String> getRunners(String noteId) {
    ReentrantReadWriteLock.ReadLock lock = getNoteAuthLock(noteId).readLock();
    lock.lock();
    try {
      NoteAuth noteAuth = notesAuth.get(noteId);
      if (noteAuth == null) {
        LOGGER.warn("No noteAuth found for noteId: {}", noteId);
        return EMPTY_SET;
      }
      return new HashSet<>(noteAuth.getRunners());
    } finally {
      lock.unlock();
    }
  }

  public Set<String> getWriters(String noteId) {
    ReentrantReadWriteLock.ReadLock lock = getNoteAuthLock(noteId).readLock();
    lock.lock();
    try {
      NoteAuth noteAuth = notesAuth.get(noteId);
      if (noteAuth == null) {
        LOGGER.warn("No noteAuth found for noteId: {}", noteId);
        return EMPTY_SET;
      }
      return new HashSet<>(noteAuth.getWriters());
    } finally {
      lock.unlock();
    }
  }

  /** Return one coherent permission snapshot only while the caller remains a current reader. */
  public Map<String, Set<String>> getPermissionsIfReader(
      String noteId, Set<String> userAndRoles) {
    ReentrantReadWriteLock.ReadLock lock = getNoteAuthLock(noteId).readLock();
    lock.lock();
    try {
      NoteAuth noteAuth = notesAuth.get(noteId);
      if (noteAuth == null || !hasReadPermission(userAndRoles, noteId)) {
        return null;
      }
      Map<String, Set<String>> permissions = new HashMap<>();
      permissions.put("owners", new HashSet<>(noteAuth.getOwners()));
      permissions.put("readers", new HashSet<>(noteAuth.getReaders()));
      permissions.put("writers", new HashSet<>(noteAuth.getWriters()));
      permissions.put("runners", new HashSet<>(noteAuth.getRunners()));
      return permissions;
    } finally {
      lock.unlock();
    }
  }

  public Set<String> getRoles(String user) {
    return new HashSet<>(userRoles.getOrDefault(user, EMPTY_SET));
  }

  public boolean isOwner(String noteId, Set<String> entities) {
    ReentrantReadWriteLock.ReadLock lock = getNoteAuthLock(noteId).readLock();
    lock.lock();
    try {
      NoteAuth noteAuth = notesAuth.get(noteId);
      Set<String> owners = noteAuth == null ? EMPTY_SET : noteAuth.getOwners();
      return isMember(entities, owners) || isAdmin(entities);
    } finally {
      lock.unlock();
    }
  }

  public boolean isWriter(String noteId, Set<String> entities) {
    ReentrantReadWriteLock.ReadLock lock = getNoteAuthLock(noteId).readLock();
    lock.lock();
    try {
      NoteAuth noteAuth = notesAuth.get(noteId);
      Set<String> writers = noteAuth == null ? EMPTY_SET : noteAuth.getWriters();
      Set<String> owners = noteAuth == null ? EMPTY_SET : noteAuth.getOwners();
      return isMember(entities, writers) || isMember(entities, owners) || isAdmin(entities);
    } finally {
      lock.unlock();
    }
  }

  public boolean isReader(String noteId, Set<String> entities) {
    ReentrantReadWriteLock.ReadLock lock = getNoteAuthLock(noteId).readLock();
    lock.lock();
    try {
      NoteAuth noteAuth = notesAuth.get(noteId);
      Set<String> readers = noteAuth == null ? EMPTY_SET : noteAuth.getReaders();
      Set<String> owners = noteAuth == null ? EMPTY_SET : noteAuth.getOwners();
      Set<String> writers = noteAuth == null ? EMPTY_SET : noteAuth.getWriters();
      Set<String> runners = noteAuth == null ? EMPTY_SET : noteAuth.getRunners();
      return isMember(entities, readers) || isMember(entities, owners) ||
          isMember(entities, writers) || isMember(entities, runners) || isAdmin(entities);
    } finally {
      lock.unlock();
    }
  }

  public boolean isRunner(String noteId, Set<String> entities) {
    ReentrantReadWriteLock.ReadLock lock = getNoteAuthLock(noteId).readLock();
    lock.lock();
    try {
      NoteAuth noteAuth = notesAuth.get(noteId);
      Set<String> runners = noteAuth == null ? EMPTY_SET : noteAuth.getRunners();
      Set<String> writers = noteAuth == null ? EMPTY_SET : noteAuth.getWriters();
      Set<String> owners = noteAuth == null ? EMPTY_SET : noteAuth.getOwners();
      return isMember(entities, runners) || isMember(entities, writers) ||
          isMember(entities, owners) || isAdmin(entities);
    } finally {
      lock.unlock();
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
