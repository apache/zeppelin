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

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.notebook.Notebook.NoteProcessor;
import org.apache.zeppelin.notebook.exception.NotePathAlreadyExistsException;
import org.apache.zeppelin.notebook.repo.NotebookRepo;
import org.apache.zeppelin.notebook.repo.NotebookRepoOperationNotAppliedException;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Tags;

/**
 * Manager class for note. It handle all the note related operations, such as get, create,
 * delete & move note.
 *
 * It load 2 kinds of metadata into memory:
 * 1. Mapping from noteId to note name
 * 2. The tree structure of notebook folder
 *
 * Note will be loaded lazily. Initially only noteId nad note name is loaded,
 * other note content is loaded until getNote is called.
 *
 */
@Singleton
public class NoteManager {
  private static final Logger LOGGER = LoggerFactory.getLogger(NoteManager.class);
  private static final int MAX_LIFECYCLE_RETRIES = 128;
  private static final long RELOAD_GUARD_TIMEOUT_MILLIS = 30_000L;
  public static final String TRASH_FOLDER = "~Trash";
  private NotebookRepo notebookRepo;
  private NoteCache noteCache;
  private final ZeppelinConfiguration zConf;

  /**
   * The folder tree and the noteId -> notePath mapping. They are held together in one
   * immutable reference so that a reload publishes both at once and concurrent note
   * operations never observe a tree and a mapping that belong to different generations.
   */
  private volatile NoteTree noteTree;
  /** Exact writable Java object for each currently published note id. Guarded by this manager. */
  private final Map<String, WeakReference<Note>> liveNotes = new HashMap<>();
  /** Advances whenever topology, content, or the current Java incarnation changes. */
  private long lifecycleVersion;
  /** New-note identities held from ACL admission through publication or exact rollback. */
  private final Map<Note, NewNoteAdmission> newNoteAdmissionsByNote = new IdentityHashMap<>();
  private final Map<String, NewNoteAdmission> newNoteAdmissionsById = new HashMap<>();
  private final Map<String, NewNoteAdmission> newNoteAdmissionsByPath = new HashMap<>();
  /** Number of callbacks admitted against the current lifecycle. Guarded by this manager. */
  private int activeCallbacks;
  /** Detects a reload attempted recursively from an admitted callback. */
  private final ThreadLocal<Integer> callbackDepth = ThreadLocal.withInitial(() -> 0);
  /** Monotonic process-local note-incarnation source. Guarded by this manager. */
  private long nextNoteIncarnation = 1L;
  /** Test hooks for deterministic lifecycle interleavings. */
  private volatile Runnable beforeCallbackAdmission;
  private volatile Runnable beforeCandidateValidation;

  /** Exact, short-lived authority to create one previously absent note identity. */
  static final class NewNoteAdmission implements AutoCloseable {
    private final NoteManager manager;
    private final Note note;
    private final String noteId;
    private final String notePath;
    private final Thread owner;
    private boolean closed;

    private NewNoteAdmission(NoteManager manager, Note note) {
      this.manager = manager;
      this.note = note;
      this.noteId = note.getId();
      this.notePath = note.getPath();
      this.owner = Thread.currentThread();
    }

    private boolean matches(Note candidate) {
      return note == candidate
          && StringUtils.equals(noteId, candidate.getId())
          && StringUtils.equals(notePath, candidate.getPath());
    }

    @Override
    public void close() {
      synchronized (this) {
        if (closed) {
          return;
        }
        closed = true;
      }
      manager.releaseNewNoteAdmission(this);
    }
  }

  @Inject
  public NoteManager(NotebookRepo notebookRepo, ZeppelinConfiguration zConf) throws IOException {
    this.zConf = zConf;
    this.notebookRepo = notebookRepo;
    this.noteCache = new NoteCache(zConf.getNoteCacheThreshold());
    this.noteTree = buildNoteTree();
  }


  /**
   * Build the tree structure of notes from the NotebookRepo. The tree is fully populated
   * before it is returned, and it is not reachable by other threads until the caller
   * publishes it to {@link #noteTree}.
   */
  private NoteTree buildNoteTree() throws IOException {
    Folder newRoot = new Folder("/", notebookRepo, noteCache, zConf);
    Folder newTrash = newRoot.getOrCreateFolder(TRASH_FOLDER);
    Map<String, String> newNotesInfo =
        notebookRepo.list(AuthenticationInfo.ANONYMOUS).values().stream()
            .collect(Collectors.toConcurrentMap(NoteInfo::getId, NoteInfo::getPath));
    NoteTree newNoteTree = new NoteTree(newRoot, newTrash, newNotesInfo);
    for (Map.Entry<String, String> entry : newNotesInfo.entrySet()) {
      try {
        addOrUpdateNoteNode(newNoteTree, new NoteInfo(entry.getKey(), entry.getValue()), false);
      } catch (IOException e) {
        LOGGER.warn(e.getMessage());
      }
    }
    return newNoteTree;
  }

  public Map<String, String> getNotesInfo() {
    return this.noteTree.notesInfo;
  }


  /**
   * Rebuild the notebook metadata from the NotebookRepo. The new tree is built completely
   * before it replaces the current one, so a concurrent note operation sees either the
   * previous tree or the new one, never a partially rebuilt tree.
   *
   * @throws IOException
   */
  public void reloadNotes() throws IOException {
    if (callbackDepth.get() > 0) {
      throw new IOException("Cannot reload notes from an active note callback");
    }
    for (int attempt = 0; attempt < MAX_LIFECYCLE_RETRIES; attempt++) {
      long expectedVersion;
      synchronized (this) {
        expectedVersion = lifecycleVersion;
      }
      NoteTree reloadedTree = buildNoteTree();
      synchronized (this) {
        awaitLifecyclePublication("reload notes");
        if (lifecycleVersion != expectedVersion) {
          continue;
        }
        for (Iterator<Map.Entry<String, WeakReference<Note>>> iterator =
            liveNotes.entrySet().iterator(); iterator.hasNext();) {
          Map.Entry<String, WeakReference<Note>> entry = iterator.next();
          Note liveNote = entry.getValue().get();
          if (liveNote != null) {
            retireLiveNoteObject(entry.getKey(), liveNote);
          }
          iterator.remove();
        }
        noteTree = reloadedTree;
        lifecycleVersion++;
        return;
      }
    }
    throw new IOException("Notebook lifecycle changed repeatedly while metadata was reloaded");
  }

  /** Waits under the manager monitor so callback admission and publication have one boundary. */
  private void awaitLifecyclePublication(String operation) throws IOException {
    long deadline = System.nanoTime()
        + TimeUnit.MILLISECONDS.toNanos(RELOAD_GUARD_TIMEOUT_MILLIS);
    while (activeCallbacks > 0 || hasNewNoteAdmissionOwnedByAnotherThread()) {
      long remaining = deadline - System.nanoTime();
      if (remaining <= 0) {
        throw new IOException("Timed out waiting for note lifecycle activity to " + operation);
      }
      try {
        TimeUnit.NANOSECONDS.timedWait(this, remaining);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("Interrupted while waiting to " + operation, e);
      }
    }
  }

  private boolean hasNewNoteAdmissionOwnedByAnotherThread() {
    Thread current = Thread.currentThread();
    for (NewNoteAdmission admission : newNoteAdmissionsById.values()) {
      if (admission.owner != current) {
        return true;
      }
    }
    return false;
  }

  private void enterCallback() {
    activeCallbacks++;
    callbackDepth.set(callbackDepth.get() + 1);
  }

  private void exitCallback() {
    synchronized (this) {
      int depth = callbackDepth.get() - 1;
      if (depth == 0) {
        callbackDepth.remove();
      } else {
        callbackDepth.set(depth);
      }
      activeCallbacks--;
      notifyAll();
    }
  }

  private Note getLiveNote(String noteId) {
    WeakReference<Note> reference = liveNotes.get(noteId);
    if (reference == null) {
      return null;
    }
    Note note = reference.get();
    if (note == null) {
      liveNotes.remove(noteId, reference);
    }
    return note;
  }

  private void registerLiveNote(Note note) throws IOException {
    Note previous = getLiveNote(note.getId());
    if (previous == note) {
      long incarnation = note.getNoteManagerIncarnation();
      if (!note.isRegisteredWith(this, incarnation)) {
        throw new StaleNoteException("Current note lost its manager incarnation");
      }
      note.setRemoved(false);
      return;
    }
    if (note.wasManaged()) {
      note.setRemoved(true);
      throw new StaleNoteException("A retired note incarnation cannot be registered again");
    }
    if (previous != null && previous != note) {
      retireLiveNoteObject(note.getId(), previous);
    }
    long incarnation = nextNoteIncarnation();
    note.registerNoteManager(this, incarnation);
    note.setRemoved(false);
    liveNotes.put(note.getId(), new WeakReference<>(note));
  }

  private long nextNoteIncarnation() throws IOException {
    if (nextNoteIncarnation <= 0 || nextNoteIncarnation == Long.MAX_VALUE) {
      throw new IOException("Note incarnation sequence exhausted");
    }
    return nextNoteIncarnation++;
  }

  private void retireLiveNoteObject(String noteId, Note note) {
    long incarnation = note.getNoteManagerIncarnation();
    note.clearNoteManager(this, incarnation);
    note.setRemoved(true);
    noteCache.removeNote(noteId, note);
  }

  private void retireLiveNote(String noteId) {
    WeakReference<Note> reference = liveNotes.remove(noteId);
    Note note = reference == null ? null : reference.get();
    if (note != null) {
      retireLiveNoteObject(noteId, note);
    } else {
      noteCache.removeNote(noteId);
    }
  }

  /**
   *
   * @return current cache size
   */
  public int getCacheSize() {
    return this.noteCache.getSize();
  }

  private void addOrUpdateNoteNode(NoteTree tree, NoteInfo noteInfo, boolean checkDuplicates)
      throws IOException {
    String notePath = noteInfo.getPath();

    if (checkDuplicates && !isNotePathAvailable(tree, notePath)) {
      throw new NotePathAlreadyExistsException("Note '" + notePath + "' existed");
    }

    String[] tokens = notePath.split("/");
    Folder curFolder = tree.root;
    for (int i = 0; i < tokens.length - 1; ++i) {
      if (!StringUtils.isBlank(tokens[i])) {
        curFolder = curFolder.getOrCreateFolder(tokens[i]);
      }
    }

    curFolder.addNote(tokens[tokens.length -1], noteInfo);
    tree.notesInfo.put(noteInfo.getId(), noteInfo.getPath());
  }

  /**
   * Check whether there exist note under this notePath.
   *
   * @param notePath
   * @return
   */
  public boolean containsNote(String notePath) {
    try {
      getNoteNode(notePath);
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  /**
   * Check whether there exist such folder.
   *
   * @param folderPath
   * @return
   */
  public boolean containsFolder(String folderPath) {
    try {
      getFolder(folderPath);
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  /**
   * Save note to NoteManager, it won't check duplicates, this is used when updating note.
   * Only save note in loaded state. Unload state means its content is empty.
   *
   * @param note
   * @param subject
   * @throws IOException
   */
  public void saveNote(Note note, AuthenticationInfo subject) throws IOException {
    saveNote(note, subject, false);
  }

  /**
   * Saves a note only while its id is still published in this manager.
   *
   * <p>This is used by {@link Notebook} mutation paths that already registered the note. Keeping
   * the registration check in the same monitor as the repository save prevents a completed
   * removal from being followed by a stale save that recreates the note.
   */
  void saveExistingNote(Note note, AuthenticationInfo subject) throws IOException {
    saveNote(note, subject, true);
  }

  /** Applies one NOTE_UPDATE mutation and rolls fields back on a proven no-effect failure. */
  void updateExistingNote(
      Note note, String name, Map<String, Object> config, AuthenticationInfo subject)
      throws IOException {
    synchronized (this) {
      String previousPath = note.getPath();
      String previousName = note.getName();
      String previousPendingSource = note.getPendingPathSource();
      Map<String, Object> previousConfig = new HashMap<>(note.getConfig());
      note.setNameInternal(name, true);
      note.setConfig(new HashMap<>(config));
      try {
        saveNote(note, subject, true);
      } catch (IOException | RuntimeException e) {
        boolean topologyUnchanged =
            StringUtils.equals(previousPath, this.noteTree.notesInfo.get(note.getId()));
        boolean provedNoEffect = e instanceof NotePathAlreadyExistsNotAppliedException
            || e instanceof NotebookRepoOperationNotAppliedException;
        if (topologyUnchanged && provedNoEffect) {
          note.restoreUpdateState(
              previousPath, previousName, previousPendingSource, previousConfig);
          lifecycleVersion++;
        }
        throw e;
      }
    }
  }

  /**
   * Persists a detached revision only while its id and path still identify the published note.
   *
   * <p>Versioned repositories return a newly materialized {@link Note}, so exact Java-object
   * registration cannot be required here. Requiring the existing id and unchanged path keeps this
   * compatibility path from resurrecting a note removed or moved while the revision was loaded.
   * Revision materialization is intentionally kept separate from the generic save path.
   */
  void saveRevisionNote(Note note, String expectedPath, AuthenticationInfo subject)
      throws IOException {
    synchronized (this) {
      String currentPath = note == null ? null : this.noteTree.notesInfo.get(note.getId());
      if (note == null || note.isRemoved()
          || !StringUtils.equals(expectedPath, currentPath)
          || !StringUtils.equals(expectedPath, note.getPath())) {
        if (note != null) {
          note.setRemoved(true);
        }
        throw new StaleNoteException(
            "Revision no longer identifies the current note at " + expectedPath);
      }
      saveNote(note, subject, false);
    }
  }

  private void saveNote(Note note, AuthenticationInfo subject, boolean requireRegistration)
      throws IOException {
    synchronized (this) {
      rejectConflictingNewNoteAdmission(note);
      Note current = getLiveNote(note.getId());
      if (note.isRemoved() || (requireRegistration
          && (current != note
              || !note.isRegisteredWith(this, note.getNoteManagerIncarnation())))) {
        note.setRemoved(true);
        LOGGER.warn("Try to save note: {} when it is removed or no longer registered",
            note.getId());
        if (requireRegistration) {
          throw new StaleNoteException(
              "Note " + note.getId() + " is removed or no longer registered");
        }
        return;
      }
      if (!requireRegistration && current != note && note.wasManaged()) {
        note.setRemoved(true);
        throw new StaleNoteException("A retired note incarnation cannot be saved");
      }

      String committedPath = this.noteTree.notesInfo.get(note.getId());
      boolean pendingPathChange = note.hasPendingPathChangeFrom(committedPath);
      if (requireRegistration && !StringUtils.equals(committedPath, note.getPath())
          && !pendingPathChange) {
        note.setRemoved(true);
        throw new StaleNoteException(
            "Note " + note.getId() + " no longer identifies its committed path");
      }
      if (pendingPathChange) {
        commitPendingPathChange(note, committedPath, subject);
      }

      // Persist before publishing a new path or Java incarnation. If the repository reports a
      // failure, the manager continues to expose the previously committed state.
      try {
        this.notebookRepo.save(note, subject);
      } catch (IOException | RuntimeException e) {
        // The repository outcome may be uncertain. Invalidate candidates that read concurrently
        // so none can publish bytes observed during the failed attempt.
        lifecycleVersion++;
        throw e;
      }
      addOrUpdateNoteNode(this.noteTree, new NoteInfo(note), false);
      noteCache.putNote(note);
      registerLiveNote(note);
      note.clearPendingPathChange();
      // A force load that started before this save must retry instead of publishing older bytes.
      lifecycleVersion++;
    }
  }

  private void commitPendingPathChange(
      Note note, String committedPath, AuthenticationInfo subject) throws IOException {
    String destinationPath = note.getPath();
    if (!isNotePathAvailable(this.noteTree, destinationPath)) {
      throw new NotePathAlreadyExistsNotAppliedException(
          "Note '" + destinationPath + "' existed");
    }
    try {
      this.notebookRepo.validateNoteMove(
          note.getId(), committedPath, destinationPath, subject);
    } catch (NotebookRepoOperationNotAppliedException e) {
      throw e;
    } catch (IOException | RuntimeException e) {
      throw new NotebookRepoOperationNotAppliedException(
          "Repository rejected note move before mutation", e);
    }
    this.notebookRepo.move(note.getId(), committedPath, destinationPath, subject);
    publishNoteMove(this.noteTree, note.getId(), committedPath, destinationPath);
    note.clearPendingPathChange();
    lifecycleVersion++;
  }

  boolean setPendingName(Note note, String name) {
    synchronized (this) {
      if (note == null || getLiveNote(note.getId()) != note || note.isRemoved()) {
        return false;
      }
      note.setNameInternal(name, true);
      lifecycleVersion++;
      return true;
    }
  }

  public void addNote(Note note, AuthenticationInfo subject) throws IOException {
    synchronized (this) {
      validateNewNotePath(note, subject);
      validateNewNotePublication(note);
      addOrUpdateNoteNode(this.noteTree, new NoteInfo(note), true);
      noteCache.putNote(note);
      registerLiveNote(note);
      lifecycleVersion++;
    }
  }

  /** Saves a new note before publishing it through the in-memory tree and cache. */
  void addAndSaveNote(Note note, AuthenticationInfo subject) throws IOException {
    synchronized (this) {
      validateNewNotePublication(note);
      try {
        this.notebookRepo.save(note, subject);
      } catch (IOException | RuntimeException e) {
        lifecycleVersion++;
        throw e;
      }
      addOrUpdateNoteNode(this.noteTree, new NoteInfo(note), false);
      noteCache.putNote(note);
      registerLiveNote(note);
      lifecycleVersion++;
    }
  }

  NewNoteAdmission reserveNewNoteAdmission(Note note) throws IOException {
    synchronized (this) {
      if (note == null || note.getId() == null || note.getPath() == null
          || note.wasManaged()
          || this.noteTree.notesInfo.containsKey(note.getId())
          || !isNotePathAvailable(this.noteTree, note.getPath())
          || newNoteAdmissionsById.containsKey(note.getId())
          || newNoteAdmissionsByPath.containsKey(note.getPath())) {
        throw new NotePathAlreadyExistsNotAppliedException(
            "Note '" + (note == null ? null : note.getPath()) + "' existed");
      }
      NewNoteAdmission admission = new NewNoteAdmission(this, note);
      newNoteAdmissionsByNote.put(note, admission);
      newNoteAdmissionsById.put(admission.noteId, admission);
      newNoteAdmissionsByPath.put(admission.notePath, admission);
      lifecycleVersion++;
      return admission;
    }
  }

  private void releaseNewNoteAdmission(NewNoteAdmission admission) {
    synchronized (this) {
      newNoteAdmissionsByNote.remove(admission.note, admission);
      newNoteAdmissionsById.remove(admission.noteId, admission);
      newNoteAdmissionsByPath.remove(admission.notePath, admission);
      lifecycleVersion++;
      notifyAll();
    }
  }

  void completeNewNoteAdmission(NewNoteAdmission admission) {
    admission.close();
  }

  private void validateNewNotePublication(Note note) throws IOException {
    NewNoteAdmission byNote = newNoteAdmissionsByNote.get(note);
    NewNoteAdmission byId = newNoteAdmissionsById.get(note.getId());
    NewNoteAdmission byPath = newNoteAdmissionsByPath.get(note.getPath());
    if (byNote != null && (!byNote.matches(note) || byId != byNote || byPath != byNote)) {
      throw new NotePathAlreadyExistsNotAppliedException(
          "New-note admission changed before publication");
    }
    if (byNote == null && (byId != null || byPath != null)) {
      throw new NotePathAlreadyExistsNotAppliedException(
          "Note '" + note.getPath() + "' is reserved for creation");
    }
    if (this.noteTree.notesInfo.containsKey(note.getId())
        || !isNotePathAvailable(this.noteTree, note.getPath())) {
      throw new NotePathAlreadyExistsNotAppliedException(
          "Note '" + note.getPath() + "' existed");
    }
  }

  private void rejectConflictingNewNoteAdmission(Note note) throws IOException {
    NewNoteAdmission byNote = newNoteAdmissionsByNote.get(note);
    NewNoteAdmission byId = newNoteAdmissionsById.get(note.getId());
    NewNoteAdmission byPath = newNoteAdmissionsByPath.get(note.getPath());
    if ((byNote != null && !byNote.matches(note))
        || (byId != null && !byId.matches(note))
        || (byPath != null && !byPath.matches(note))) {
      throw new NotePathAlreadyExistsNotAppliedException(
          "Note '" + note.getPath() + "' is reserved for creation");
    }
  }

  private void validateNewNotePath(Note note, AuthenticationInfo subject) throws IOException {
    try {
      notebookRepo.validateNotePath(note.getId(), note.getPath(), subject);
    } catch (NotebookRepoOperationNotAppliedException e) {
      throw e;
    } catch (IOException e) {
      throw new NotebookRepoOperationNotAppliedException(
          "Repository rejected note path before saving", e);
    }
  }

  /**
   * Add or update Note
   *
   * @param note
   * @throws IOException
   */
  public void saveNote(Note note) throws IOException {
    saveNote(note, AuthenticationInfo.ANONYMOUS);
  }

  /**
   * Remove note from NotebookRepo and NoteManager
   *
   * @param noteId
   * @param subject
   * @throws IOException
   */
  public void removeNote(String noteId, AuthenticationInfo subject) throws IOException {
    synchronized (this) {
      NoteTree tree = this.noteTree;
      String notePath = tree.notesInfo.get(noteId);
      if (notePath == null) {
        return;
      }
      this.notebookRepo.remove(noteId, notePath, subject);
      tree.notesInfo.remove(noteId);
      Folder folder = getFolder(tree, getFolderName(notePath));
      folder.removeNote(getNoteName(notePath));
      retireLiveNote(noteId);
      lifecycleVersion++;
    }
  }

  /**
   * Removes a note published by {@link #addNote(Note, AuthenticationInfo)} from the in-memory tree
   * and cache without touching repository storage.
   */
  void removeNoteFromMemory(String noteId) throws IOException {
    synchronized (this) {
      NoteTree tree = this.noteTree;
      String notePath = tree.notesInfo.remove(noteId);
      if (notePath != null) {
        Folder folder = getFolder(tree, getFolderName(notePath));
        folder.removeNote(getNoteName(notePath));
      }
      retireLiveNote(noteId);
      lifecycleVersion++;
    }
  }

  /** Removes an in-memory registration only when the exact Java incarnation is still current. */
  boolean removeNoteFromMemoryIfCurrent(Note note) throws IOException {
    synchronized (this) {
      if (getLiveNote(note.getId()) != note) {
        return false;
      }
      NoteTree tree = this.noteTree;
      String notePath = tree.notesInfo.remove(note.getId());
      if (notePath != null) {
        Folder folder = getFolder(tree, getFolderName(notePath));
        folder.removeNote(getNoteName(notePath));
      }
      retireLiveNote(note.getId());
      lifecycleVersion++;
      return true;
    }
  }

  public void moveNote(String noteId,
                       String newNotePath,
                       AuthenticationInfo subject) throws IOException {
    if (noteId == null) {
      throw new IOException("No metadata found for this note: " + noteId);
    }

    String notePath;
    synchronized (this) {
      NoteTree tree = this.noteTree;
      if (!isNotePathAvailable(tree, newNotePath)) {
        throw new NotePathAlreadyExistsException("Note '" + newNotePath + "' existed");
      }

      notePath = tree.notesInfo.get(noteId);
      getNoteNode(tree, notePath);
      Note liveNote = getLiveNote(noteId);
      if (liveNote != null && liveNote.hasPendingPathChange()) {
        throw new StaleNoteException(
            "Cannot move note while a deferred name change is pending: " + noteId);
      }

      // Repositories with a non-mutating preflight can reject invalid destinations before
      // in-memory metadata changes. The move itself remains in its original sequence because
      // remote repositories may mutate state before reporting a failure.
      this.notebookRepo.validateNoteMove(noteId, notePath, newNotePath, subject);

      // update notebookrepo
      this.notebookRepo.move(noteId, notePath, newNotePath, subject);
      publishNoteMove(tree, noteId, notePath, newNotePath);

      // Update path of the note. Access the cache directly to avoid the readLock and the
      // disk load that processNote would add while we hold this monitor. The reverse edge
      // via noteCache.putNote() -> LRU eviction is safe: NoteCache only ever tryLock()s.
      if (!StringUtils.equals(notePath, newNotePath)) {
        if (liveNote != null) {
          liveNote.setPath(newNotePath);
        }
        lifecycleVersion++;
      }
    }

    // save note if note name is changed, because we need to update the note field in note json.
    String oldNoteName = getNoteName(notePath);
    String newNoteName = getNoteName(newNotePath);
    if (!StringUtils.equals(oldNoteName, newNoteName)) {
      processNote(noteId,
        note -> {
          // null when the noteId already left the mapping, e.g. a concurrent remove.
          if (note == null) {
            return null;
          }
          // newNotePath was fixed at method entry, so re-read the current path and save
          // it under the same monitor to keep a concurrent move out of the gap.
          synchronized (this) {
            String currentPath = this.noteTree.notesInfo.get(noteId);
            if (currentPath != null) {
              if (!note.hasPendingPathChangeFrom(currentPath)) {
                note.setPath(currentPath);
              }
              saveExistingNote(note, subject);
            }
          }
          return null;
        });
    }
  }

  private void publishNoteMove(
      NoteTree tree, String noteId, String notePath, String newNotePath) throws IOException {
    NoteNode noteNode = getNoteNode(tree, notePath);
    noteNode.getParent().removeNote(getNoteName(notePath));
    noteNode.setNotePath(newNotePath);
    String newParent = getFolderName(newNotePath);
    Folder newFolder = getOrCreateFolder(tree, newParent);
    newFolder.addNoteNode(noteNode);
    tree.notesInfo.put(noteId, newNotePath);
  }

  public void moveFolder(String folderPath,
                         String newFolderPath,
                         AuthenticationInfo subject) throws IOException {
    synchronized (this) {
      // update notebookrepo
      this.notebookRepo.move(folderPath, newFolderPath, subject);

      // update filesystem tree
      NoteTree tree = this.noteTree;
      Folder folder = getFolder(tree, folderPath);
      folder.getParent().removeFolder(folder.getName(), subject);
      Folder newFolder = getOrCreateFolder(tree, newFolderPath);
      newFolder.getParent().addFolder(newFolder.getName(), folder);

      // update notesInfo
      for (NoteInfo noteInfo : folder.getNoteInfoRecursively()) {
        tree.notesInfo.put(noteInfo.getId(), noteInfo.getPath());
        Note liveNote = getLiveNote(noteInfo.getId());
        if (liveNote != null) {
          liveNote.setPath(noteInfo.getPath());
        }
      }
      lifecycleVersion++;
    }
  }

  /**
   * Returns the NoteInfo of all notes under the given folder, without removing them.
   *
   * @param folderPath
   * @return
   * @throws IOException
   */
  public List<NoteInfo> getNoteInfoRecursively(String folderPath) throws IOException {
    return getFolder(folderPath).getNoteInfoRecursively();
  }

  /**
   * Remove the folder from the tree and returns the affected NoteInfo under this folder.
   *
   * @param folderPath
   * @param subject
   * @return
   * @throws IOException
   */
  public List<NoteInfo> removeFolder(String folderPath, AuthenticationInfo subject) throws IOException {

    synchronized (this) {
      // update notebookrepo
      this.notebookRepo.remove(folderPath, subject);

      // update filesystem tree
      NoteTree tree = this.noteTree;
      Folder folder = getFolder(tree, folderPath);
      List<NoteInfo> noteInfos = folder.getParent().removeFolder(folder.getName(), subject);

      // update notesInfo and evict the deleted notes from the cache, mirroring removeNote
      for (NoteInfo noteInfo : noteInfos) {
        tree.notesInfo.remove(noteInfo.getId());
        retireLiveNote(noteInfo.getId());
      }
      lifecycleVersion++;

      return noteInfos;
    }
  }

  /**
   * Process note from NotebookRepo in an eviction aware manner.
   *
   * @param noteId
   * @param reload
   * @param noteProcessor
   * @return result of the noteProcessor
   * @throws IOException
   */
  public <T> T processNote(String noteId, boolean reload, NoteProcessor<T> noteProcessor)
      throws IOException {
    if (reload && callbackDepth.get() > 0) {
      throw new IOException("Cannot force reload a note from an active note callback");
    }
    for (int attempt = 0; attempt < MAX_LIFECYCLE_RETRIES; attempt++) {
      NoteTree expectedTree;
      NoteNode noteNode;
      String expectedPath;
      long expectedVersion;
      Note note;
      synchronized (this) {
        expectedTree = this.noteTree;
        if (expectedTree == null || noteId == null
            || !expectedTree.notesInfo.containsKey(noteId)) {
          note = null;
          noteNode = null;
          expectedPath = null;
          expectedVersion = lifecycleVersion;
        } else {
          expectedPath = expectedTree.notesInfo.get(noteId);
          noteNode = getNoteNode(expectedTree, expectedPath);
          expectedVersion = lifecycleVersion;
          note = reload ? null : getLiveNote(noteId);
          if (note != null && !isCurrentOrPendingPath(note, expectedPath)) {
            note = null;
          }
        }
      }

      if (noteNode == null) {
        return noteProcessor.process(null);
      }
      // A candidate loaded through the public NoteNode bridge may be cached without manager
      // validation. When no exact live incarnation exists, read repository bytes directly.
      boolean repositoryCandidateLoaded = note == null;
      Note candidate = note == null ? noteNode.loadNote(reload, false) : note;
      Runnable candidateHook = beforeCandidateValidation;
      if (candidateHook != null) {
        candidateHook.run();
      }

      synchronized (this) {
        if (reload) {
          awaitLifecyclePublication("publish force-reloaded note");
        }
        if (this.noteTree != expectedTree
            || (repositoryCandidateLoaded && lifecycleVersion != expectedVersion)
            || !StringUtils.equals(expectedPath, this.noteTree.notesInfo.get(noteId))) {
          continue;
        }

        Note current = getLiveNote(noteId);
        if (!reload && current != null && isCurrentOrPendingPath(current, expectedPath)) {
          note = current;
        } else if (candidate == null) {
          if (reload) {
            if (current != null) {
              retireLiveNote(noteId);
            } else {
              noteCache.removeNote(noteId);
            }
            lifecycleVersion++;
          }
          note = null;
        } else {
          if (!StringUtils.equals(noteId, candidate.getId())) {
            throw new IOException("Repository returned note " + candidate.getId()
                + " while loading " + noteId);
          }
          candidate.setPath(expectedPath);
          candidate.setCronSupported(zConf);
          if (current != candidate) {
            registerLiveNote(candidate);
            noteCache.putNote(candidate);
            lifecycleVersion++;
          } else if (reload) {
            lifecycleVersion++;
          }
          note = candidate;
        }
      }

      if (note == null) {
        return noteProcessor.process(null);
      }
      note.getLock().readLock().lock();
      try {
        Runnable admissionHook = beforeCallbackAdmission;
        if (admissionHook != null) {
          admissionHook.run();
        }
        synchronized (this) {
          if (getLiveNote(noteId) != note
              || this.noteTree != expectedTree
              || !StringUtils.equals(expectedPath, this.noteTree.notesInfo.get(noteId))
              || !isCurrentOrPendingPath(note, expectedPath)) {
            continue;
          }
          enterCallback();
        }
        try {
          return noteProcessor.process(note);
        } finally {
          exitCallback();
        }
      } finally {
        note.getLock().readLock().unlock();
      }
    }
    throw new IOException("Notebook lifecycle changed repeatedly while note was loaded");
  }

  /**
   * Process note from NotebookRepo in an eviction aware manner.
   *
   * @param noteId
   * @param noteProcessor
   * @return result of the noteProcessor
   * @throws IOException
   */
  public <T> T processNote(String noteId, NoteProcessor<T> noteProcessor) throws IOException {
    return processNote(noteId, false, noteProcessor);
  }

  void setBeforeCallbackAdmissionForTesting(Runnable hook) {
    this.beforeCallbackAdmission = hook;
  }

  void setBeforeCandidateValidationForTesting(Runnable hook) {
    this.beforeCandidateValidation = hook;
  }

  private static boolean isCurrentOrPendingPath(Note note, String committedPath) {
    return StringUtils.equals(committedPath, note.getPath())
        || note.hasPendingPathChangeFrom(committedPath);
  }

  /**
   *
   * @param folderName  Absolute path of folder name
   * @return
   */
  public Folder getOrCreateFolder(String folderName) {
    return getOrCreateFolder(this.noteTree, folderName);
  }

  private static Folder getOrCreateFolder(NoteTree tree, String folderName) {
    String[] tokens = folderName.split("/");
    Folder curFolder = tree.root;
    for (int i = 0; i < tokens.length; ++i) {
      if (!StringUtils.isBlank(tokens[i])) {
        curFolder = curFolder.getOrCreateFolder(tokens[i]);
      }
    }
    return curFolder;
  }

  private NoteNode getNoteNode(String notePath) throws IOException {
    return getNoteNode(this.noteTree, notePath);
  }

  private static NoteNode getNoteNode(NoteTree tree, String notePath) throws IOException {
    String[] tokens = notePath.split("/");
    Folder curFolder = tree.root;
    for (int i = 0; i < tokens.length - 1; ++i) {
      if (!StringUtils.isBlank(tokens[i])) {
        curFolder = curFolder.getFolder(tokens[i]);
        if (curFolder == null) {
          throw new IOException("Can not find note: " + notePath);
        }
      }
    }
    NoteNode noteNode = curFolder.getNote(tokens[tokens.length - 1]);
    if (noteNode == null) {
      throw new IOException("Can not find note: " + notePath);
    }
    return noteNode;
  }

  private Folder getFolder(String folderPath) throws IOException {
    return getFolder(this.noteTree, folderPath);
  }

  private static Folder getFolder(NoteTree tree, String folderPath) throws IOException {
    String[] tokens = folderPath.split("/");
    Folder curFolder = tree.root;
    for (int i = 0; i < tokens.length; ++i) {
      if (!StringUtils.isBlank(tokens[i])) {
        curFolder = curFolder.getFolder(tokens[i]);
        if (curFolder == null) {
          throw new IOException("Can not find folder: " + folderPath);
        }
      }
    }
    return curFolder;
  }

  public Folder getTrashFolder() {
    return this.noteTree.trash;
  }

  private String getFolderName(String notePath) {
    int pos = notePath.lastIndexOf('/');
    return notePath.substring(0, pos);
  }

  private String getNoteName(String notePath) {
    int pos = notePath.lastIndexOf('/');
    return notePath.substring(pos + 1);
  }

  private static boolean isNotePathAvailable(NoteTree tree, String notePath) {
    String[] tokens = notePath.split("/");
    Folder curFolder = tree.root;
    for (int i = 0; i < tokens.length - 1; ++i) {
      if (!StringUtils.isBlank(tokens[i])) {
        curFolder = curFolder.getFolder(tokens[i]);
        if (curFolder == null) {
          return true;
        }
      }
    }
    if (curFolder.containsNote(tokens[tokens.length - 1])) {
      return false;
    }

    return true;
  }

  public String getNoteIdByPath(String notePath) throws IOException {
    NoteNode noteNode = getNoteNode(notePath);
    return noteNode.getNoteId();
  }

  /**
   * The two indexes that together locate a note: the folder tree and the noteId -> notePath
   * mapping. A note lookup resolves the id through the mapping and then walks the tree, so
   * the two must belong to the same generation. Holding them in one immutable reference lets
   * a reload replace both of them in a single assignment.
   */
  private static class NoteTree {
    private final Folder root;
    private final Folder trash;
    // noteId -> notePath
    private final Map<String, String> notesInfo;

    NoteTree(Folder root, Folder trash, Map<String, String> notesInfo) {
      this.root = root;
      this.trash = trash;
      this.notesInfo = notesInfo;
    }
  }

  /**
   * Represent one folder that could contains sub folders and note files.
   */
  public static class Folder {

    private String name;
    private Folder parent;
    private NotebookRepo notebookRepo;
    private NoteCache noteCache;
    private final ZeppelinConfiguration zConf;

    // noteName -> NoteNode
    private Map<String, NoteNode> notes = new ConcurrentHashMap<>();
    // folderName -> Folder
    private Map<String, Folder> subFolders = new ConcurrentHashMap<>();

    public Folder(String name, NotebookRepo notebookRepo, NoteCache noteCache,
        ZeppelinConfiguration zConf) {
      this.name = name;
      this.zConf = zConf;
      this.notebookRepo = notebookRepo;
      this.noteCache = noteCache;
    }

    public Folder(String name, Folder parent, NotebookRepo notebookRepo, NoteCache noteCache,
        ZeppelinConfiguration zConf) {
      this(name, notebookRepo, noteCache, zConf);
      this.parent = parent;
    }

    public synchronized Folder getOrCreateFolder(String folderName) {
      if (StringUtils.isBlank(folderName)) {
        return this;
      }
      if (!subFolders.containsKey(folderName)) {
        subFolders.put(folderName, new Folder(folderName, this, notebookRepo, noteCache, zConf));
      }
      return subFolders.get(folderName);
    }

    public Folder getParent() {
      return parent;
    }

    public void setParent(Folder parent) {
      this.parent = parent;
    }

    public String getName() {
      return name;
    }

    public void setName(String name) {
      this.name = name;
    }

    public Folder getFolder(String folderName) {
      return subFolders.get(folderName);
    }

    public Map<String, Folder> getFolders() {
      return subFolders;
    }

    public NoteNode getNote(String noteName) {
      return this.notes.get(noteName);
    }

    public void addNote(String noteName, NoteInfo noteInfo) {
      notes.put(noteName, new NoteNode(noteInfo, this, notebookRepo, noteCache, zConf));
    }

    /**
     * Attach another folder under this folder, this is used when moving folder.
     * The path of notes under this folder also need to be updated.
     */
    public void addFolder(String folderName, Folder folder) throws IOException {
      subFolders.put(folderName, folder);
      folder.setParent(this);
      folder.setName(folderName);
      for (NoteNode noteNode : folder.getNoteNodeRecursively()) {
        noteNode.updateNotePath();
      }
    }

    public boolean containsNote(String noteName) {
      return notes.containsKey(noteName);
    }

    /**
     * Attach note under this folder, this is used when moving note
     * @param noteNode
     */
    public void addNoteNode(NoteNode noteNode) {
      this.notes.put(noteNode.getNoteName(), noteNode);
      noteNode.setParent(this);
    }

    public void removeNote(String noteName) {
      this.notes.remove(noteName);
    }

    public List<NoteInfo> removeFolder(String folderName,
                                   AuthenticationInfo subject) throws IOException {
      Folder folder = this.subFolders.remove(folderName);
      return folder.getNoteInfoRecursively();
    }

    public List<NoteInfo> getNoteInfoRecursively() {
      List<NoteInfo> notesInfo = new ArrayList<>();
      for (NoteNode noteNode : this.notes.values()) {
        notesInfo.add(noteNode.getNoteInfo());
      }
      for (Folder folder : subFolders.values()) {
        notesInfo.addAll(folder.getNoteInfoRecursively());
      }
      return notesInfo;
    }

    public List<NoteNode> getNoteNodeRecursively() {
      List<NoteNode> noteNodeRecursively = new ArrayList<>();
      noteNodeRecursively.addAll(this.notes.values());
      for (Folder folder : subFolders.values()) {
        noteNodeRecursively.addAll(folder.getNoteNodeRecursively());
      }
      return noteNodeRecursively;
    }

    public Map<String, NoteNode> getNotes() {
      return notes;
    }

    public String getPath() {
      // root
      if (name.equals("/")) {
        return name;
      }
      // folder under root
      if (parent.name.equals("/")) {
        return "/" + name;
      }
      // other cases
      return parent.toString() + "/" + name;
    }

    @Override
    public String toString() {
      return getPath();
    }
  }

  /**
   * One node in the file system tree structure which represent the note.
   * This class has 2 usage scenarios:
   * 1. metadata of note (only noteId and note name is loaded via reading the file name)
   * 2. the note object (note content is loaded from NotebookRepo)
   * <br>
   * It will load note from NotebookRepo lazily until method getNote is called.
   * A NoteCache ensures to free up resources, because its size is limited.
   */
  public static class NoteNode {

    private Folder parent;
    private NoteInfo noteInfo;
    private NotebookRepo notebookRepo;
    private NoteCache noteCache;
    private ZeppelinConfiguration zConf;

    public NoteNode(NoteInfo noteInfo, Folder parent, NotebookRepo notebookRepo,
        NoteCache noteCache, ZeppelinConfiguration zConf) {
      this.noteInfo = noteInfo;
      this.parent = parent;
      this.notebookRepo = notebookRepo;
      this.noteCache = noteCache;
      this.zConf = zConf;
    }

    /**
     * This method will process note in a eviction aware manner by loading it from NotebookRepo.
     *
     * If you just want to get noteId, noteName or
     * notePath, you can call method getNoteId, getNoteName & getNotePath
     *
     * @param reload force a reload from {@link NotebookRepo}
     * @param noteProcessor callback
     * @return result of the noteProcessor
     * @throws IOException
     */
    public <T> T loadAndProcessNote(boolean reload, NoteProcessor<T> noteProcessor)
        throws IOException {
      Note note = loadNote(reload, true);
      if (note == null) {
        return noteProcessor.process(null);
      }
      synchronized (this) {
        Note cached = noteCache.getNote(noteInfo.getId());
        if (!reload && cached != null) {
          note = cached;
        } else {
          noteCache.putNote(note);
        }
      }
      try {
        note.getLock().readLock().lock();
        // process note
        return noteProcessor.process(note);
      } finally {
        note.getLock().readLock().unlock();
      }
    }

    /**
     * Loads a candidate without publishing repository bytes into the shared cache.
     *
     * <p>{@link NoteManager} validates the tree generation and exact Java incarnation before it
     * makes a repository-loaded candidate visible. The public bridge above retains the historical
     * cache behavior for external callers of this nested public type.
     */
    private Note loadNote(boolean reload, boolean allowCache) throws IOException {
      synchronized (this) {
        Note note = reload || !allowCache ? null : noteCache.getNote(noteInfo.getId());
        if (note == null) {
          note = notebookRepo.get(
              noteInfo.getId(), noteInfo.getPath(), AuthenticationInfo.ANONYMOUS);
          if (note == null) {
            return null;
          }
          if (!StringUtils.equals(noteInfo.getId(), note.getId())) {
            throw new IOException("Repository returned note " + note.getId()
                + " while loading " + noteInfo.getId());
          }
          if (note.isRemoved() || note.wasManaged()) {
            // Some in-memory/plugin repositories return the same mutable Note instance they were
            // given. A previously managed object must be cloned so an old retained reference
            // cannot regain save authority through object-identity ABA.
            NoteParser parser = notebookRepo.getNoteParser();
            if (parser == null) {
              parser = new GsonNoteParser(zConf);
            }
            Note reloadedNote = parser.fromJson(noteInfo.getId(), parser.toJson(note));
            if (reloadedNote == null || reloadedNote == note) {
              throw new IOException("Repository parser did not create a new note incarnation");
            }
            note = reloadedNote;
          }
          note.setPath(noteInfo.getPath());
          note.setCronSupported(zConf);
        }
        return note;
      }
    }

    public String getNoteId() {
      return this.noteInfo.getId();
    }

    public String getNoteName() {
      return this.noteInfo.getNoteName();
    }

    public String getNotePath() {
      if (parent.getPath().equals("/")) {
        return parent.getPath() + noteInfo.getNoteName();
      } else {
        return parent.getPath() + "/" + noteInfo.getNoteName();
      }
    }

    public NoteInfo getNoteInfo() {
      return this.noteInfo;
    }

    public Folder getParent() {
      return parent;
    }

    @Override
    public String toString() {
      return getNotePath();
    }

    public void setParent(Folder parent) {
      this.parent = parent;
    }

    public void setNotePath(String notePath) {
      this.noteInfo.setPath(notePath);
    }

    /**
     * This is called when the ancestor folder is moved.
     */
    public void updateNotePath() {
      this.noteInfo.setPath(getNotePath());
    }
  }

  /**
   * Leverage a simple LRU cache for notes.
   * Notes are not evicted in case they are currently in use (have a lock).
   */
  private static class NoteCache {

    private static final Logger LOGGER = LoggerFactory.getLogger(NoteCache.class);

    private final int threshold;
    private final Map<String, Note> lruCache;
    private final Counter cacheHit;
    private final Counter cacheMiss;

    public NoteCache(final int threshold) {
      // Registering the threshold to compare the configured threshold with the actual note cache
      this.threshold = Metrics.gauge("zeppelin_note_cache_threshold", Tags.empty(), threshold);
      // use a synchronized map to make the NoteCache thread-safe
      this.lruCache = Metrics.gaugeMapSize("zeppelin_note_cache", Tags.empty(), Collections.synchronizedMap(new LRUCache()));
      this.cacheHit = Metrics.counter("zeppelin_note_cache_hit", Tags.empty());
      this.cacheMiss = Metrics.counter("zeppelin_note_cache_miss", Tags.empty());
    }

    public int getSize() {
      return lruCache.size();
    }

    public Note getNote(String noteId) {
      Note note = lruCache.get(noteId);
      if (note != null) {
        cacheHit.increment();
      } else {
        cacheMiss.increment();
      }
      return note;
    }

    public void putNote(Note note) {
      lruCache.put(note.getId(), note);
    }

    public Note removeNote(String noteId) {
      return lruCache.remove(noteId);
    }

    public boolean removeNote(String noteId, Note note) {
      synchronized (lruCache) {
        if (lruCache.get(noteId) != note) {
          return false;
        }
        lruCache.remove(noteId);
        return true;
      }
    }

    private class LRUCache extends LinkedHashMap<String, Note> {

      private static final long serialVersionUID = 1L;

      public LRUCache() {
        super(NoteCache.this.threshold, 0.5f, true /* lru by access mode */);
      }

      @Override
      protected boolean removeEldestEntry(java.util.Map.Entry<String, Note> eldest) {
        if (size() <= NoteCache.this.threshold) {
          return false;
        }
        final Note eldestNote = eldest.getValue();
        final Lock lock = eldestNote.getLock().writeLock();
        if (lock.tryLock()) { // avoid eviction in case the note is in use
          try {
            return true;
          } finally {
            lock.unlock();
          }
        } else {
          LOGGER.info("Can not evict note {}, because the write lock can not be acquired. {} notes currently loaded.",
              eldestNote.getId(), size());
          cleanupCache();
          return false;
        }
      }

      private void cleanupCache() {
        Iterator<Map.Entry<String, Note>> iterator = this.entrySet().iterator();
        int count = 0;
        // if size >= shrinked_size and have next() try remove
        while ((this.size() - 1) >= NoteCache.this.threshold && iterator.hasNext()) {
          Map.Entry<String, Note> noteEntry = iterator.next();
          final Note note = noteEntry.getValue();
          final Lock lock = note.getLock().writeLock();
          if (lock.tryLock()) { // avoid eviction in case the note is in use
            try {
              iterator.remove(); // remove LRU element from LinkedHashMap
              LOGGER.debug("Remove note {} from LRU Cache", note.getId());
              ++count;
            } finally {
              lock.unlock();
            }
          }
        }
        LOGGER.info("The cache cleanup removes {} entries", count);
      }
    }
  }

  /** Raised when a caller tries to persist a Note object that is no longer current. */
  static class StaleNoteException extends IOException {
    private static final long serialVersionUID = 1L;

    StaleNoteException(String message) {
      super(message);
    }
  }

  /** Duplicate admission rejected before a repository save was attempted. */
  static class NotePathAlreadyExistsNotAppliedException
      extends NotePathAlreadyExistsException {
    private static final long serialVersionUID = 1L;

    NotePathAlreadyExistsNotAppliedException(String message) {
      super(message);
    }
  }
}
