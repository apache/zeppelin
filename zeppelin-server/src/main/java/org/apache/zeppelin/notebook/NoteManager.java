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
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Collectors;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.notebook.Notebook.NoteProcessor;
import org.apache.zeppelin.notebook.exception.NotePathAlreadyExistsException;
import org.apache.zeppelin.notebook.repo.NotebookRepo;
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
  private static final int NOTE_LIFECYCLE_LOCK_STRIPES = 64;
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
  private final ReentrantReadWriteLock noteTreeLifecycleLock =
      new ReentrantReadWriteLock(true);
  private final ReentrantReadWriteLock[] noteLifecycleLocks = createNoteLifecycleLocks();
  // Exact-id locks keep ordinary processing and persistence bound to one note incarnation
  // without making unrelated note ids that share a lifecycle stripe block each other.
  private final Map<String, ReentrantReadWriteLock> noteIncarnationLocks =
      new ConcurrentHashMap<>();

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

  private static ReentrantReadWriteLock[] createNoteLifecycleLocks() {
    ReentrantReadWriteLock[] locks = new ReentrantReadWriteLock[NOTE_LIFECYCLE_LOCK_STRIPES];
    for (int i = 0; i < locks.length; i++) {
      locks[i] = new ReentrantReadWriteLock(true);
    }
    return locks;
  }

  private ReentrantReadWriteLock.WriteLock getNoteLifecycleWriteLock(String noteId) {
    int hash = noteId == null ? 0 : noteId.hashCode();
    return noteLifecycleLocks[Math.floorMod(hash, noteLifecycleLocks.length)].writeLock();
  }

  private ReentrantReadWriteLock.ReadLock getNoteLifecycleReadLock(String noteId) {
    int hash = noteId == null ? 0 : noteId.hashCode();
    return noteLifecycleLocks[Math.floorMod(hash, noteLifecycleLocks.length)].readLock();
  }

  private ReentrantReadWriteLock getNoteIncarnationLock(String noteId) {
    return noteIncarnationLocks.computeIfAbsent(noteId, ignored -> new ReentrantReadWriteLock(true));
  }

  private void lockAllNoteLifecycles() {
    noteTreeLifecycleLock.writeLock().lock();
  }

  private void unlockAllNoteLifecycles() {
    noteTreeLifecycleLock.writeLock().unlock();
  }


  /**
   * Rebuild the notebook metadata from the NotebookRepo. The new tree is built completely
   * before it replaces the current one, so a concurrent note operation sees either the
   * previous tree or the new one, never a partially rebuilt tree.
   *
   * @throws IOException
   */
  public void reloadNotes() throws IOException {
    lockAllNoteLifecycles();
    try {
      NoteTree previousTree = this.noteTree;
      NoteTree reloadedTree = buildNoteTree();
      synchronized (this) {
        for (Map.Entry<String, String> entry : previousTree.notesInfo.entrySet()) {
          String noteId = entry.getKey();
          Note cachedNote = noteCache.getNote(noteId);
          if (!reloadedTree.notesInfo.containsKey(noteId)) {
            noteCache.removeNote(noteId);
          } else if (cachedNote != null) {
            cachedNote.setPath(reloadedTree.notesInfo.get(noteId));
          }
        }
        this.noteTree = reloadedTree;
      }
    } finally {
      unlockAllNoteLifecycles();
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
    ReentrantReadWriteLock.ReadLock incarnationLock =
        getNoteIncarnationLock(note.getId()).readLock();
    incarnationLock.lock();
    ReentrantReadWriteLock.ReadLock treeLifecycleLock = noteTreeLifecycleLock.readLock();
    treeLifecycleLock.lock();
    try {
      synchronized (this) {
        if (note.isRemoved()
            || (this.noteTree.notesInfo.containsKey(note.getId())
                && !noteCache.isCurrentIncarnation(note))) {
          LOGGER.warn("Try to save note: {} when it is not the current incarnation", note.getId());
        } else {
          addOrUpdateNoteNode(this.noteTree, new NoteInfo(note), false);
          noteCache.putNote(note);
          this.notebookRepo.save(note, subject);
        }
      }
    } finally {
      treeLifecycleLock.unlock();
      incarnationLock.unlock();
    }
  }

  public void replaceNote(Note note, AuthenticationInfo subject) throws IOException {
    ReentrantReadWriteLock.WriteLock incarnationLock =
        getNoteIncarnationLock(note.getId()).writeLock();
    incarnationLock.lock();
    ReentrantReadWriteLock.ReadLock treeLifecycleLock = noteTreeLifecycleLock.readLock();
    treeLifecycleLock.lock();
    ReentrantReadWriteLock.WriteLock lifecycleLock = getNoteLifecycleWriteLock(note.getId());
    lifecycleLock.lock();
    try {
      synchronized (this) {
        if (!this.noteTree.notesInfo.containsKey(note.getId())) {
          throw new IOException("No metadata found for this note: " + note.getId());
        }
        addOrUpdateNoteNode(this.noteTree, new NoteInfo(note), false);
        noteCache.putNote(note);
        this.notebookRepo.save(note, subject);
      }
    } finally {
      lifecycleLock.unlock();
      treeLifecycleLock.unlock();
      incarnationLock.unlock();
    }
  }

  public void addNote(Note note, AuthenticationInfo subject) throws IOException {
    ReentrantReadWriteLock.ReadLock treeLifecycleLock = noteTreeLifecycleLock.readLock();
    treeLifecycleLock.lock();
    ReentrantReadWriteLock.WriteLock lifecycleLock = getNoteLifecycleWriteLock(note.getId());
    lifecycleLock.lock();
    try {
      synchronized (this) {
        addOrUpdateNoteNode(this.noteTree, new NoteInfo(note), true);
        noteCache.putNote(note);
      }
    } finally {
      lifecycleLock.unlock();
      treeLifecycleLock.unlock();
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
    ReentrantReadWriteLock.WriteLock incarnationLock =
        getNoteIncarnationLock(noteId).writeLock();
    incarnationLock.lock();
    ReentrantReadWriteLock.ReadLock treeLifecycleLock = noteTreeLifecycleLock.readLock();
    treeLifecycleLock.lock();
    ReentrantReadWriteLock.WriteLock lifecycleLock = getNoteLifecycleWriteLock(noteId);
    lifecycleLock.lock();
    try {
      synchronized (this) {
        NoteTree tree = this.noteTree;
        String notePath = tree.notesInfo.remove(noteId);
        Folder folder = getOrCreateFolder(tree, getFolderName(notePath));
        folder.removeNote(getNoteName(notePath));
        Note removedNote = noteCache.removeNote(noteId);
        if (removedNote != null) {
          removedNote.setRemoved(true);
        }
        this.notebookRepo.remove(noteId, notePath, subject);
      }
    } finally {
      lifecycleLock.unlock();
      treeLifecycleLock.unlock();
      incarnationLock.unlock();
    }
  }

  public void moveNote(String noteId,
                       String newNotePath,
                       AuthenticationInfo subject) throws IOException {
    if (noteId == null) {
      throw new IOException("No metadata found for this note: " + noteId);
    }

    String notePath;
    ReentrantReadWriteLock.ReadLock treeLifecycleLock = noteTreeLifecycleLock.readLock();
    treeLifecycleLock.lock();
    ReentrantReadWriteLock.WriteLock lifecycleLock = getNoteLifecycleWriteLock(noteId);
    lifecycleLock.lock();
    try {
      synchronized (this) {
        NoteTree tree = this.noteTree;
        if (!isNotePathAvailable(tree, newNotePath)) {
          throw new NotePathAlreadyExistsException("Note '" + newNotePath + "' existed");
        }

        // move the old NoteNode from notePath to newNotePath
        notePath = tree.notesInfo.get(noteId);
        NoteNode noteNode = getNoteNode(tree, notePath);
        noteNode.getParent().removeNote(getNoteName(notePath));
        noteNode.setNotePath(newNotePath);
        String newParent = getFolderName(newNotePath);
        Folder newFolder = getOrCreateFolder(tree, newParent);
        newFolder.addNoteNode(noteNode);

        // update noteInfo mapping
        tree.notesInfo.put(noteId, newNotePath);

        // update notebookrepo
        this.notebookRepo.move(noteId, notePath, newNotePath, subject);

        // Update path of the note. Access the cache directly to avoid the readLock and the
        // disk load that processNote would add while we hold this monitor. The reverse edge
        // via noteCache.putNote() -> LRU eviction is safe: NoteCache only ever tryLock()s.
        if (!StringUtils.equals(notePath, newNotePath)) {
          Note cachedNote = noteCache.getNote(noteId);
          if (cachedNote != null) {
            cachedNote.setPath(newNotePath);
          }
        }
      }
    } finally {
      lifecycleLock.unlock();
      treeLifecycleLock.unlock();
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
          ReentrantReadWriteLock.ReadLock saveLifecycleLock =
              getNoteLifecycleReadLock(noteId);
          ReentrantReadWriteLock.ReadLock saveTreeLifecycleLock =
              noteTreeLifecycleLock.readLock();
          saveTreeLifecycleLock.lock();
          saveLifecycleLock.lock();
          try {
            // Re-read and save the current path while holding the same lifecycle admission
            // that saveNote uses. This keeps concurrent moves out without taking the monitor
            // before the lifecycle lock.
            synchronized (this) {
              String currentPath = this.noteTree.notesInfo.get(noteId);
              if (currentPath != null) {
                note.setPath(currentPath);
                saveNote(note, subject);
              }
            }
          } finally {
            saveLifecycleLock.unlock();
            saveTreeLifecycleLock.unlock();
          }
          return null;
        });
    }
  }

  public void moveFolder(String folderPath,
                         String newFolderPath,
                         AuthenticationInfo subject) throws IOException {
    lockAllNoteLifecycles();
    try {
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
          Note cachedNote = noteCache.getNote(noteInfo.getId());
          if (cachedNote != null) {
            cachedNote.setPath(noteInfo.getPath());
          }
        }
      }
    } finally {
      unlockAllNoteLifecycles();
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
    lockAllNoteLifecycles();
    try {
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
          Note removedNote = this.noteCache.removeNote(noteInfo.getId());
          if (removedNote != null) {
            removedNote.setRemoved(true);
          }
        }

        return noteInfos;
      }
    } finally {
      unlockAllNoteLifecycles();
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
    return processNote(noteId, reload, false, noteProcessor);
  }

  /**
   * Process a note from a callback made while a paragraph job is changing state.
   *
   * <p>The callback is part of the running job's completion path. It may therefore join the
   * current read generation even if a reload is already queued behind that job. Ordinary readers
   * must continue through {@link #processNote(String, boolean, NoteProcessor)} so a queued reload
   * cannot be starved by unrelated traffic.
   */
  <T> T processNoteFromJobCallback(String noteId, Note expectedNote,
                                   NoteProcessor<T> noteProcessor) throws IOException {
    if (expectedNote == null || !expectedNote.getId().equals(noteId)
        || !noteCache.isCurrentIncarnation(expectedNote)) {
      return noteProcessor.process(null);
    }
    return processNote(noteId, false, true,
        note -> noteProcessor.process(note == expectedNote ? note : null));
  }

  private <T> T processNote(String noteId, boolean reload, boolean jobCallback,
                            NoteProcessor<T> noteProcessor) throws IOException {
    NoteTree initialTree = this.noteTree;
    if (initialTree == null || noteId == null || !initialTree.notesInfo.containsKey(noteId)) {
      return noteProcessor.process(null);
    }
    ReentrantReadWriteLock incarnationLock = getNoteIncarnationLock(noteId);
    Lock lock = reload ? incarnationLock.writeLock() : incarnationLock.readLock();
    ReentrantReadWriteLock.ReadLock treeLifecycleLock = null;
    ReentrantReadWriteLock.ReadLock lifecycleLock = null;
    if (jobCallback && incarnationLock.getReadLockCount() > 0
        && !incarnationLock.isWriteLocked()) {
      // ReadLock.tryLock deliberately ignores the fair queue. A blocking paragraph run already
      // holds this incarnation stable, so its scheduler/status callback must be able to join that
      // read generation even when a reload writer is queued behind the run. This exception is
      // deliberately available only to the explicit job-callback entry point; unrelated readers
      // retain the fair lock ordering. If the generation is not already read-locked, preserve
      // normal fair ordering.
      if (!lock.tryLock()) {
        lock.lock();
      }
    } else {
      lock.lock();
    }
    if (reload) {
      treeLifecycleLock = noteTreeLifecycleLock.readLock();
      treeLifecycleLock.lock();
      lifecycleLock = getNoteLifecycleReadLock(noteId);
      lifecycleLock.lock();
    }
    try {
      NoteTree tree = this.noteTree;
      if (tree == null || !tree.notesInfo.containsKey(noteId)) {
        return noteProcessor.process(null);
      }
      String notePath = tree.notesInfo.get(noteId);
      NoteNode noteNode = getNoteNode(tree, notePath);
      return noteNode.loadAndProcessNote(reload, noteProcessor);
    } finally {
      if (lifecycleLock != null) {
        lifecycleLock.unlock();
      }
      if (treeLifecycleLock != null) {
        treeLifecycleLock.unlock();
      }
      lock.unlock();
    }
  }

  /**
   * Process the current incarnation of a note while excluding reload, removal, moves and other
   * lifecycle-sensitive mutations of the same note.
   */
  public <T> T processNoteExclusive(String noteId, NoteProcessor<T> noteProcessor)
      throws IOException {
    NoteTree initialTree = this.noteTree;
    if (initialTree == null || noteId == null || !initialTree.notesInfo.containsKey(noteId)) {
      return noteProcessor.process(null);
    }
    ReentrantReadWriteLock.WriteLock incarnationLock =
        getNoteIncarnationLock(noteId).writeLock();
    incarnationLock.lock();
    ReentrantReadWriteLock.ReadLock treeLifecycleLock = noteTreeLifecycleLock.readLock();
    treeLifecycleLock.lock();
    ReentrantReadWriteLock.WriteLock lifecycleLock = getNoteLifecycleWriteLock(noteId);
    lifecycleLock.lock();
    try {
      NoteTree tree = this.noteTree;
      if (tree == null || noteId == null || !tree.notesInfo.containsKey(noteId)) {
        return noteProcessor.process(null);
      }
      String notePath = tree.notesInfo.get(noteId);
      NoteNode noteNode = getNoteNode(tree, notePath);
      return noteNode.loadAndProcessNoteExclusive(noteProcessor);
    } finally {
      lifecycleLock.unlock();
      treeLifecycleLock.unlock();
      incarnationLock.unlock();
    }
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
      // load note
      Note note;
      synchronized (this) {
        note = noteCache.getNote(noteInfo.getId());
        if (note == null || reload) {
          Note previousNote = note;
          note = notebookRepo.get(noteInfo.getId(), noteInfo.getPath(), AuthenticationInfo.ANONYMOUS);
          if (parent.toString().equals("/")) {
            note.setPath("/" + note.getName());
          } else {
            note.setPath(parent.toString() + "/" + note.getName());
          }
          note.setCronSupported(zConf);
          if (previousNote != null && previousNote != note) {
            previousNote.setRemoved(true);
          }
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

    public synchronized <T> T loadAndProcessNoteExclusive(NoteProcessor<T> noteProcessor)
        throws IOException {
      Note note = noteCache.getNote(noteInfo.getId());
      if (note == null) {
        note = notebookRepo.get(noteInfo.getId(), noteInfo.getPath(), AuthenticationInfo.ANONYMOUS);
        if (parent.toString().equals("/")) {
          note.setPath("/" + note.getName());
        } else {
          note.setPath(parent.toString() + "/" + note.getName());
        }
        note.setCronSupported(zConf);
        noteCache.putNote(note);
      }
      note.getLock().writeLock().lock();
      try {
        return noteProcessor.process(note);
      } finally {
        note.getLock().writeLock().unlock();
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
    private final Map<String, WeakReference<Note>> currentIncarnations =
        new ConcurrentHashMap<>();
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
      WeakReference<Note> previousReference =
          currentIncarnations.put(note.getId(), new WeakReference<>(note));
      Note previousNote = previousReference == null ? null : previousReference.get();
      if (previousNote != null && previousNote != note) {
        previousNote.setRemoved(true);
      }
      lruCache.put(note.getId(), note);
    }

    public Note removeNote(String noteId) {
      Note removedNote = lruCache.remove(noteId);
      WeakReference<Note> currentReference = currentIncarnations.remove(noteId);
      Note currentNote = currentReference == null ? null : currentReference.get();
      if (removedNote != null) {
        removedNote.setRemoved(true);
      }
      if (currentNote != null) {
        currentNote.setRemoved(true);
      }
      return removedNote;
    }

    public boolean isCurrentIncarnation(Note note) {
      WeakReference<Note> currentReference = currentIncarnations.get(note.getId());
      return currentReference != null && currentReference.get() == note;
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



}
