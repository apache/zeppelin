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
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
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
  // Guarded by this monitor along with all mutations that can change folder membership.
  private long metadataVersion;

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

  public synchronized FolderSnapshot getFolderSnapshot(String folderPath) throws IOException {
    return new FolderSnapshot(metadataVersion, getNoteInfoRecursively(folderPath));
  }


  /**
   * Rebuild the notebook metadata from the NotebookRepo. The new tree is built completely
   * before it replaces the current one, so a concurrent note operation sees either the
   * previous tree or the new one, never a partially rebuilt tree.
   *
   * @throws IOException
   */
  public synchronized void reloadNotes() throws IOException {
    this.noteTree = buildNoteTree();
    metadataVersion++;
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
    synchronized (this) {
      if (note.isRemoved()) {
        LOGGER.warn("Try to save note: {} when it is removed", note.getId());
      } else {
        String previousPath = this.noteTree.notesInfo.get(note.getId());
        if (previousPath != null) {
          getNoteNode(this.noteTree, previousPath).assertNotRemovalPending();
        }
        if (!Objects.equals(previousPath, note.getPath())) {
          metadataVersion++;
        }
        addOrUpdateNoteNode(this.noteTree, new NoteInfo(note), false);
        noteCache.putNote(note);
        this.notebookRepo.save(note, subject);
      }
    }
  }

  public synchronized void addNote(Note note, AuthenticationInfo subject) throws IOException {
    metadataVersion++;
    addOrUpdateNoteNode(this.noteTree, new NoteInfo(note), true);
    noteCache.putNote(note);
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
      metadataVersion++;
      String notePath = tree.notesInfo.remove(noteId);
      Folder folder = getOrCreateFolder(tree, getFolderName(notePath));
      folder.removeNote(getNoteName(notePath));
      noteCache.removeNote(noteId);
      this.notebookRepo.remove(noteId, notePath, subject);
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

      // move the old NoteNode from notePath to newNotePath
      notePath = tree.notesInfo.get(noteId);
      NoteNode noteNode = getNoteNode(tree, notePath);
      metadataVersion++;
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
              note.setPath(currentPath);
              saveNote(note, subject);
            }
          }
          return null;
        });
    }
  }

  public void moveFolder(String folderPath,
                         String newFolderPath,
                         AuthenticationInfo subject) throws IOException {
    moveFolder(folderPath, newFolderPath, subject, -1);
  }

  public void moveFolder(String folderPath,
                         String newFolderPath,
                         AuthenticationInfo subject,
                         long expectedMetadataVersion) throws IOException {
    synchronized (this) {
      assertMetadataVersion(expectedMetadataVersion);
      NoteTree tree = this.noteTree;
      Folder folder = getFolder(tree, folderPath);
      validateFolderContents(folder);
      validateFolderMove(tree, folder, newFolderPath);
      boolean mergeExistingDestination = containsFolder(newFolderPath);
      metadataVersion++;

      // update notebookrepo
      this.notebookRepo.move(folder.getPath(), newFolderPath, subject);

      // update filesystem tree
      folder.getParent().removeFolder(folder.getName(), subject);
      Folder newFolder = getOrCreateFolder(tree, newFolderPath);
      if (mergeExistingDestination) {
        mergeFolder(folder, newFolder);
      } else {
        newFolder.getParent().addFolder(newFolder.getName(), folder);
      }

      // update notesInfo
      for (NoteInfo noteInfo : folder.getNoteInfoRecursively()) {
        tree.notesInfo.put(noteInfo.getId(), noteInfo.getPath());
        updateCachedNotePath(noteInfo.getId(), noteInfo.getPath());
      }
    }
  }

  private void validateFolderContents(Folder folder) throws IOException {
    if (folder.getParent() == null) {
      throw new IOException("Can not mutate the notebook root");
    }
    Set<String> noteIds = folder.getNoteInfoRecursively().stream()
        .map(NoteInfo::getId)
        .collect(Collectors.toSet());
    notebookRepo.validateFolderContents(folder.getPath(), noteIds);
  }

  private void validateFolderMove(NoteTree tree, Folder folder, String newFolderPath)
      throws IOException {
    String folderPath = folder.getPath();
    if ("/".equals(newFolderPath)
        || folderPath.equals(newFolderPath)
        || newFolderPath.startsWith(folderPath + "/")) {
      throw new IOException("Can not move folder " + folderPath + " to " + newFolderPath);
    }
    if (containsNote(newFolderPath)) {
      throw new NotePathAlreadyExistsException("Path '" + newFolderPath + "' existed");
    }
    Set<String> sourceNoteIds = folder.getNoteInfoRecursively().stream()
        .map(NoteInfo::getId)
        .collect(Collectors.toSet());
    Set<String> destinationPaths = new HashSet<>();
    Map<String, String> occupiedPaths = new LinkedHashMap<>();
    for (Map.Entry<String, String> entry : tree.notesInfo.entrySet()) {
      occupiedPaths.put(entry.getValue(), entry.getKey());
    }
    for (NoteInfo noteInfo : folder.getNoteInfoRecursively()) {
      String suffix = noteInfo.getPath().substring(folderPath.length());
      String destinationPath = "/".equals(newFolderPath)
          ? suffix : newFolderPath + suffix;
      String occupant = occupiedPaths.get(destinationPath);
      if (!destinationPaths.add(destinationPath)
          || (occupant != null && !sourceNoteIds.contains(occupant))) {
        throw new NotePathAlreadyExistsException(
            "Path '" + destinationPath + "' existed");
      }
    }
    notebookRepo.validateFolderMove(folderPath, newFolderPath);
  }

  private void mergeFolder(Folder source, Folder destination) throws IOException {
    for (Map.Entry<String, NoteNode> entry : source.getNotes().entrySet()) {
      NoteNode noteNode = entry.getValue();
      destination.getNotes().put(entry.getKey(), noteNode);
      noteNode.setParent(destination);
      noteNode.updateNotePath();
    }
    for (Map.Entry<String, Folder> entry : source.getFolders().entrySet()) {
      Folder destinationChild = destination.getFolder(entry.getKey());
      if (destinationChild == null) {
        destination.addFolder(entry.getKey(), entry.getValue());
      } else {
        mergeFolder(entry.getValue(), destinationChild);
      }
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
  public synchronized List<NoteInfo> prepareFolderRemoval(
      String folderPath, long expectedMetadataVersion) throws IOException {
    assertMetadataVersion(expectedMetadataVersion);
    Folder folder = getFolder(noteTree, folderPath);
    validateFolderContents(folder);
    List<NoteInfo> snapshot = new ArrayList<>();
    for (NoteInfo noteInfo : folder.getNoteInfoRecursively()) {
      snapshot.add(new NoteInfo(noteInfo.getId(), noteInfo.getPath()));
    }
    return Collections.unmodifiableList(snapshot);
  }

  public synchronized List<NoteInfo> removeFolder(
      String folderPath, AuthenticationInfo subject) throws IOException {
    return removeFolder(folderPath, subject, -1);
  }

  public synchronized List<NoteInfo> removeFolder(
      String folderPath,
      AuthenticationInfo subject,
      long expectedMetadataVersion) throws IOException {
    try (FolderRemovalPreparation preparation =
             beginFolderRemoval(folderPath, expectedMetadataVersion)) {
      return removePreparedFolder(preparation, subject, expectedMetadataVersion);
    }
  }

  synchronized FolderRemovalPreparation beginFolderRemoval(
      String folderPath, long expectedMetadataVersion) throws IOException {
    assertMetadataVersion(expectedMetadataVersion);
    Folder folder = getFolder(noteTree, folderPath);
    validateFolderContents(folder);
    List<NoteInfo> noteInfos = new ArrayList<>(folder.getNoteInfoRecursively());
    List<NoteNode> noteNodes = new ArrayList<>(folder.getNoteNodeRecursively());
    List<NoteNode> fencedNodes = new ArrayList<>();
    try {
      for (NoteNode noteNode : noteNodes) {
        noteNode.beginRemoval();
        fencedNodes.add(noteNode);
      }
      Set<String> noteIds = noteInfos.stream().map(NoteInfo::getId).collect(Collectors.toSet());
      Map<String, Note> cachedNotes = noteCache.snapshot(noteIds);
      return new FolderRemovalPreparation(
          this, folder.getPath(), noteInfos, fencedNodes, cachedNotes);
    } catch (IOException | RuntimeException | Error e) {
      for (NoteNode noteNode : fencedNodes) {
        noteNode.clearRemovalPending();
      }
      throw e;
    }
  }

  Note loadNoteForRemoval(NoteInfo noteInfo) throws IOException {
    Note note = notebookRepo.get(
        noteInfo.getId(), noteInfo.getPath(), AuthenticationInfo.ANONYMOUS);
    note.setPath(noteInfo.getPath());
    note.setCronSupported(zConf);
    return note;
  }

  synchronized List<NoteInfo> removePreparedFolder(
      FolderRemovalPreparation preparation,
      AuthenticationInfo subject,
      long expectedMetadataVersion) throws IOException {
    assertMetadataVersion(expectedMetadataVersion);
    NoteTree tree = this.noteTree;
    Folder folder = getFolder(tree, preparation.getFolderPath());
    validateFolderContents(folder);
    List<NoteInfo> currentNotes = new ArrayList<>(folder.getNoteInfoRecursively());
    if (!preparation.matches(currentNotes)) {
      throw new IOException("Notebook folder changed while preparing removal");
    }

    notebookRepo.remove(folder.getPath(), subject);
    metadataVersion++;

    if (folder == tree.trash) {
      folder.getNotes().clear();
      folder.getFolders().clear();
    } else {
      folder.getParent().removeFolder(folder.getName(), subject);
    }
    for (NoteInfo noteInfo : currentNotes) {
      tree.notesInfo.remove(noteInfo.getId());
      noteCache.removeNote(noteInfo.getId());
    }
    for (Note cachedNote : preparation.cachedNotes.values()) {
      cachedNote.setRemoved(true);
    }
    preparation.complete();
    return currentNotes;
  }

  private synchronized void cancelFolderRemoval(FolderRemovalPreparation preparation) {
    if (preparation.complete) {
      return;
    }
    for (NoteNode noteNode : preparation.fencedNodes) {
      noteNode.clearRemovalPending();
    }
    preparation.complete = true;
  }

  public synchronized void restoreAllFromTrash(
      AuthenticationInfo subject, long expectedMetadataVersion) throws IOException {
    assertMetadataVersion(expectedMetadataVersion);

    NoteTree tree = this.noteTree;
    List<NoteNode> notes = new ArrayList<>(tree.trash.getNoteNodeRecursively());
    Set<String> plannedDestinations = new HashSet<>();
    String trashPrefix = "/" + TRASH_FOLDER;
    Map<NoteNode, String> destinations = new LinkedHashMap<>();

    for (NoteNode noteNode : notes) {
      String destination = restoreDestination(noteNode.getNotePath(), trashPrefix);
      validateRestoreNoteDestination(destination, plannedDestinations);
      destinations.put(noteNode, destination);
    }
    validateFolderContents(tree.trash);
    notebookRepo.validateFolderMove(tree.trash.getPath(), "/");

    // Move each exact note so an existing empty destination parent is a normal merge target.
    // Publish each completed move immediately, so a later repository failure cannot leave
    // storage at the destination while metadata still advertises the trash path.
    boolean changed = false;
    for (NoteNode noteNode : notes) {
      String oldPath = noteNode.getNotePath();
      String newPath = destinations.get(noteNode);
      notebookRepo.move(
          noteNode.getNoteId(), oldPath, newPath, subject);
      if (!changed) {
        metadataVersion++;
        changed = true;
      }
      String noteId = noteNode.getNoteId();
      noteNode.getParent().removeNote(getNoteName(oldPath));
      noteNode.setNotePath(newPath);
      getOrCreateFolder(tree, getFolderName(newPath)).addNoteNode(noteNode);
      tree.notesInfo.put(noteId, newPath);
      updateCachedNotePath(noteId, newPath);
    }
    if (!changed && !tree.trash.getFolders().isEmpty()) {
      metadataVersion++;
    }
    tree.trash.getNotes().clear();
    tree.trash.getFolders().clear();
  }

  private String restoreDestination(String notePath, String trashPrefix) {
    String destination = notePath;
    do {
      destination = destination.substring(trashPrefix.length());
    } while (destination.startsWith(trashPrefix + "/"));
    return destination;
  }

  private void validateRestoreNoteDestination(String destination, Set<String> plannedDestinations)
      throws IOException {
    if (!plannedDestinations.add(destination) || containsNote(destination)) {
      throw new NotePathAlreadyExistsException("Path '" + destination + "' existed");
    }
  }

  private void updateCachedNotePath(String noteId, String path) {
    Note cachedNote = noteCache.getNote(noteId);
    if (cachedNote != null) {
      cachedNote.setPath(path);
    }
  }

  private void assertMetadataVersion(long expectedMetadataVersion) throws IOException {
    if (expectedMetadataVersion >= 0 && metadataVersion != expectedMetadataVersion) {
      throw new IOException("Notebook metadata changed while authorizing the folder operation");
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
    // Read the tree once, so that the mapping lookup below and the tree traversal that
    // follows it are both resolved against the same generation of the metadata.
    NoteTree tree = this.noteTree;
    if (tree == null || noteId == null || !tree.notesInfo.containsKey(noteId)) {
      return noteProcessor.process(null);
    }
    String notePath = tree.notesInfo.get(noteId);
    NoteNode noteNode = getNoteNode(tree, notePath);
    return noteNode.loadAndProcessNote(reload, noteProcessor);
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
  public synchronized Folder getOrCreateFolder(String folderName) {
    boolean existed = containsFolder(folderName);
    if (!existed) {
      metadataVersion++;
    }
    Folder folder = getOrCreateFolder(this.noteTree, folderName);
    return folder;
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

  public static final class FolderSnapshot {
    private final long version;
    private final List<NoteInfo> notes;

    private FolderSnapshot(long version, List<NoteInfo> notes) {
      this.version = version;
      this.notes = Collections.unmodifiableList(notes);
    }

    public long getVersion() {
      return version;
    }

    public List<NoteInfo> getNotes() {
      return notes;
    }
  }

  static final class FolderRemovalPreparation implements AutoCloseable {
    private final NoteManager manager;
    private final String folderPath;
    private final List<NoteInfo> noteInfos;
    private final List<NoteNode> fencedNodes;
    private final Map<String, Note> cachedNotes;
    private boolean complete;

    private FolderRemovalPreparation(
        NoteManager manager,
        String folderPath,
        List<NoteInfo> noteInfos,
        List<NoteNode> fencedNodes,
        Map<String, Note> cachedNotes) {
      this.manager = manager;
      this.folderPath = folderPath;
      this.noteInfos = Collections.unmodifiableList(noteInfos);
      this.fencedNodes = fencedNodes;
      this.cachedNotes = cachedNotes;
    }

    String getFolderPath() {
      return folderPath;
    }

    List<NoteInfo> getNoteInfos() {
      return noteInfos;
    }

    Note getCachedNote(String noteId) {
      return cachedNotes.get(noteId);
    }

    Note takeCachedNote(String noteId) {
      return cachedNotes.remove(noteId);
    }

    boolean matches(List<NoteInfo> currentNotes) {
      Map<String, String> expected = noteInfos.stream()
          .collect(Collectors.toMap(NoteInfo::getId, NoteInfo::getPath));
      Map<String, String> current = currentNotes.stream()
          .collect(Collectors.toMap(NoteInfo::getId, NoteInfo::getPath));
      return expected.equals(current);
    }

    void complete() {
      complete = true;
    }

    @Override
    public void close() {
      manager.cancelFolderRemoval(this);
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
    private boolean removalPending;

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
        if (removalPending) {
          throw new IOException("Note is being removed: " + noteInfo.getId());
        }
        note = noteCache.getNote(noteInfo.getId());
        if (note == null || reload) {
          note = notebookRepo.get(noteInfo.getId(), noteInfo.getPath(), AuthenticationInfo.ANONYMOUS);
          if (parent.toString().equals("/")) {
            note.setPath("/" + note.getName());
          } else {
            note.setPath(parent.toString() + "/" + note.getName());
          }
          note.setCronSupported(zConf);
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

    private synchronized void beginRemoval() throws IOException {
      if (removalPending) {
        throw new IOException("Note removal is already in progress: " + noteInfo.getId());
      }
      removalPending = true;
    }

    private synchronized void assertNotRemovalPending() throws IOException {
      if (removalPending) {
        throw new IOException("Note is being removed: " + noteInfo.getId());
      }
    }

    private synchronized void clearRemovalPending() {
      removalPending = false;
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

    public Map<String, Note> snapshot(Set<String> noteIds) throws IOException {
      Map<String, Note> snapshot = new HashMap<>();
      synchronized (lruCache) {
        for (Map.Entry<String, Note> entry : lruCache.entrySet()) {
          if (noteIds.contains(entry.getKey())) {
            if (snapshot.size() >= threshold) {
              throw new IOException(
                  "Too many in-use notes to remove the folder within the cache limit");
            }
            snapshot.put(entry.getKey(), entry.getValue());
          }
        }
      }
      return snapshot;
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
