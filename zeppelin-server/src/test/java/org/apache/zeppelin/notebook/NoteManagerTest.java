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

import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.notebook.exception.NotePathAlreadyExistsException;
import org.apache.zeppelin.notebook.repo.InMemoryNotebookRepo;
import org.apache.zeppelin.notebook.repo.NotebookRepo;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NoteManagerTest {
  private NoteManager noteManager;
  private ZeppelinConfiguration zConf;
  private NoteParser noteParser;


  @BeforeEach
  public void setUp() throws IOException {
    zConf = ZeppelinConfiguration.load();
    this.noteManager = new NoteManager(new InMemoryNotebookRepo(), zConf);
    this.noteParser = new GsonNoteParser(zConf);
  }

  @Test
  void testNoteOperations() throws IOException {
    assertEquals(0, this.noteManager.getNotesInfo().size());

    Note note1 = createNote("/prod/my_note1");
    Note note2 = createNote("/dev/project_2/my_note2");
    Note note3 = createNote("/dev/project_3/my_note3");

    // add note
    this.noteManager.saveNote(note1);
    this.noteManager.saveNote(note2);
    this.noteManager.saveNote(note3);

    // list notes
    assertEquals(3, this.noteManager.getNotesInfo().size());
    assertEquals(note1, this.noteManager.processNote(note1.getId(), n -> n));
    assertEquals(note2, this.noteManager.processNote(note2.getId(), n -> n));
    assertEquals(note3, this.noteManager.processNote(note3.getId(), n -> n));

    // move note
    this.noteManager.moveNote(note1.getId(), "/dev/project_1/my_note1",
            AuthenticationInfo.ANONYMOUS);
    assertEquals(3, this.noteManager.getNotesInfo().size());
    assertEquals("/dev/project_1/my_note1",
            this.noteManager.processNote(note1.getId(), n -> n).getPath());

    // move folder
    this.noteManager.moveFolder("/dev", "/staging", AuthenticationInfo.ANONYMOUS);
    Map<String, String> notesInfo = this.noteManager.getNotesInfo();
    assertEquals(3, notesInfo.size());
    assertEquals("/staging/project_1/my_note1", notesInfo.get(note1.getId()));
    assertEquals("/staging/project_2/my_note2", notesInfo.get(note2.getId()));
    assertEquals("/staging/project_3/my_note3", notesInfo.get(note3.getId()));

    this.noteManager.removeNote(note1.getId(), AuthenticationInfo.ANONYMOUS);
    assertEquals(2, this.noteManager.getNotesInfo().size());

    // remove folder
    this.noteManager.removeFolder("/staging", AuthenticationInfo.ANONYMOUS);
    notesInfo = this.noteManager.getNotesInfo();
    assertEquals(0, notesInfo.size());
  }

  @Test
  void testAddNoteRejectsDuplicatePath() throws IOException {

    assertThrows(NotePathAlreadyExistsException.class,
            () -> {
              Note note1 = createNote("/prod/note");
              Note note2 = createNote("/prod/note");

              noteManager.addNote(note1, AuthenticationInfo.ANONYMOUS);
              noteManager.addNote(note2, AuthenticationInfo.ANONYMOUS);
            },
            "Note '/prod/note' existed");
  }

  @Test
  void testMoveNoteRejectsDuplicatePath() throws IOException {
    assertThrows(NotePathAlreadyExistsException.class,
            () -> {
              Note note1 = createNote("/prod/note-1");
              Note note2 = createNote("/prod/note-2");

              noteManager.addNote(note1, AuthenticationInfo.ANONYMOUS);
              noteManager.addNote(note2, AuthenticationInfo.ANONYMOUS);

              noteManager.moveNote(note2.getId(), "/prod/note-1", AuthenticationInfo.ANONYMOUS);
            },
            "Note '/prod/note-1' existed");
  }

  private Note createNote(String notePath) {
    return new Note(notePath, "test", null, null, null, null, null, zConf, noteParser);
  }

  @Test
  void testLruCache() throws IOException {

    int cacheThreshold = zConf.getNoteCacheThreshold();

    // fill cache
    for (int i = 0; i < cacheThreshold; ++i) {
      Note note = createNote("/prod/note" + i);
      noteManager.addNote(note, AuthenticationInfo.ANONYMOUS);
    }
    assertEquals(cacheThreshold, noteManager.getCacheSize());

    // add cache + 1
    Note noteNew = createNote("/prod/notenew");
    noteManager.addNote(noteNew, AuthenticationInfo.ANONYMOUS);
    // check for first eviction
    assertEquals(cacheThreshold, noteManager.getCacheSize());

    // add notes with read flag
    for (int i = 0; i < cacheThreshold; ++i) {
      Note note = createNote("/prod/noteDirty" + i);
      note.getLock().readLock().lock();
      noteManager.addNote(note, AuthenticationInfo.ANONYMOUS);
    }
    assertEquals(cacheThreshold, noteManager.getCacheSize());

    // add cache + 1 with read flag
    Note noteNew2 = createNote("/prod/notenew2");
    noteNew2.getLock().readLock().lock();
    noteManager.addNote(noteNew2, AuthenticationInfo.ANONYMOUS);

    // since all notes in the cache are with a read lock, the cache grows
    assertEquals(cacheThreshold + 1, noteManager.getCacheSize());

    assertTrue(noteManager.containsNote(noteNew2.getPath()));
    noteManager.removeNote(noteNew2.getId(), AuthenticationInfo.ANONYMOUS);
    assertFalse(noteManager.containsNote(noteNew2.getPath()));
    assertEquals(cacheThreshold, noteManager.getCacheSize());

    // add cache + 1 without read flag
    Note noteNew3 = createNote("/prod/notenew3");
    noteManager.addNote(noteNew3, AuthenticationInfo.ANONYMOUS);

    // since all dirty notes in the cache are with a read flag, the cache removes noteNew3, because it has no read flag
    assertEquals(cacheThreshold, noteManager.getCacheSize());
    assertTrue(noteManager.containsNote(noteNew3.getPath()));
  }

  @Test
  void testRemoveFolderEvictsNoteCache() throws IOException {
    // add 2 notes under the same folder
    Note note1 = createNote("/folder1/note1");
    Note note2 = createNote("/folder1/note2");
    noteManager.addNote(note1, AuthenticationInfo.ANONYMOUS);
    noteManager.addNote(note2, AuthenticationInfo.ANONYMOUS);
    assertEquals(2, noteManager.getCacheSize());

    // remove folder should evict its notes from the cache as well
    noteManager.removeFolder("/folder1", AuthenticationInfo.ANONYMOUS);
    assertEquals(0, noteManager.getCacheSize());
  }

  @Test
  void testConcurrentOperation() throws Exception {
    int threshold = 10, noteNum = 150;
    Map<Integer, String> notes = new ConcurrentHashMap<>();
    ExecutorService threadPool = Executors.newFixedThreadPool(threshold);
    // Save note concurrently
    ConcurrentTask saveNote = new ConcurrentTaskSaveNote(threadPool, noteNum, notes, "/prod/note%s");
    saveNote.exec();
    // Move note concurrently
    ConcurrentTask moveNote = new ConcurrentTaskMoveNote(threadPool, noteNum, notes, "/dev/project_%s/my_note%s");
    moveNote.exec();
    // Move folder concurrently
    ConcurrentTask moveFolder = new ConcurrentTaskMoveFolder(threadPool, noteNum, notes, "/staging/note_%s/my_note%s");
    moveFolder.exec();
    // Remove note concurrently
    ConcurrentTask removeNote = new ConcurrentTaskRemoveNote(threadPool, noteNum, notes, null);
    removeNote.exec();
    threadPool.shutdown();
  }

  @Test
  void testConcurrentReloadAndProcessNote() throws Exception {
    int noteNum = 50, readerNum = 4, reloadRounds = 30;
    Map<Integer, String> notes = new ConcurrentHashMap<>();
    for (int i = 0; i < noteNum; i++) {
      Note note = createNote(String.format("/prod/note_%s", i));
      noteManager.saveNote(note);
      notes.put(i, note.getId());
    }

    List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
    AtomicBoolean reloading = new AtomicBoolean(true);
    ExecutorService threadPool = Executors.newFixedThreadPool(readerNum + 1);
    CountDownLatch done = new CountDownLatch(readerNum + 1);

    // Reload the whole note tree repeatedly while other threads read the notes
    threadPool.execute(() -> {
      try {
        for (int i = 0; i < reloadRounds; i++) {
          noteManager.reloadNotes();
        }
      } catch (Throwable t) {
        failures.add(t);
      } finally {
        reloading.set(false);
        done.countDown();
      }
    });

    for (int i = 0; i < readerNum; i++) {
      threadPool.execute(() -> {
        try {
          while (reloading.get()) {
            for (String noteId : notes.values()) {
              assertNotNull(noteManager.processNote(noteId, note -> note),
                  "processNote() found no note for an existing noteId during reload");
            }
          }
        } catch (Throwable t) {
          failures.add(t);
        } finally {
          done.countDown();
        }
      });
    }

    assertTrue(done.await(60, TimeUnit.SECONDS), "Concurrent reload did not finish in time");
    threadPool.shutdown();
    if (!failures.isEmpty()) {
      throw new AssertionError(failures.size()
          + " note operation(s) failed while the note tree was being reloaded", failures.get(0));
    }
  }

  @Test
  void testReloadWaitsForAdmittedCallbackSave() throws Exception {
    NotebookRepo repo = mock(NotebookRepo.class);
    Note stored = createNote("/folder/note");
    AtomicReference<Note> repositoryNote = new AtomicReference<>(stored);
    AtomicInteger listCalls = new AtomicInteger();
    CountDownLatch reloadSnapshotBuilt = new CountDownLatch(1);
    when(repo.list(AuthenticationInfo.ANONYMOUS)).thenAnswer(invocation -> {
      if (listCalls.incrementAndGet() == 2) {
        reloadSnapshotBuilt.countDown();
      }
      Note current = repositoryNote.get();
      return Collections.singletonMap(current.getId(), new NoteInfo(current));
    });
    when(repo.get(eq(stored.getId()), eq(stored.getPath()), any(AuthenticationInfo.class)))
        .thenAnswer(invocation -> repositoryNote.get());
    doAnswer(invocation -> {
      repositoryNote.set(invocation.getArgument(0));
      return null;
    }).when(repo).save(any(Note.class), any(AuthenticationInfo.class));
    NoteManager manager = new NoteManager(repo, zConf);
    CountDownLatch callbackStarted = new CountDownLatch(1);
    CountDownLatch allowCallbackSave = new CountDownLatch(1);
    CountDownLatch reloadFinished = new CountDownLatch(1);
    AtomicReference<Throwable> callbackFailure = new AtomicReference<>();
    AtomicReference<Throwable> reloadFailure = new AtomicReference<>();
    Thread callback = new Thread(() -> {
      try {
        manager.processNote(stored.getId(), note -> {
          callbackStarted.countDown();
          try {
            if (!allowCallbackSave.await(30, TimeUnit.SECONDS)) {
              throw new IOException("Timed out waiting to save from callback");
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting to save from callback", e);
          }
          note.getConfig().put("result", "saved");
          manager.saveExistingNote(note, AuthenticationInfo.ANONYMOUS);
          return null;
        });
      } catch (Throwable t) {
        callbackFailure.set(t);
      }
    }, "saving-note-callback");
    Thread reloader = new Thread(() -> {
      try {
        manager.reloadNotes();
      } catch (Throwable t) {
        reloadFailure.set(t);
      } finally {
        reloadFinished.countDown();
      }
    }, "metadata-reloader");

    callback.start();
    assertTrue(callbackStarted.await(30, TimeUnit.SECONDS));
    reloader.start();
    try {
      assertTrue(reloadSnapshotBuilt.await(30, TimeUnit.SECONDS));
      assertFalse(reloadFinished.await(200, TimeUnit.MILLISECONDS));
    } finally {
      allowCallbackSave.countDown();
      callback.join(30_000L);
      reloader.join(30_000L);
    }

    assertFalse(callback.isAlive());
    assertFalse(reloader.isAlive());
    assertNull(callbackFailure.get());
    assertNull(reloadFailure.get());
    assertEquals("saved",
        manager.processNote(stored.getId(), note -> note.getConfig().get("result")));
    verify(repo).save(any(Note.class), eq(AuthenticationInfo.ANONYMOUS));
  }

  @Test
  void testReloadRetiresUnsavedIncarnationBeforeStrictSave() throws IOException {
    NotebookRepo repo = mock(NotebookRepo.class);
    when(repo.list(AuthenticationInfo.ANONYMOUS)).thenReturn(Collections.emptyMap());
    NoteManager manager = new NoteManager(repo, zConf);
    Note unsaved = createNote("/pending/note");

    manager.addNote(unsaved, AuthenticationInfo.ANONYMOUS);
    manager.reloadNotes();

    assertThrows(NoteManager.StaleNoteException.class,
        () -> manager.saveExistingNote(unsaved, AuthenticationInfo.ANONYMOUS));
    assertTrue(unsaved.isRemoved());
    assertFalse(manager.getNotesInfo().containsKey(unsaved.getId()));
    verify(repo, never()).save(any(Note.class), any(AuthenticationInfo.class));
  }

  @Test
  void testForceReloadReplacesIncarnationAndRejectsRetainedObject() throws IOException {
    InMemoryNotebookRepo repo = new InMemoryNotebookRepo();
    repo.init(zConf, noteParser);
    Note retained = createNote("/folder/note");
    repo.save(retained, AuthenticationInfo.ANONYMOUS);
    NoteManager manager = new NoteManager(repo, zConf);

    assertTrue(manager.processNote(retained.getId(), note -> note) == retained);
    Note current = manager.processNote(retained.getId(), true, note -> note);

    assertTrue(current != retained);
    assertTrue(retained.isRemoved());
    assertThrows(NoteManager.StaleNoteException.class,
        () -> manager.saveExistingNote(retained, AuthenticationInfo.ANONYMOUS));
    current.getConfig().put("version", "fresh");
    manager.saveExistingNote(current, AuthenticationInfo.ANONYMOUS);
    assertTrue(repo.get(current.getId(), current.getPath(), AuthenticationInfo.ANONYMOUS)
        == current);
    assertEquals("fresh", current.getConfig().get("version"));
  }

  @Test
  void testDetachedRevisionCannotResurrectRemovedNote() throws IOException {
    NotebookRepo repo = mock(NotebookRepo.class);
    Note stored = createNote("/folder/note");
    Note detachedRevision = noteParser.fromJson(stored.getId(), stored.toJson());
    when(repo.list(AuthenticationInfo.ANONYMOUS)).thenReturn(
        Collections.singletonMap(stored.getId(), new NoteInfo(stored)));
    when(repo.get(eq(stored.getId()), eq(stored.getPath()), any(AuthenticationInfo.class)))
        .thenReturn(stored);
    NoteManager manager = new NoteManager(repo, zConf);
    assertNotNull(manager.processNote(stored.getId(), note -> note));

    manager.removeNote(stored.getId(), AuthenticationInfo.ANONYMOUS);

    assertThrows(NoteManager.StaleNoteException.class,
        () -> manager.saveRevisionNote(
            detachedRevision, stored.getPath(), AuthenticationInfo.ANONYMOUS));
    assertTrue(detachedRevision.isRemoved());
    assertFalse(manager.getNotesInfo().containsKey(stored.getId()));
    verify(repo, never()).save(any(Note.class), any(AuthenticationInfo.class));
  }

  @Test
  void testMetadataReloadReplacesSameIdAndPathIncarnation() throws IOException {
    NotebookRepo repo = mock(NotebookRepo.class);
    Note retained = createNote("/folder/note");
    retained.getConfig().put("version", "retained");
    Note replacement = noteParser.fromJson(retained.getId(), retained.toJson());
    replacement.getConfig().put("version", "replacement");
    when(repo.list(AuthenticationInfo.ANONYMOUS)).thenReturn(
        Collections.singletonMap(retained.getId(), new NoteInfo(retained)));
    when(repo.get(eq(retained.getId()), eq(retained.getPath()), any(AuthenticationInfo.class)))
        .thenReturn(retained, replacement);
    NoteManager manager = new NoteManager(repo, zConf);

    assertTrue(manager.processNote(retained.getId(), note -> note) == retained);
    manager.reloadNotes();

    assertThrows(NoteManager.StaleNoteException.class,
        () -> manager.saveExistingNote(retained, AuthenticationInfo.ANONYMOUS));
    Note current = manager.processNote(retained.getId(), note -> note);
    assertTrue(current == replacement);
    assertEquals("replacement", current.getConfig().get("version"));
    manager.saveExistingNote(current, AuthenticationInfo.ANONYMOUS);
    verify(repo).save(replacement, AuthenticationInfo.ANONYMOUS);
  }

  @Test
  void testReloadPreventsOldRepositoryCandidatePublication() throws Exception {
    NotebookRepo repo = mock(NotebookRepo.class);
    Note oldNote = createNote("/folder/note");
    oldNote.getConfig().put("version", "old");
    Note newNote = noteParser.fromJson(oldNote.getId(), oldNote.toJson());
    newNote.getConfig().put("version", "new");
    when(repo.list(AuthenticationInfo.ANONYMOUS)).thenReturn(
        Collections.singletonMap(oldNote.getId(), new NoteInfo(oldNote)));
    CountDownLatch oldRead = new CountDownLatch(1);
    CountDownLatch releaseOldRead = new CountDownLatch(1);
    AtomicInteger reads = new AtomicInteger();
    when(repo.get(eq(oldNote.getId()), eq(oldNote.getPath()), any(AuthenticationInfo.class)))
        .thenAnswer(invocation -> {
          if (reads.incrementAndGet() == 1) {
            oldRead.countDown();
            if (!releaseOldRead.await(30, TimeUnit.SECONDS)) {
              throw new IOException("Timed out waiting to release old repository read");
            }
            return oldNote;
          }
          return newNote;
        });
    NoteManager manager = new NoteManager(repo, zConf);
    AtomicReference<Note> result = new AtomicReference<>();
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread reader = new Thread(() -> {
      try {
        result.set(manager.processNote(oldNote.getId(), note -> note));
      } catch (Throwable t) {
        failure.set(t);
      }
    }, "old-note-reader");

    reader.start();
    try {
      assertTrue(oldRead.await(30, TimeUnit.SECONDS));
      manager.reloadNotes();
    } finally {
      releaseOldRead.countDown();
      reader.join(30_000L);
    }

    assertFalse(reader.isAlive());
    assertNull(failure.get());
    assertTrue(result.get() == newNote);
    assertEquals("new", result.get().getConfig().get("version"));
    assertTrue(manager.processNote(oldNote.getId(), note -> note) == newNote);
  }

  @Test
  void testOrdinarySaveInvalidatesOlderForceReloadCandidate() throws Exception {
    NotebookRepo repo = mock(NotebookRepo.class);
    Note current = createNote("/folder/note");
    current.getConfig().put("version", "old");
    Note oldCandidate = noteParser.fromJson(current.getId(), current.toJson());
    AtomicReference<Note> savedCandidate = new AtomicReference<>();
    when(repo.list(AuthenticationInfo.ANONYMOUS)).thenReturn(
        Collections.singletonMap(current.getId(), new NoteInfo(current)));
    CountDownLatch oldRead = new CountDownLatch(1);
    CountDownLatch releaseOldRead = new CountDownLatch(1);
    AtomicInteger reads = new AtomicInteger();
    when(repo.get(eq(current.getId()), eq(current.getPath()), any(AuthenticationInfo.class)))
        .thenAnswer(invocation -> {
          int read = reads.incrementAndGet();
          if (read == 1) {
            return current;
          }
          if (read == 2) {
            oldRead.countDown();
            if (!releaseOldRead.await(30, TimeUnit.SECONDS)) {
              throw new IOException("Timed out waiting to release force reload");
            }
            return oldCandidate;
          }
          return savedCandidate.get();
        });
    doAnswer(invocation -> {
      Note saved = invocation.getArgument(0);
      savedCandidate.set(noteParser.fromJson(saved.getId(), saved.toJson()));
      return null;
    }).when(repo).save(any(Note.class), any(AuthenticationInfo.class));
    NoteManager manager = new NoteManager(repo, zConf);
    assertTrue(manager.processNote(current.getId(), note -> note) == current);
    AtomicReference<Note> reloaded = new AtomicReference<>();
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread forceReload = new Thread(() -> {
      try {
        reloaded.set(manager.processNote(current.getId(), true, note -> note));
      } catch (Throwable t) {
        failure.set(t);
      }
    }, "force-reload-reader");

    forceReload.start();
    try {
      assertTrue(oldRead.await(30, TimeUnit.SECONDS));
      current.getConfig().put("version", "new");
      manager.saveExistingNote(current, AuthenticationInfo.ANONYMOUS);
    } finally {
      releaseOldRead.countDown();
      forceReload.join(30_000L);
    }

    assertFalse(forceReload.isAlive());
    assertNull(failure.get());
    assertEquals("new", reloaded.get().getConfig().get("version"));
    assertTrue(reloaded.get() != oldCandidate);
  }

  @Test
  void testConcurrentAddNoteAndMoveNoteOnSamePath() throws Exception {
    int rounds = 100, adders = 4;
    for (int r = 0; r < rounds; r++) {
      String targetPath = "/dst_" + r + "/note";
      Note moving = createNote("/src_" + r + "/note");
      noteManager.saveNote(moving);

      List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
      AtomicInteger winners = new AtomicInteger();
      List<Runnable> tasks = new ArrayList<>();
      for (int i = 0; i < adders; i++) {
        Note added = createNote(targetPath);
        tasks.add(() -> {
          try {
            noteManager.addNote(added, AuthenticationInfo.ANONYMOUS);
            winners.incrementAndGet();
          } catch (NotePathAlreadyExistsException e) {
            // expected for every loser
          } catch (Throwable t) {
            failures.add(t);
          }
        });
      }
      tasks.add(() -> {
        try {
          noteManager.moveNote(moving.getId(), targetPath, AuthenticationInfo.ANONYMOUS);
          winners.incrementAndGet();
        } catch (NotePathAlreadyExistsException e) {
          // expected when an addNote won
        } catch (Throwable t) {
          failures.add(t);
        }
      });
      runConcurrently(tasks);

      assertTrue(failures.isEmpty(), () -> "Unexpected failures: " + failures);
      assertEquals(1, winners.get(), "exactly one operation may claim " + targetPath);
      assertEquals(1, noteManager.getNotesInfo().values().stream()
          .filter(targetPath::equals).count(), "notesInfo must map one note to " + targetPath);
    }
  }

  @Test
  void testConcurrentRemoveFolderAndMoveNote() throws Exception {
    int rounds = 100;
    for (int r = 0; r < rounds; r++) {
      String folder = "/folder_" + r;
      Note inFolder = createNote(folder + "/in_folder");
      Note moving = createNote("/src_" + r + "/moving");
      noteManager.saveNote(inFolder);
      noteManager.saveNote(moving);

      List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
      List<Runnable> tasks = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        tasks.add(() -> {
          try {
            noteManager.removeFolder(folder, AuthenticationInfo.ANONYMOUS);
          } catch (IOException e) {
            // the folder was already removed by the other removeFolder call
          } catch (Throwable t) {
            failures.add(t);
          }
        });
      }
      tasks.add(() -> {
        try {
          noteManager.moveNote(moving.getId(), folder + "/moving", AuthenticationInfo.ANONYMOUS);
        } catch (Throwable t) {
          failures.add(t);
        }
      });
      runConcurrently(tasks);

      assertTrue(failures.isEmpty(), () -> "Unexpected failures: " + failures);
      assertFalse(noteManager.getNotesInfo().containsKey(inFolder.getId()));
      // every remaining mapping entry must still resolve to a note in the tree
      for (String noteId : noteManager.getNotesInfo().keySet()) {
        assertNotNull(noteManager.processNote(noteId, note -> note),
            "notesInfo entry " + noteId + " no longer resolves to a note");
      }
    }
  }

  private void runConcurrently(List<Runnable> tasks) throws Exception {
    CyclicBarrier start = new CyclicBarrier(tasks.size());
    ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
    try {
      List<Future<?>> futures = new ArrayList<>();
      for (Runnable task : tasks) {
        futures.add(pool.submit(() -> {
          start.await();
          task.run();
          return null;
        }));
      }
      for (Future<?> future : futures) {
        future.get(30, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }
  }

  abstract class ConcurrentTask {
    private ExecutorService threadPool;
    private int noteNum;
    private Map<Integer, String> notes;
    private String pathPattern;

    public ConcurrentTask(ExecutorService threadPool, int noteNum, Map<Integer, String> notes, String pathPattern) {
      this.threadPool = threadPool;
      this.noteNum = noteNum;
      this.notes = notes;
      this.pathPattern = pathPattern;
    }

    public abstract void run(int index) throws IOException;

    public void exec() throws Exception {
      // Simulate concurrent operation
      CountDownLatch latch = new CountDownLatch(noteNum);
      for (int i = 0; i < noteNum; i++) {
        int index = i;
        threadPool.execute(() -> {
          try {
            this.run(index);
            latch.countDown();
          } catch (IOException e) {
            e.printStackTrace();
          }
        });
      }
      // wait till all tasks are completed with 5 seconds as timeout threshold
      assertTrue(latch.await(5, TimeUnit.SECONDS));
      this.checkPathByPattern();
    }

    private void checkPathByPattern() throws IOException {
      assertEquals(this.notes.size(), noteManager.getNotesInfo().size());
      if (notes.isEmpty()) return;
      for (Integer key : this.notes.keySet()) {
        String expectPath = String.format(this.pathPattern, key, key);
        assertEquals(expectPath, noteManager.processNote(notes.get(key), n -> n).getPath());
      }
    }
  }

  class ConcurrentTaskSaveNote extends ConcurrentTask {
    public ConcurrentTaskSaveNote(ExecutorService threadPool, int noteNum, Map<Integer, String> notes, String pathPattern) {
      super(threadPool, noteNum, notes, pathPattern);
    }

    @Override
    public void run(int index) throws IOException {
      String tarPath = String.format(super.pathPattern, index, index);
      Note note = createNote(tarPath);
      noteManager.saveNote(note);
      super.notes.put(index, note.getId());
    }
  }

  class ConcurrentTaskMoveNote extends ConcurrentTask {
    public ConcurrentTaskMoveNote(ExecutorService threadPool, int noteNum, Map<Integer, String> notes, String pathPattern) {
      super(threadPool, noteNum, notes, pathPattern);
    }

    @Override
    public void run(int index) throws IOException {
      String tarPath = String.format(super.pathPattern, index, index);
      noteManager.moveNote(super.notes.get(index), tarPath, AuthenticationInfo.ANONYMOUS);
    }
  }

  class ConcurrentTaskMoveFolder extends ConcurrentTask {
    public ConcurrentTaskMoveFolder(ExecutorService threadPool, int noteNum, Map<Integer, String> notes, String pathPattern) {
      super(threadPool, noteNum, notes, pathPattern);
    }

    @Override
    public void run(int index) throws IOException {
      String curPath = "/dev/project_" + index, tarPath = "/staging/note_" + index;
      noteManager.moveFolder(curPath, tarPath, AuthenticationInfo.ANONYMOUS);
    }
  }

  class ConcurrentTaskRemoveNote extends ConcurrentTask {
    public ConcurrentTaskRemoveNote(ExecutorService threadPool, int noteNum, Map<Integer, String> notes, String pathPattern) {
      super(threadPool, noteNum, notes, pathPattern);
    }

    @Override
    public void run(int index) throws IOException {
      noteManager.removeNote(super.notes.get(index), AuthenticationInfo.ANONYMOUS);
      super.notes.remove(index);
    }
  }
}
