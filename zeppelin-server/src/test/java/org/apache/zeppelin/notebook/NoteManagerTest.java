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
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
  void exclusiveProcessingHoldsTheNoteIncarnationAcrossReload() throws Exception {
    Note note = createNote("/prod/exclusive");
    noteManager.saveNote(note);
    CountDownLatch mutationEntered = new CountDownLatch(1);
    CountDownLatch releaseMutation = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> mutation = executor.submit(() -> noteManager.processNoteExclusive(note.getId(), n -> {
        mutationEntered.countDown();
        try {
          assertTrue(releaseMutation.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException(e);
        }
        return null;
      }));
      assertTrue(mutationEntered.await(5, TimeUnit.SECONDS));
      Future<?> reload = executor.submit(() -> {
        noteManager.reloadNotes();
        return null;
      });

      assertThrows(TimeoutException.class, () -> reload.get(100, TimeUnit.MILLISECONDS));
      releaseMutation.countDown();
      mutation.get(5, TimeUnit.SECONDS);
      reload.get(5, TimeUnit.SECONDS);
    } finally {
      releaseMutation.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void onlyJobCallbacksCanJoinAReadGenerationAheadOfQueuedReload() throws Exception {
    Note note = createNote("/prod/callback-fairness");
    noteManager.saveNote(note);
    CountDownLatch initialReadEntered = new CountDownLatch(1);
    CountDownLatch releaseInitialRead = new CountDownLatch(1);
    AtomicReference<Thread> reloadThread = new AtomicReference<>();
    List<String> completionOrder = Collections.synchronizedList(new ArrayList<>());
    ExecutorService executor = Executors.newFixedThreadPool(4);
    try {
      Future<?> initialRead = executor.submit(() -> noteManager.processNote(note.getId(), n -> {
        initialReadEntered.countDown();
        try {
          assertTrue(releaseInitialRead.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException(e);
        }
        return null;
      }));
      assertTrue(initialReadEntered.await(5, TimeUnit.SECONDS));

      Future<?> reload = executor.submit(() -> {
        reloadThread.set(Thread.currentThread());
        noteManager.processNote(note.getId(), true, reloaded -> {
          completionOrder.add("reload");
          return null;
        });
        return null;
      });
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while ((reloadThread.get() == null
          || reloadThread.get().getState() != Thread.State.WAITING)
          && System.nanoTime() < deadline) {
        Thread.onSpinWait();
      }
      assertNotNull(reloadThread.get());
      assertEquals(Thread.State.WAITING, reloadThread.get().getState());

      Future<?> ordinaryRead = executor.submit(() -> noteManager.processNote(note.getId(), n -> {
        completionOrder.add("ordinary");
        return null;
      }));
      Future<?> callback = executor.submit(
          () -> noteManager.processNoteFromJobCallback(note.getId(), note, n -> null));

      callback.get(5, TimeUnit.SECONDS);
      assertThrows(TimeoutException.class,
          () -> ordinaryRead.get(100, TimeUnit.MILLISECONDS));

      releaseInitialRead.countDown();
      initialRead.get(5, TimeUnit.SECONDS);
      reload.get(5, TimeUnit.SECONDS);
      ordinaryRead.get(5, TimeUnit.SECONDS);
      assertEquals(List.of("reload", "ordinary"), completionOrder);
    } finally {
      releaseInitialRead.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void exclusiveProcessingHoldsTheNoteIncarnationAcrossRemoval() throws Exception {
    Note note = createNote("/prod/exclusive-remove");
    noteManager.saveNote(note);
    CountDownLatch mutationEntered = new CountDownLatch(1);
    CountDownLatch releaseMutation = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> mutation = executor.submit(() -> noteManager.processNoteExclusive(note.getId(), n -> {
        mutationEntered.countDown();
        try {
          assertTrue(releaseMutation.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException(e);
        }
        return null;
      }));
      assertTrue(mutationEntered.await(5, TimeUnit.SECONDS));
      Future<?> removal = executor.submit(() -> {
        noteManager.removeNote(note.getId(), AuthenticationInfo.ANONYMOUS);
        return null;
      });

      assertThrows(TimeoutException.class, () -> removal.get(100, TimeUnit.MILLISECONDS));
      releaseMutation.countDown();
      mutation.get(5, TimeUnit.SECONDS);
      removal.get(5, TimeUnit.SECONDS);
      assertFalse(noteManager.getNotesInfo().containsKey(note.getId()));
    } finally {
      releaseMutation.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void regularProcessingDoesNotBlockAnUnrelatedLifecycleMutation() throws Exception {
    Note processing = createNote("/prod/processing");
    processing.setId("Aa");
    Note moving = createNote("/prod/moving");
    moving.setId("BB");
    // "Aa" and "BB" have the same Java hash, so they deliberately share a lifecycle stripe.
    assertEquals(processing.getId().hashCode(), moving.getId().hashCode());
    noteManager.saveNote(processing);
    noteManager.saveNote(moving);

    CountDownLatch processingEntered = new CountDownLatch(1);
    CountDownLatch releaseProcessing = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> read = executor.submit(() -> noteManager.processNote(processing.getId(), note -> {
        processingEntered.countDown();
        try {
          assertTrue(releaseProcessing.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException(e);
        }
        return null;
      }));
      assertTrue(processingEntered.await(5, TimeUnit.SECONDS));

      Future<?> move = executor.submit(() -> {
        noteManager.moveNote(moving.getId(), "/prod/moved", AuthenticationInfo.ANONYMOUS);
        return null;
      });
      move.get(5, TimeUnit.SECONDS);
      assertEquals("/prod/moved", noteManager.getNotesInfo().get(moving.getId()));

      releaseProcessing.countDown();
      read.get(5, TimeUnit.SECONDS);
    } finally {
      releaseProcessing.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void staleProcessingCannotRecreateADeletedReloadedNote() throws Exception {
    ReloadingNotebookRepo repo = new ReloadingNotebookRepo();
    NoteManager manager = new NoteManager(repo, zConf);
    Note original = createNote("/prod/reloaded");
    manager.saveNote(original);

    Note replacement = createNote(original.getPath());
    replacement.setId(original.getId());
    repo.setReloadedNote(replacement);

    CountDownLatch staleProcessingEntered = new CountDownLatch(1);
    CountDownLatch releaseStaleProcessing = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> staleProcessing = executor.submit(() -> manager.processNote(original.getId(), note -> {
        assertSame(original, note);
        staleProcessingEntered.countDown();
        try {
          assertTrue(releaseStaleProcessing.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException(e);
        }
        return null;
      }));
      assertTrue(staleProcessingEntered.await(5, TimeUnit.SECONDS));

      Future<Note> reload = executor.submit(
          () -> manager.processNote(original.getId(), true, note -> note));
      assertThrows(TimeoutException.class, () -> reload.get(100, TimeUnit.MILLISECONDS));

      releaseStaleProcessing.countDown();
      staleProcessing.get(5, TimeUnit.SECONDS);
      assertSame(replacement, reload.get(5, TimeUnit.SECONDS));
      manager.processNoteExclusive(original.getId(), note -> {
        assertSame(replacement, note);
        return null;
      });
      manager.saveNote(original);
      assertSame(replacement, manager.processNote(original.getId(), note -> note));
      manager.removeNote(original.getId(), AuthenticationInfo.ANONYMOUS);

      manager.saveNote(original);

      assertTrue(original.isRemoved());
      assertTrue(replacement.isRemoved());
      assertFalse(manager.getNotesInfo().containsKey(original.getId()));
      assertNull(manager.processNote(original.getId(), note -> note));
      assertFalse(repo.list(AuthenticationInfo.ANONYMOUS).containsKey(original.getId()));
    } finally {
      releaseStaleProcessing.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void evictedIncarnationCannotRecreateADeletedNote() throws Exception {
    Note original = createNote("/prod/evicted");
    noteManager.saveNote(original);
    for (int i = 0; i < zConf.getNoteCacheThreshold(); i++) {
      noteManager.saveNote(createNote("/prod/fill_" + i));
    }
    assertFalse(original.isRemoved());

    noteManager.removeNote(original.getId(), AuthenticationInfo.ANONYMOUS);
    assertTrue(original.isRemoved());
    noteManager.saveNote(original);

    assertFalse(noteManager.getNotesInfo().containsKey(original.getId()));
    assertNull(noteManager.processNote(original.getId(), note -> note));
  }

  @Test
  void explicitReplacementBecomesTheOnlySaveableIncarnation() throws Exception {
    Note original = createNote("/prod/revision");
    noteManager.saveNote(original);
    Note replacement = createNote(original.getPath());
    replacement.setId(original.getId());

    noteManager.processNoteExclusive(original.getId(), current -> {
      assertSame(original, current);
      noteManager.replaceNote(replacement, AuthenticationInfo.ANONYMOUS);
      return null;
    });
    noteManager.saveNote(original);

    assertTrue(original.isRemoved());
    assertSame(replacement, noteManager.processNote(original.getId(), note -> note));
  }

  @Test
  void globalReloadRetiresADeletedCachedIncarnationBeforeLateSave() throws Exception {
    ReloadingNotebookRepo repo = new ReloadingNotebookRepo();
    NoteManager manager = new NoteManager(repo, zConf);
    Note original = createNote("/prod/global-reload");
    manager.saveNote(original);

    CountDownLatch processingEntered = new CountDownLatch(1);
    CountDownLatch releaseProcessing = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> processing = executor.submit(() -> manager.processNote(original.getId(), note -> {
        processingEntered.countDown();
        try {
          assertTrue(releaseProcessing.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException(e);
        }
        manager.saveNote(note);
        return null;
      }));
      assertTrue(processingEntered.await(5, TimeUnit.SECONDS));

      repo.remove(original.getId(), original.getPath(), AuthenticationInfo.ANONYMOUS);
      Future<?> reload = executor.submit(() -> {
        manager.reloadNotes();
        return null;
      });
      reload.get(5, TimeUnit.SECONDS);

      releaseProcessing.countDown();
      processing.get(5, TimeUnit.SECONDS);
      assertTrue(original.isRemoved());
      assertFalse(manager.getNotesInfo().containsKey(original.getId()));
      assertFalse(repo.list(AuthenticationInfo.ANONYMOUS).containsKey(original.getId()));
    } finally {
      releaseProcessing.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void folderMoveUpdatesCachedPathBeforeLateSave() throws Exception {
    ReloadingNotebookRepo repo = new ReloadingNotebookRepo();
    NoteManager manager = new NoteManager(repo, zConf);
    Note original = createNote("/source/note");
    manager.saveNote(original);

    CountDownLatch processingEntered = new CountDownLatch(1);
    CountDownLatch releaseProcessing = new CountDownLatch(1);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<?> processing = executor.submit(() -> manager.processNote(original.getId(), note -> {
        processingEntered.countDown();
        try {
          assertTrue(releaseProcessing.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException(e);
        }
        manager.saveNote(note);
        return null;
      }));
      assertTrue(processingEntered.await(5, TimeUnit.SECONDS));

      manager.moveFolder("/source", "/destination", AuthenticationInfo.ANONYMOUS);
      releaseProcessing.countDown();
      processing.get(5, TimeUnit.SECONDS);

      assertEquals("/destination/note", manager.getNotesInfo().get(original.getId()));
      assertEquals("/destination/note",
          repo.list(AuthenticationInfo.ANONYMOUS).get(original.getId()).getPath());
    } finally {
      releaseProcessing.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void moveInsideRegularProcessingDoesNotDeadlockWithExclusiveProcessing() throws Exception {
    Note note = createNote("/source/lock-order");
    noteManager.saveNote(note);
    CountDownLatch processingEntered = new CountDownLatch(1);
    CountDownLatch allowMove = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> processing = executor.submit(() -> noteManager.processNote(note.getId(), current -> {
        processingEntered.countDown();
        try {
          assertTrue(allowMove.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException(e);
        }
        noteManager.moveNote(note.getId(), "/destination/renamed",
            AuthenticationInfo.ANONYMOUS);
        return null;
      }));
      assertTrue(processingEntered.await(5, TimeUnit.SECONDS));

      Future<?> exclusive = executor.submit(
          () -> noteManager.processNoteExclusive(note.getId(), current -> null));
      assertThrows(TimeoutException.class, () -> exclusive.get(100, TimeUnit.MILLISECONDS));

      allowMove.countDown();
      processing.get(5, TimeUnit.SECONDS);
      exclusive.get(5, TimeUnit.SECONDS);
      assertEquals("/destination/renamed", noteManager.getNotesInfo().get(note.getId()));
    } finally {
      allowMove.countDown();
      executor.shutdownNow();
    }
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

  private static class ReloadingNotebookRepo extends InMemoryNotebookRepo {
    private Note reloadedNote;

    void setReloadedNote(Note reloadedNote) {
      this.reloadedNote = reloadedNote;
    }

    @Override
    public Note get(String noteId, String notePath, AuthenticationInfo subject) throws IOException {
      return reloadedNote == null ? super.get(noteId, notePath, subject) : reloadedNote;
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
