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


package org.apache.zeppelin.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.apache.commons.lang3.StringUtils;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.eventbus.EventBus;
import org.apache.zeppelin.eventbus.ZeppelinEventBus;
import org.apache.zeppelin.interpreter.Interpreter;
import org.apache.zeppelin.interpreter.Interpreter.FormType;
import org.apache.zeppelin.interpreter.InterpreterFactory;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.interpreter.InterpreterResult.Code;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.GsonNoteParser;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteEventListener;
import org.apache.zeppelin.notebook.NoteInfo;
import org.apache.zeppelin.notebook.NoteManager;
import org.apache.zeppelin.notebook.NoteParser;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.notebook.exception.NotePathAlreadyExistsException;
import org.apache.zeppelin.notebook.repo.InMemoryNotebookRepo;
import org.apache.zeppelin.notebook.repo.NotebookRepo;
import org.apache.zeppelin.notebook.repo.NotebookRepoOperationNotAppliedException;
import org.apache.zeppelin.notebook.repo.VFSNotebookRepo;
import org.apache.zeppelin.notebook.scheduler.QuartzSchedulerService;
import org.apache.zeppelin.notebook.scheduler.SchedulerService;
import org.apache.zeppelin.rest.exception.ForbiddenException;
import org.apache.zeppelin.rest.exception.NoteNotFoundException;
import org.apache.zeppelin.scheduler.Job.Status;
import org.apache.zeppelin.search.LuceneSearch;
import org.apache.zeppelin.search.SearchService;
import org.apache.zeppelin.storage.ConfigStorage;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.apache.zeppelin.user.Credentials;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class NotebookServiceTest {

  private static NotebookService notebookService;

  private File notebookDir;
  private File confDir;
  private SearchService searchService;
  private Notebook notebook;
  private AuthorizationService authorizationService;
  private ZeppelinConfiguration zConf;
  private ServiceContext context =
      new ServiceContext(AuthenticationInfo.ANONYMOUS, new HashSet<>());

  private ServiceCallback callback = mock(ServiceCallback.class);

  private NoteParser noteParser;


  @BeforeEach
  void setUp(TestInfo testInfo) throws Exception {
    notebookDir = Files.createTempDirectory("notebookDir").toAbsolutePath().toFile();
    zConf = ZeppelinConfiguration.load();
    zConf.setProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_NOTEBOOK_DIR.getVarName(),
        notebookDir.getAbsolutePath());
    // The cron tests need cron enabled, and the protected clone test needs conf/shiro.ini so that
    // Zeppelin does not treat the caller as an anonymous deployment.
    if ("testNoteUpdate()".equals(testInfo.getDisplayName())
        || "testCronRefreshedOnlyWhenTheExpressionChanges()".equals(testInfo.getDisplayName())
        || "testCloneNoteForbiddenWhenShiroIsConfigured()".equals(testInfo.getDisplayName())
        || "testUnauthorizedForceReloadDoesNotInvalidateAdmittedMutation()"
            .equals(testInfo.getDisplayName())
        || "testAuthorizedForceReloadWaitsForAdmittedMutation()"
            .equals(testInfo.getDisplayName())) {
      confDir = Files.createTempDirectory("confDir").toAbsolutePath().toFile();
      zConf.setProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_CONF_DIR.getVarName(),
            confDir.getAbsolutePath());
      zConf.setProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_NOTEBOOK_CRON_ENABLE.getVarName(), "true");
      String shiroPath = zConf.getAbsoluteDir(String.format("%s/shiro.ini", zConf.getConfDir()));
      Files.createFile(new File(shiroPath).toPath());
      context.getUserAndRoles().add("test");
    }
    noteParser = new GsonNoteParser(zConf);
    ConfigStorage storage = ConfigStorage.createConfigStorage(zConf);
    NotebookRepo notebookRepo = new VFSNotebookRepo();
    notebookRepo.init(zConf, noteParser);

    InterpreterSettingManager mockInterpreterSettingManager = mock(InterpreterSettingManager.class);
    InterpreterFactory mockInterpreterFactory = mock(InterpreterFactory.class);
    Interpreter mockInterpreter = mock(Interpreter.class);
    when(mockInterpreterFactory.getInterpreter(any(), any()))
        .thenReturn(mockInterpreter);
    when(mockInterpreter.interpret(eq("invalid_code"), any()))
        .thenReturn(new InterpreterResult(Code.ERROR, "failed"));
    when(mockInterpreter.interpret(eq("1+1"), any()))
        .thenReturn(new InterpreterResult(Code.SUCCESS, "succeed"));
    doCallRealMethod().when(mockInterpreter).getScheduler();
    when(mockInterpreter.getFormType()).thenReturn(FormType.NATIVE);
    ManagedInterpreterGroup mockInterpreterGroup = mock(ManagedInterpreterGroup.class);
    when(mockInterpreter.getInterpreterGroup()).thenReturn(mockInterpreterGroup);
    InterpreterSetting mockInterpreterSetting = mock(InterpreterSetting.class);
    when(mockInterpreterSetting.isUserAuthorized(any())).thenReturn(true);
    when(mockInterpreterGroup.getInterpreterSetting()).thenReturn(mockInterpreterSetting);
    when(mockInterpreterSetting.getStatus()).thenReturn(InterpreterSetting.Status.READY);
    Credentials credentials = new Credentials();
    NoteManager noteManager = new NoteManager(notebookRepo, zConf);
    authorizationService = new AuthorizationService(noteManager, zConf, storage);
    EventBus eventBus = new ZeppelinEventBus();
    notebook =
        new Notebook(
            zConf,
            authorizationService,
            notebookRepo,
            noteManager,
            mockInterpreterFactory,
            mockInterpreterSettingManager,
            credentials,
            eventBus);
    searchService = new LuceneSearch(zConf, notebook);
    QuartzSchedulerService schedulerService = new QuartzSchedulerService(zConf, notebook);
    notebook.initNotebook();
    notebook.waitForFinishInit(1, TimeUnit.MINUTES);
    notebookService =
        new NotebookService(
            notebook, authorizationService, zConf, schedulerService);

    String interpreterName = "test";
    when(mockInterpreterSetting.getName()).thenReturn(interpreterName);
    when(mockInterpreterSettingManager.getDefaultInterpreterSetting())
        .thenReturn(mockInterpreterSetting);
  }

  @AfterEach
  void tearDown() {
    notebookDir.delete();
    if (confDir != null){
      confDir.delete();
    }
    searchService.close();
  }

  @Test
  void testNoteOperations() throws IOException {
    // get home note
    String homeNoteId = notebookService.getHomeNote(context, callback);
    assertNull(homeNoteId);
    notebook.processNote(homeNoteId,
      homeNote -> {
        verify(callback).onSuccess(homeNote, context);
        return null;
      });

    // create note
    String note1Id = notebookService.createNote("/folder_1/note1", "test", true, context, callback);
    Note note1 = notebook.processNote(note1Id,
      note1Read -> {
        assertEquals("note1", note1Read.getName());
        assertEquals(1, note1Read.getParagraphCount());
        verify(callback).onSuccess(note1Read, context);
        return note1Read;
      });


    // create duplicated note
    reset(callback);
    String note2Id = notebookService.createNote("/folder_1/note1", "test", true, context, callback);
    assertNull(note2Id);
    ArgumentCaptor<Exception> exception = ArgumentCaptor.forClass(Exception.class);
    verify(callback).onFailure(exception.capture(), any(ServiceContext.class));
    assertEquals("Note '/folder_1/note1' existed", exception.getValue().getMessage());

    // list note
    reset(callback);
    List<NoteInfo> notesInfo = notebookService.listNotesInfo(false, context, callback);
    assertEquals(1, notesInfo.size());
    assertEquals(note1Id, notesInfo.get(0).getId());
    assertEquals(note1.getName(), notesInfo.get(0).getNoteName());
    verify(callback).onSuccess(notesInfo, context);

    // get note
    reset(callback);
    notebookService.getNote(note1.getId(), context, callback,
      note1_copy -> {
        assertEquals(note1, note1_copy);
        verify(callback).onSuccess(note1_copy, context);
        return null;
      });


    // rename note
    reset(callback);
    notebookService.renameNote(note1.getId(), "/folder_2/new_name", false, context, callback);
    verify(callback).onSuccess(note1, context);
    assertEquals("new_name", note1.getName());

    // move folder
    reset(callback);
    notesInfo = notebookService.renameFolder("/folder_2", "/folder_3", context, callback);
    verify(callback).onSuccess(notesInfo, context);
    assertEquals(1, notesInfo.size());
    assertEquals("/folder_3/new_name", notesInfo.get(0).getPath());

    // move folder in case of folder path without prefix '/'
    reset(callback);
    notesInfo = notebookService.renameFolder("folder_3", "folder_4", context, callback);
    verify(callback).onSuccess(notesInfo, context);
    assertEquals(1, notesInfo.size());
    assertEquals("/folder_4/new_name", notesInfo.get(0).getPath());

    // create another note
    note2Id = notebookService.createNote("/note2", "test", true, context, callback);
    notebook.processNote(note2Id,
      note2 -> {
        assertEquals("note2", note2.getName());
        verify(callback).onSuccess(note2, context);
        return null;
      });

    // rename note
    reset(callback);
    notebookService.renameNote(note2Id, "new_note2", true, context, callback);
    notebook.processNote(note2Id,
      note2 -> {
        verify(callback).onSuccess(note2, context);
        assertEquals("new_note2", note2.getName());
        return null;
      });

    // list note
    reset(callback);
    notesInfo = notebookService.listNotesInfo(false, context, callback);
    assertEquals(2, notesInfo.size());
    verify(callback).onSuccess(notesInfo, context);

    // delete note
    reset(callback);
    notebookService.removeNote(note2Id, context, callback);
    verify(callback).onSuccess("Delete note successfully", context);

    // list note again
    reset(callback);
    notesInfo = notebookService.listNotesInfo(false, context, callback);
    assertEquals(1, notesInfo.size());
    verify(callback).onSuccess(notesInfo, context);

    // delete folder
    notesInfo = notebookService.removeFolder("/folder_4", context, callback);
    verify(callback).onSuccess(notesInfo, context);

    // list note again
    reset(callback);
    notesInfo = notebookService.listNotesInfo(false, context, callback);
    assertEquals(0, notesInfo.size());
    verify(callback).onSuccess(notesInfo, context);

    // import note
    reset(callback);
    String importedNoteId = notebookService.importNote("/Imported Note", "{}", context, callback);
    notebook.processNote(importedNoteId,
      importedNote -> {
        assertNotNull(importedNote);
        verify(callback).onSuccess(importedNote, context);
        return null;
      });

    // clone note
    reset(callback);
    String clonedNoteId = notebookService.cloneNote(importedNoteId, "/Backup/Cloned Note",
        context, callback);
    notebook.processNote(importedNoteId,
      importedNote -> {
        notebook.processNote(clonedNoteId,
          clonedNote -> {
            assertEquals(importedNote.getParagraphCount(), clonedNote.getParagraphCount());
            verify(callback).onSuccess(clonedNote, context);
            return null;
          });
        return null;
      });

    // list note
    reset(callback);
    notesInfo = notebookService.listNotesInfo(false, context, callback);
    assertEquals(2, notesInfo.size());
    verify(callback).onSuccess(notesInfo, context);

    // test moving corrupted note to trash
    String corruptedNoteId = notebookService.createNote("/folder_1/corruptedNote", "test", true, context, callback);
    notebook.processNote(corruptedNoteId,
      corruptedNote -> {
        String corruptedNotePath = notebookDir.getAbsolutePath() + corruptedNote.getPath() + "_" + corruptedNote.getId() + ".zpln";
        // corrupt note
        FileWriter myWriter = new FileWriter(corruptedNotePath);
        myWriter.write("{{{I'm corrupted;;;");
        myWriter.close();
        return null;
      });
    notebookService.moveNoteToTrash(corruptedNoteId, context, callback);

    reset(callback);
    notesInfo = notebookService.listNotesInfo(false, context, callback);
    assertEquals(3, notesInfo.size());
    verify(callback).onSuccess(notesInfo, context);
    notebookService.removeNote(corruptedNoteId, context, callback);
    // move note to Trash
    notebookService.moveNoteToTrash(importedNoteId, context, callback);

    reset(callback);
    notesInfo = notebookService.listNotesInfo(false, context, callback);
    assertEquals(2, notesInfo.size());
    verify(callback).onSuccess(notesInfo, context);

    boolean moveToTrash = false;
    for (NoteInfo noteInfo : notesInfo) {
      if (noteInfo.getId().equals(importedNoteId)) {
        assertEquals("/~Trash/Imported Note", noteInfo.getPath());
        moveToTrash = true;
      }
    }
    assertTrue(moveToTrash, "No note is moved to trash");

    // restore it
    notebookService.restoreNote(importedNoteId, context, callback);
    notebookService.getNote(importedNoteId, context, callback,
      restoredNote -> {
        assertNotNull(restoredNote);
        assertEquals("/Imported Note", restoredNote.getPath());
        return null;
      });
 // move it to Trash again
    notebookService.moveNoteToTrash(importedNoteId, context, callback);
    // remove note from Trash
    reset(callback);

    notebookService.removeNote(importedNoteId, context, callback);
    notesInfo = notebookService.listNotesInfo(false, context, callback);
    assertEquals(1, notesInfo.size());

    // move folder to Trash
    notebookService.moveFolderToTrash("Backup", context, callback);

    reset(callback);
    notesInfo = notebookService.listNotesInfo(false, context, callback);
    assertEquals(1, notesInfo.size());
    verify(callback).onSuccess(notesInfo, context);
    moveToTrash = false;
    for (NoteInfo noteInfo : notesInfo) {
      if (noteInfo.getId().equals(clonedNoteId)) {
        assertEquals("/~Trash/Backup/Cloned Note", noteInfo.getPath());
        moveToTrash = true;
      }
    }
    assertTrue(moveToTrash, "No folder is moved to trash");

    // restore folder
    reset(callback);
    notebookService.restoreFolder("/~Trash/Backup", context, callback);
    notebookService.getNote(clonedNoteId, context, callback,
      restoredNote -> {
        assertNotNull(restoredNote);
        assertEquals("/Backup/Cloned Note", restoredNote.getPath());
        return null;
      });

    // move the folder to trash again
    notebookService.moveFolderToTrash("Backup", context, callback);

    // remove folder from Trash
    reset(callback);
    notebookService.removeFolder("/~Trash/Backup", context, callback);
    notesInfo = notebookService.listNotesInfo(false, context, callback);
    assertEquals(0, notesInfo.size());

    // empty trash
    notebookService.emptyTrash(context, callback);

    notesInfo = notebookService.listNotesInfo(false, context, callback);
    assertEquals(0, notesInfo.size());
  }

  @Test
  void testCreateNoteSaveFailureRollsBackRegistrationAndCanRetry() throws IOException {
    NotebookRepo rejectingRepo = mock(NotebookRepo.class);
    when(rejectingRepo.list(AuthenticationInfo.ANONYMOUS)).thenReturn(new HashMap<>());
    when(rejectingRepo.getNoteParser()).thenReturn(noteParser);
    AtomicInteger saveAttempts = new AtomicInteger();
    List<Note> savedNotes = new ArrayList<>();
    AuthenticationInfo owner = new AuthenticationInfo("owner");
    doAnswer(invocation -> {
      Note note = invocation.getArgument(0);
      savedNotes.add(note);
      if (saveAttempts.incrementAndGet() == 1) {
        throw new NotebookRepoOperationNotAppliedException("Repository save failed");
      }
      return null;
    }).when(rejectingRepo).save(any(Note.class), eq(owner));

    NoteManager rejectingManager = new NoteManager(rejectingRepo, zConf);
    ConfigStorage rejectingStorage = ConfigStorage.createConfigStorage(zConf);
    AuthorizationService rejectingAuthorization =
        new AuthorizationService(rejectingManager, zConf, rejectingStorage);
    Notebook rejectingNotebook = new Notebook(zConf, rejectingAuthorization, rejectingRepo,
        rejectingManager, mock(InterpreterFactory.class), mock(InterpreterSettingManager.class),
        new Credentials(), mock(EventBus.class));
    NoteEventListener listener = mock(NoteEventListener.class);
    rejectingNotebook.addNotebookEventListener(listener);
    NotebookService rejectingService = new NotebookService(rejectingNotebook,
        rejectingAuthorization, zConf, mock(SchedulerService.class));
    ServiceContext ownerContext = new ServiceContext(owner, new HashSet<>());
    ServiceCallback<Note> guardedCallback = mock(ServiceCallback.class);

    assertNull(rejectingService.createNote(
        "/folder/note", "test", true, ownerContext, guardedCallback));

    String rejectedNoteId = savedNotes.get(0).getId();
    verify(guardedCallback).onFailure(any(IOException.class), eq(ownerContext));
    verify(guardedCallback, never()).onSuccess(any(Note.class), eq(ownerContext));
    assertFalse(rejectingManager.getNotesInfo().containsKey(rejectedNoteId));
    assertFalse(rejectingNotebook.containsNote("/folder/note"));
    assertNull(rejectingNotebook.processNote(rejectedNoteId, note -> note));
    assertTrue(rejectingAuthorization.getOwners(rejectedNoteId).isEmpty());
    assertFalse(rejectingStorage.loadNotebookAuthorization().getAuthInfo()
        .containsKey(rejectedNoteId));
    verify(rejectingRepo, never())
        .remove(rejectedNoteId, "/folder/note", owner);
    verify(listener, never()).onNoteCreate(any(Note.class), eq(owner));
    verify(listener, never()).onParagraphCreate(any(Paragraph.class));

    reset(guardedCallback, listener);
    String retryNoteId = rejectingService.createNote(
        "/folder/note", "test", true, ownerContext, guardedCallback);

    assertNotNull(retryNoteId);
    verify(guardedCallback).onSuccess(any(Note.class), eq(ownerContext));
    verify(guardedCallback, never()).onFailure(any(Exception.class), eq(ownerContext));
    InOrder eventOrder = inOrder(listener);
    eventOrder.verify(listener).onNoteCreate(any(Note.class), eq(owner));
    eventOrder.verify(listener).onParagraphCreate(any(Paragraph.class));
  }

  @Test
  void testReloadDuringFirstSavePublishesCreatedNote() throws IOException {
    NotebookRepo reloadingRepo = mock(NotebookRepo.class);
    when(reloadingRepo.list(AuthenticationInfo.ANONYMOUS)).thenReturn(new HashMap<>());
    when(reloadingRepo.getNoteParser()).thenReturn(noteParser);
    AtomicReference<NoteManager> managerReference = new AtomicReference<>();
    doAnswer(invocation -> {
      managerReference.get().reloadNotes();
      return null;
    }).when(reloadingRepo).save(any(Note.class), any(AuthenticationInfo.class));

    NoteManager manager = new NoteManager(reloadingRepo, zConf);
    managerReference.set(manager);
    ConfigStorage guardedStorage = ConfigStorage.createConfigStorage(zConf);
    AuthorizationService guardedAuthorization =
        new AuthorizationService(manager, zConf, guardedStorage);
    Notebook guardedNotebook = new Notebook(zConf, guardedAuthorization, reloadingRepo, manager,
        mock(InterpreterFactory.class), mock(InterpreterSettingManager.class),
        new Credentials(), mock(EventBus.class));
    NotebookService guardedService = new NotebookService(guardedNotebook,
        guardedAuthorization, zConf, mock(SchedulerService.class));
    AuthenticationInfo owner = new AuthenticationInfo("owner");
    ServiceContext ownerContext = new ServiceContext(owner, new HashSet<>());
    ServiceCallback<Note> ownerCallback = mock(ServiceCallback.class);

    String noteId = guardedService.createNote(
        "/reload-during-save", "test", true, ownerContext, ownerCallback);

    assertNotNull(noteId);
    assertTrue(manager.getNotesInfo().containsKey(noteId));
    assertNotNull(guardedNotebook.processNote(noteId, note -> note));
    assertTrue(guardedAuthorization.getOwners(noteId).contains("owner"));
    assertTrue(guardedStorage.loadNotebookAuthorization().getAuthInfo().containsKey(noteId));
    verify(reloadingRepo).save(any(Note.class), eq(owner));
    verify(ownerCallback).onSuccess(any(Note.class), eq(ownerContext));
    verify(ownerCallback, never()).onFailure(any(Exception.class), eq(ownerContext));
  }

  @Test
  void testUnauthorizedForceReloadDoesNotInvalidateAdmittedMutation() throws Exception {
    InMemoryNotebookRepo repo = spy(new InMemoryNotebookRepo());
    repo.init(zConf, noteParser);
    NoteManager manager = new NoteManager(repo, zConf);
    ConfigStorage guardedStorage = ConfigStorage.createConfigStorage(zConf);
    AuthorizationService guardedAuthorization =
        new AuthorizationService(manager, zConf, guardedStorage);
    AuthenticationInfo owner = new AuthenticationInfo("owner");
    Notebook guardedNotebook = new Notebook(zConf, guardedAuthorization, repo, manager,
        mock(InterpreterFactory.class), mock(InterpreterSettingManager.class),
        new Credentials(), mock(EventBus.class));
    NoteEventListener listener = mock(NoteEventListener.class);
    guardedNotebook.addNotebookEventListener(listener);
    NotebookService guardedService = new NotebookService(guardedNotebook,
        guardedAuthorization, zConf, mock(SchedulerService.class));
    HashSet<String> ownerRoles = new HashSet<>();
    ownerRoles.add("owner");
    ServiceContext ownerContext = new ServiceContext(owner, ownerRoles);
    ServiceCallback<Note> ownerCallback = mock(ServiceCallback.class);
    String noteId = guardedService.createNote(
        "/private/reload", "test", true, ownerContext, ownerCallback);
    HashSet<String> ownerOnly = new HashSet<>();
    ownerOnly.add("owner");
    guardedAuthorization.setOwners(noteId, ownerOnly);
    guardedAuthorization.setReaders(noteId, ownerOnly);
    guardedAuthorization.setWriters(noteId, ownerOnly);
    guardedAuthorization.setRunners(noteId, ownerOnly);
    Note retained = guardedNotebook.processNote(noteId, note -> note);
    clearInvocations(repo, listener);

    CountDownLatch mutationAdmitted = new CountDownLatch(1);
    CountDownLatch allowSave = new CountDownLatch(1);
    AtomicReference<Throwable> mutationFailure = new AtomicReference<>();
    Thread mutation = new Thread(() -> {
      try {
        guardedNotebook.processNote(noteId, note -> {
          mutationAdmitted.countDown();
          try {
            if (!allowSave.await(30, TimeUnit.SECONDS)) {
              throw new IOException("Timed out waiting to save admitted mutation");
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting to save admitted mutation", e);
          }
          note.getConfig().put("result", "saved");
          guardedNotebook.updateNote(note, owner);
          return null;
        });
      } catch (Throwable t) {
        mutationFailure.set(t);
      }
    }, "authorized-note-mutation");

    mutation.start();
    assertTrue(mutationAdmitted.await(30, TimeUnit.SECONDS));
    AuthenticationInfo foreign = new AuthenticationInfo("foreign");
    HashSet<String> foreignRoles = new HashSet<>();
    foreignRoles.add("foreign");
    ServiceContext foreignContext = new ServiceContext(foreign, foreignRoles);
    ServiceCallback<Note> foreignCallback = mock(ServiceCallback.class);
    try {
      assertNull(guardedService.getNote(
          noteId, true, foreignContext, foreignCallback, note -> note));
      verify(foreignCallback).onFailure(any(ForbiddenException.class), eq(foreignContext));
      verify(repo, never()).get(
          eq(noteId), eq("/private/reload"), any(AuthenticationInfo.class));
      assertFalse(retained.isRemoved());
    } finally {
      allowSave.countDown();
      mutation.join(30_000L);
    }

    assertFalse(mutation.isAlive());
    assertNull(mutationFailure.get());
    assertEquals("saved",
        guardedNotebook.processNote(noteId, note -> note.getConfig().get("result")));
    verify(repo).save(any(Note.class), eq(owner));
    verify(listener).onNoteUpdate(eq(retained), eq(owner));
  }

  @Test
  void testAuthorizedForceReloadWaitsForAdmittedMutation() throws Exception {
    InMemoryNotebookRepo repo = spy(new InMemoryNotebookRepo());
    repo.init(zConf, noteParser);
    NoteManager manager = new NoteManager(repo, zConf);
    ConfigStorage guardedStorage = ConfigStorage.createConfigStorage(zConf);
    AuthorizationService guardedAuthorization =
        new AuthorizationService(manager, zConf, guardedStorage);
    AuthenticationInfo owner = new AuthenticationInfo("owner");
    Notebook guardedNotebook = new Notebook(zConf, guardedAuthorization, repo, manager,
        mock(InterpreterFactory.class), mock(InterpreterSettingManager.class),
        new Credentials(), mock(EventBus.class));
    NoteEventListener listener = mock(NoteEventListener.class);
    guardedNotebook.addNotebookEventListener(listener);
    NotebookService guardedService = new NotebookService(guardedNotebook,
        guardedAuthorization, zConf, mock(SchedulerService.class));
    HashSet<String> ownerRoles = new HashSet<>();
    ownerRoles.add("owner");
    ServiceContext ownerContext = new ServiceContext(owner, ownerRoles);
    ServiceCallback<Note> ownerCallback = mock(ServiceCallback.class);
    String noteId = guardedService.createNote(
        "/private/authorized-reload", "test", true, ownerContext, ownerCallback);
    guardedAuthorization.setOwners(noteId, ownerRoles);
    guardedAuthorization.setReaders(noteId, ownerRoles);
    guardedAuthorization.setWriters(noteId, ownerRoles);
    guardedAuthorization.setRunners(noteId, ownerRoles);
    Note retained = guardedNotebook.processNote(noteId, note -> note);
    clearInvocations(repo, listener, ownerCallback);

    CountDownLatch mutationAdmitted = new CountDownLatch(1);
    CountDownLatch allowSave = new CountDownLatch(1);
    CountDownLatch repositoryRead = new CountDownLatch(1);
    CountDownLatch reloadFinished = new CountDownLatch(1);
    AtomicReference<Throwable> mutationFailure = new AtomicReference<>();
    AtomicReference<Throwable> reloadFailure = new AtomicReference<>();
    AtomicReference<Note> reloaded = new AtomicReference<>();
    doAnswer(invocation -> {
      repositoryRead.countDown();
      return invocation.callRealMethod();
    }).when(repo).get(eq(noteId), eq("/private/authorized-reload"),
        any(AuthenticationInfo.class));

    Thread mutation = new Thread(() -> {
      try {
        guardedNotebook.processNote(noteId, note -> {
          mutationAdmitted.countDown();
          try {
            if (!allowSave.await(30, TimeUnit.SECONDS)) {
              throw new IOException("Timed out waiting to save admitted mutation");
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting to save admitted mutation", e);
          }
          note.getConfig().put("result", "saved-before-reload");
          guardedNotebook.updateNote(note, owner);
          return null;
        });
      } catch (Throwable t) {
        mutationFailure.set(t);
      }
    }, "authorized-note-mutation");
    Thread forceReload = new Thread(() -> {
      try {
        reloaded.set(guardedService.getNote(
            noteId, true, ownerContext, ownerCallback, note -> note));
      } catch (Throwable t) {
        reloadFailure.set(t);
      } finally {
        reloadFinished.countDown();
      }
    }, "authorized-force-reload");

    mutation.start();
    assertTrue(mutationAdmitted.await(30, TimeUnit.SECONDS));
    forceReload.start();
    try {
      assertTrue(repositoryRead.await(30, TimeUnit.SECONDS));
      assertFalse(reloadFinished.await(200, TimeUnit.MILLISECONDS));
      assertFalse(retained.isRemoved());
    } finally {
      allowSave.countDown();
      mutation.join(30_000L);
      forceReload.join(30_000L);
    }

    assertFalse(mutation.isAlive());
    assertFalse(forceReload.isAlive());
    assertNull(mutationFailure.get());
    assertNull(reloadFailure.get());
    assertNotNull(reloaded.get());
    assertTrue(reloaded.get() != retained);
    assertEquals("saved-before-reload", reloaded.get().getConfig().get("result"));
    verify(listener).onNoteUpdate(eq(retained), eq(owner));
    verify(ownerCallback).onSuccess(eq(reloaded.get()), eq(ownerContext));
  }

  @Test
  void testGlobalReloadRequiresAdminBeforeRepositoryAccess() throws Exception {
    InMemoryNotebookRepo repo = spy(new InMemoryNotebookRepo());
    repo.init(zConf, noteParser);
    NoteManager manager = new NoteManager(repo, zConf);
    ConfigStorage guardedStorage = ConfigStorage.createConfigStorage(zConf);
    AuthorizationService guardedAuthorization =
        new AuthorizationService(manager, zConf, guardedStorage);
    AuthenticationInfo owner = new AuthenticationInfo("owner");
    Notebook guardedNotebook = new Notebook(zConf, guardedAuthorization, repo, manager,
        mock(InterpreterFactory.class), mock(InterpreterSettingManager.class),
        new Credentials(), mock(EventBus.class));
    NotebookService guardedService = new NotebookService(guardedNotebook,
        guardedAuthorization, zConf, mock(SchedulerService.class));
    HashSet<String> ownerRoles = new HashSet<>();
    ownerRoles.add("owner");
    ServiceContext ownerContext = new ServiceContext(owner, ownerRoles);
    String noteId = guardedService.createNote(
        "/private/global-reload", "test", true, ownerContext, mock(ServiceCallback.class));
    guardedAuthorization.setOwners(noteId, ownerRoles);
    Note retained = guardedNotebook.processNote(noteId, note -> note);
    clearInvocations(repo);

    HashSet<String> deceptiveAdminIdentity = new HashSet<>();
    deceptiveAdminIdentity.add("admin");
    ServiceContext foreignContext =
        new ServiceContext(new AuthenticationInfo("admin"), deceptiveAdminIdentity);

    assertThrows(ForbiddenException.class, () -> guardedService.reloadAllNotes(foreignContext));
    verify(repo, never()).list(any(AuthenticationInfo.class));
    assertFalse(retained.isRemoved());
    retained.getConfig().put("result", "still-current");
    guardedNotebook.updateNote(retained, owner);
    assertEquals("still-current",
        guardedNotebook.processNote(noteId, note -> note.getConfig().get("result")));

    clearInvocations(repo);
    HashSet<String> adminRoles = new HashSet<>();
    adminRoles.add("admin");
    AuthenticationInfo admin = new AuthenticationInfo("operator", adminRoles, null);
    HashSet<String> adminIdentity = new HashSet<>(adminRoles);
    adminIdentity.add("operator");
    guardedService.reloadAllNotes(new ServiceContext(admin, adminIdentity));
    verify(repo).list(AuthenticationInfo.ANONYMOUS);
  }

  @Test
  void testNoteUpdate() throws IOException {
    // create note
    String note1Id = notebookService.createNote("/folder_update/note_test_update", "test", true, context, callback);
    // update note with cron for every 5 minutes
    reset(callback);
    Map<String, Object> updatedConfig = new HashMap<>();
    updatedConfig.put("isZeppelinNotebookCronEnable", true);
    updatedConfig.put("looknfeel", "looknfeel");
    updatedConfig.put("personalizedMode", "false");
    updatedConfig.put("cron", "0 0/5 * * * ?");
    updatedConfig.put("cronExecutingRoles", "[\"test\"]");
    updatedConfig.put("cronExecutingUser", "test");
    notebookService.updateNote(note1Id, "note_test_update", updatedConfig, context, callback);
    notebook.processNote(note1Id,
            note1 -> {
              assertEquals("note_test_update", note1.getName());
              assertEquals("test", note1.getConfig().get("cronExecutingUser"));
              assertEquals("[\"test\"]", note1.getConfig().get("cronExecutingRoles"));
              assertEquals("0 0/5 * * * ?", note1.getConfig().get("cron"));
              verify(callback).onSuccess(any(Note.class), any(ServiceContext.class));
              return null;
            });
    // update note with cron for every 1 hour
    reset(callback);
    updatedConfig.put("cron", "0 0 0/1 * * ?");
    notebookService.updateNote(note1Id, "note_test_update", updatedConfig, context, callback);
    notebook.processNote(note1Id,
            note1 -> {
              assertEquals("0 0 0/1 * * ?", note1.getConfig().get("cron"));
              verify(callback).onSuccess(any(Note.class), any(ServiceContext.class));
              return null;
            });
    // update note with wrong user
    reset(callback);
    updatedConfig.put("cronExecutingUser", "wrong_user");
    notebookService.updateNote(note1Id, "note_test_update", updatedConfig, context, callback);
    notebook.processNote(note1Id,
            note1 -> {
              verify(callback).onFailure(any(IllegalArgumentException.class), any(ServiceContext.class));
              return null;
            });
    // disable cron
    reset(callback);
    updatedConfig.put("cron", null);
    updatedConfig.put("cronExecutingRoles", "");
    updatedConfig.put("cronExecutingUser", "");
    notebookService.updateNote(note1Id, "note_test_update", updatedConfig, context, callback);
    notebook.processNote(note1Id,
            note1 -> {
              assertNull(note1.getConfig().get("cron"));
              assertEquals("", note1.getConfig().get("cronExecutingRoles"));
              assertEquals("", note1.getConfig().get("cronExecutingUser"));
              verify(callback).onSuccess(any(Note.class), any(ServiceContext.class));
              return null;
            });
  }

  @Test
  void testCronRefreshedOnlyWhenTheExpressionChanges() throws IOException {
    SchedulerService schedulerService = mock(SchedulerService.class);
    NotebookService service =
        new NotebookService(notebook, authorizationService, zConf, schedulerService);
    String noteId = service.createNote("/folder_cron/note_test_cron", "test", true, context,
        callback);

    Map<String, Object> config = new HashMap<>();
    config.put("isZeppelinNotebookCronEnable", true);
    config.put("looknfeel", "looknfeel");
    config.put("cron", "0 0/5 * * * ?");
    config.put("cronExecutingRoles", "[\"test\"]");
    config.put("cronExecutingUser", "test");

    // adding a cron expression schedules the note
    service.updateNote(noteId, "note_test_cron", new HashMap<>(config), context, callback);
    verify(schedulerService).refreshCron(noteId);

    // an unrelated change that keeps the same expression leaves the scheduler alone.
    // onSuccess proves the update ran to the end, since updateNote has earlier exits that
    // would satisfy never() without ever reaching the cron decision
    reset(schedulerService);
    reset(callback);
    config.put("looknfeel", "simple");
    service.updateNote(noteId, "note_test_cron", new HashMap<>(config), context, callback);
    verify(callback).onSuccess(any(Note.class), any(ServiceContext.class));
    verify(schedulerService, never()).refreshCron(noteId);

    // changing the expression schedules it again
    reset(schedulerService);
    config.put("cron", "0 0 0/1 * * ?");
    service.updateNote(noteId, "note_test_cron", new HashMap<>(config), context, callback);
    verify(schedulerService).refreshCron(noteId);

    // removing the expression unschedules it
    reset(schedulerService);
    config.remove("cron");
    service.updateNote(noteId, "note_test_cron", new HashMap<>(config), context, callback);
    verify(schedulerService).refreshCron(noteId);
  }

  @Test
  void testCloneNoteForbiddenWhenShiroIsConfigured() throws IOException {
    String noteId = notebookService.createNote("/clone_protected", "test", true, context, callback);
    HashSet<String> otherUser = new HashSet<>();
    otherUser.add("other_user");
    authorizationService.setOwners(noteId, otherUser);
    authorizationService.setWriters(noteId, otherUser);

    reset(callback);
    assertNull(notebookService.cloneNote(noteId, "/clone_protected_target", context, callback));
    verify(callback).onFailure(any(ForbiddenException.class), eq(context));
  }

  @Test
  void testCloneNoteAllowedForEverybodyWithoutShiro() throws IOException {
    String noteId = notebookService.createNote("/clone_anonymous", "test", true, context, callback);
    HashSet<String> otherUser = new HashSet<>();
    otherUser.add("other_user");
    authorizationService.setOwners(noteId, otherUser);
    authorizationService.setWriters(noteId, otherUser);

    // this setup has no conf/shiro.ini, so hasWritePermission grants write access to everybody.
    // NotebookRestApi applied that same predicate before delegating here
    reset(callback);
    String clonedNoteId =
        notebookService.cloneNote(noteId, "/clone_anonymous_target", context, callback);
    assertNotNull(clonedNoteId);
    verify(callback).onSuccess(any(Note.class), eq(context));
  }

  @Test
  void testRenameNoteRejectsDuplicate() throws IOException {
    String note1Id = notebookService.createNote("/folder/note1", "test", true, context, callback);
    notebook.processNote(note1Id,
      note1 -> {
        assertEquals("note1", note1.getName());
        verify(callback).onSuccess(note1, context);
        return null;
      });

    reset(callback);
    String note2Id = notebookService.createNote("/folder/note2", "test", true, context, callback);
    notebook.processNote(note2Id,
      note2 -> {
        assertEquals("note2", note2.getName());
        verify(callback).onSuccess(note2, context);
        return null;
      });

    reset(callback);
    ArgumentCaptor<NotePathAlreadyExistsException> exception = ArgumentCaptor.forClass(NotePathAlreadyExistsException.class);
    notebookService.renameNote(note1Id, "/folder/note2", false, context, callback);
    verify(callback).onFailure(exception.capture(), any(ServiceContext.class));
    assertEquals("Note '/folder/note2' existed", exception.getValue().getMessage());
    verify(callback, never()).onSuccess(any(), any());
  }


  @Test
  void testParagraphOperations() throws IOException, InterruptedException {
    // create note
    String note1Id = notebookService.createNote("note1", "python", false, context, callback);
    notebook.processNote(note1Id,
      note1 -> {
        assertEquals("note1", note1.getName());
        assertEquals(0, note1.getParagraphCount());
        verify(callback).onSuccess(note1, context);
        return null;
      });


    // add paragraph
    reset(callback);
    Paragraph p = notebookService.insertParagraph(note1Id, 0, new HashMap<>(), context,
        callback);
    assertNotNull(p);
    verify(callback).onSuccess(p, context);
    notebook.processNote(note1Id,
      note1 -> {
        assertEquals(1, note1.getParagraphCount());
        return null;
      });

    // update paragraph and verify the asynchronous search listener sees the new text
    reset(callback);
    String serviceSearchToken = "serviceSearchUpdatedToken";
    notebookService.updateParagraph(note1Id, p.getId(), "my_title", serviceSearchToken,
        new HashMap<>(), new HashMap<>(), context, callback);
    assertEquals("my_title", p.getTitle());
    assertEquals(serviceSearchToken, p.getText());
    while (!searchService.isEventQueueEmpty()) {
      Thread.sleep(10);
    }
    // The queue may be empty while its worker is finishing the current event.
    Thread.sleep(100);
    List<Map<String, String>> searchResults = searchService.query(serviceSearchToken, id -> true);
    assertTrue(searchResults.stream().anyMatch(result ->
        result.get("id").startsWith(note1Id)));

    // move paragraph
    reset(callback);
    notebookService.moveParagraph(note1Id, p.getId(), 0, context, callback);
    notebook.processNote(note1Id,
      note1 -> {
        assertEquals(p, note1.getParagraph(0));
        verify(callback).onSuccess(p, context);
        return null;
      });

    // run paragraph asynchronously
    reset(callback);
    p.getConfig().put("colWidth", "6.0");
    p.getConfig().put("title", true);
    boolean runStatus = notebook.processNote(note1Id,
      note1 -> {
        return notebookService.runParagraph(note1, p.getId(), "my_title", "1+1",
          new HashMap<>(), new HashMap<>(), null, false, false, context, callback);
      });
    assertTrue(runStatus);
    verify(callback).onSuccess(p, context);
    assertEquals(2, p.getConfig().size());

    // run paragraph synchronously via correct code
    reset(callback);
    runStatus = notebook.processNote(note1Id,
      note1 -> {
        return notebookService.runParagraph(note1, p.getId(), "my_title", "1+1",
          new HashMap<>(), new HashMap<>(), null, false, true, context, callback);
      });

    assertTrue(runStatus);
    verify(callback).onSuccess(p, context);
    assertEquals(2, p.getConfig().size());

    // run all paragraphs, with null paragraph list provided
    reset(callback);
    assertTrue(notebookService.runAllParagraphs(
            note1Id,
            null,
            context, callback));

    reset(callback);
    runStatus = notebook.processNote(note1Id,
      note1 -> {
        return notebookService.runParagraph(note1, p.getId(), "my_title", "invalid_code",
          new HashMap<>(), new HashMap<>(), null, false, true, context, callback);
      });
    assertTrue(runStatus);
    // TODO(zjffdu) Enable it after ZEPPELIN-3699
    // assertNotNull(p.getResult());
    verify(callback).onSuccess(p, context);

    // clean output
    reset(callback);
    notebookService.clearParagraphOutput(note1Id, p.getId(), context, callback);
    assertNull(p.getReturn());
    verify(callback).onSuccess(p, context);
  }

  @Test
  void testRunParagraphInPersonalizedModeDoesNotPolluteMasterParagraph() throws IOException {
    String note1Id = notebookService.createNote("/note_personalized", "test", true, context, callback);
    // make "admin" the note owner so that "user1" below is a non-owner
    authorizationService.setOwners(note1Id, Collections.singleton("admin"));
    Map<String, Object> masterParams = new HashMap<>();
    masterParams.put("name", "master");
    String paragraphId = notebook.processNote(note1Id,
      note1 -> {
        note1.setPersonalizedMode(true);
        Paragraph p = note1.getParagraph(0);
        p.setText("1+1");
        p.settings.setParams(masterParams);
        return p.getId();
      });

    ServiceContext user1Context = new ServiceContext(new AuthenticationInfo("user1"),
        new HashSet<>(Collections.singleton("user1")));
    Map<String, Object> user1Params = new HashMap<>();
    user1Params.put("name", "user1");

    reset(callback);
    boolean runStatus = notebook.processNote(note1Id,
      note1 -> {
        return notebookService.runParagraph(note1, paragraphId, "user1_title", "1+1",
          user1Params, new HashMap<>(), null, false, true, user1Context, callback);
      });
    assertTrue(runStatus);

    notebook.processNote(note1Id,
      note1 -> {
        Paragraph master = note1.getParagraph(paragraphId);
        assertEquals(masterParams, master.settings.getParams());
        assertNull(master.getTitle());
        Paragraph user1Paragraph = master.getUserParagraph("user1");
        assertEquals(user1Params, user1Paragraph.settings.getParams());
        assertEquals("user1_title", user1Paragraph.getTitle());
        return null;
      });

    // updateParagraph must not pollute the master paragraph either
    reset(callback);
    Map<String, Object> user1UpdatedParams = new HashMap<>();
    user1UpdatedParams.put("name", "user1_updated");
    notebookService.updateParagraph(note1Id, paragraphId, "user1_updated_title", "1+1",
        user1UpdatedParams, new HashMap<>(), user1Context, callback);

    notebook.processNote(note1Id,
      note1 -> {
        Paragraph master = note1.getParagraph(paragraphId);
        assertEquals(masterParams, master.settings.getParams());
        assertNull(master.getTitle());
        Paragraph user1Paragraph = master.getUserParagraph("user1");
        assertEquals(user1UpdatedParams, user1Paragraph.settings.getParams());
        assertEquals("user1_updated_title", user1Paragraph.getTitle());
        return null;
      });

    // the note owner's changes must reach the master paragraph so new users inherit them
    reset(callback);
    ServiceContext adminContext = new ServiceContext(new AuthenticationInfo("admin"),
        new HashSet<>(Collections.singleton("admin")));
    Map<String, Object> adminParams = new HashMap<>();
    adminParams.put("name", "admin");
    notebookService.updateParagraph(note1Id, paragraphId, "admin_title", "1+1",
        adminParams, new HashMap<>(), adminContext, callback);

    notebook.processNote(note1Id,
      note1 -> {
        Paragraph master = note1.getParagraph(paragraphId);
        assertEquals(adminParams, master.settings.getParams());
        assertEquals("admin_title", master.getTitle());
        Paragraph adminParagraph = master.getUserParagraph("admin");
        assertEquals(adminParams, adminParagraph.settings.getParams());
        assertEquals("admin_title", adminParagraph.getTitle());
        // the non-owner's personal copy must keep their own values
        Paragraph user1Paragraph = master.getUserParagraph("user1");
        assertEquals(user1UpdatedParams, user1Paragraph.settings.getParams());
        return null;
      });
  }

  @Test
  void testCancelAllParagraphs() throws IOException {
    String note1Id = notebookService.createNote("note_cancel_all", "python", false, context, callback);
    Paragraph p1 = notebook.processNote(note1Id,
      note1 -> {
        Paragraph p = note1.addNewParagraph(context.getAutheInfo());
        p.setText("p1");
        p.setStatus(Status.RUNNING);
        return p;
      });
    Paragraph p2 = notebook.processNote(note1Id,
      note1 -> {
        Paragraph p = note1.addNewParagraph(context.getAutheInfo());
        p.setText("p2");
        p.setStatus(Status.FINISHED);
        return p;
      });

    reset(callback);
    notebookService.cancelAllParagraphs(note1Id, context, callback);

    assertTrue(p1.isAborted());
    assertFalse(p2.isAborted());
    verify(callback).onSuccess(any(), eq(context));
  }

  @Test
  void testCancelAllParagraphsForbidden() throws IOException {
    String note1Id = notebookService.createNote("note_cancel_all_forbidden", "python", false, context, callback);
    Paragraph p1 = notebook.processNote(note1Id,
      note1 -> {
        Paragraph p = note1.addNewParagraph(context.getAutheInfo());
        p.setText("p1");
        p.setStatus(Status.RUNNING);
        return p;
      });

    HashSet<String> otherUser = new HashSet<>();
    otherUser.add("other_user");
    authorizationService.setOwners(note1Id, otherUser);
    authorizationService.setWriters(note1Id, otherUser);
    authorizationService.setRunners(note1Id, otherUser);

    reset(callback);
    notebookService.cancelAllParagraphs(note1Id, context, callback);

    assertFalse(p1.isAborted());
    verify(callback).onFailure(any(ForbiddenException.class), eq(context));
  }

  @Test
  void testCancelAllParagraphsNoteNotFound() {
    assertThrows(NoteNotFoundException.class,
        () -> notebookService.cancelAllParagraphs("non_existing_note_id", context, callback));
  }

  @Test
  void testNormalizeNotePath() throws IOException {
    assertEquals("/Untitled Note", notebookService.normalizeNotePath(" "));
    assertEquals("/Untitled Note", notebookService.normalizeNotePath(null));
    assertEquals("/my_note", notebookService.normalizeNotePath("my_note"));
    assertEquals("/my  note", notebookService.normalizeNotePath("my\r\nnote"));
    assertThrows(IOException.class, () -> notebookService.normalizeNotePath("//folder/note"));
    assertThrows(IOException.class, () -> notebookService.normalizeNotePath("/%2ffolder/note"));

    try {
      String longNoteName = StringUtils.join(
          IntStream.range(0, 256).boxed().collect(Collectors.toList()), "");
      notebookService.normalizeNotePath(longNoteName);
      fail("Should fail");
    } catch (IOException e) {
      assertEquals("Note name must be less than 255", e.getMessage());
    }
    try {
      notebookService.normalizeNotePath("my..note");
      fail("Should fail");
    } catch (IOException e) {
      assertEquals("Path can not contain '..'", e.getMessage());
    }
    try {
      notebookService.normalizeNotePath("%2e%2e/%2e%2e/tmp/test222");
      fail("Should fail");
    } catch (IOException e) {
      assertEquals("Path can not contain '..'", e.getMessage());
    }
    try {
      // Double URL encoding of ".."
      notebookService.normalizeNotePath("%252e%252e/%252e%252e/tmp/test333");
      fail("Should fail");
    } catch (IOException e) {
      assertEquals("Path can not contain '..'", e.getMessage());
    }
    try {
      notebookService.normalizeNotePath("%25252525252e%25252525252e/tmp/test444");
      fail("Should fail");
    } catch (IOException e) {
      assertEquals("Exceeded maximum decode attempts. Possible malicious input.", e.getMessage());
    }
    try {
      notebookService.normalizeNotePath("./");
      fail("Should fail");
    } catch (IOException e) {
      assertEquals("Note name shouldn't end with '/'", e.getMessage());
    }
  }

  @Test
  void testNormalizeFolderPath() throws IOException {
    assertEquals("/folder", notebookService.normalizeFolderPath("folder"));
    assertEquals("/folder", notebookService.normalizeFolderPath("/folder"));
    assertEquals("/folder/subfolder", notebookService.normalizeFolderPath("folder/subfolder"));
    assertEquals("/folder/subfolder", notebookService.normalizeFolderPath("/folder/subfolder"));

    assertThrows(IOException.class, () -> notebookService.normalizeFolderPath(null));
    assertThrows(IOException.class, () -> notebookService.normalizeFolderPath("//folder"));
  }

  @Test
  void testRemoveFolderRejectsNotebookRoot() throws IOException {
    String noteId = notebook.createNote("/folder/note", context.getAutheInfo());
    assertNull(notebookService.removeFolder("/", context, callback));
    verify(callback).onFailure(any(IOException.class), eq(context));
    assertTrue(notebook.containsNoteById(noteId));
    assertFalse(notebook.processNote(noteId, Note::isRemoved));
  }

  @Test
  void testImportRejectsInvalidNameFromJson() throws IOException {
    assertNull(notebookService.importNote(null, "{\"name\":\"//folder/note\"}", context, callback));
    verify(callback).onFailure(any(IOException.class), eq(context));
    assertTrue(notebook.getNoteManager().getNotesInfo().isEmpty());
  }

  @Test
  void testUpdateParagraphChecksumUsesTheUserCopyInPersonalizedMode() throws IOException {
    String noteId = notebookService.createNote("/note_personalized_checksum", "test", true,
        context, callback);
    // make "admin" the owner so that "user1" below edits only its own copy
    authorizationService.setOwners(noteId, Collections.singleton("admin"));
    ServiceContext user1Context = new ServiceContext(new AuthenticationInfo("user1"),
        new HashSet<>(Collections.singleton("user1")));

    String paragraphId = notebook.processNote(noteId,
      note -> {
        note.setPersonalizedMode(true);
        Paragraph p = note.getParagraph(0);
        p.setText("master text");
        // user1 has already diverged from the master copy, which is what GET_NOTE handed it
        p.getUserParagraph("user1").setText("user1 text");
        return p.getId();
      });

    // a commit based on the user's own text is stored, even though the master text differs
    notebookService.updateParagraph(noteId, paragraphId, "user1 title", "user1 edit",
        new HashMap<>(), new HashMap<>(), "user1 text".hashCode(), user1Context, callback);
    notebook.processNote(noteId,
      note -> {
        Paragraph p = note.getParagraph(paragraphId);
        assertEquals("user1 edit", p.getUserParagraph("user1").getText());
        assertEquals("master text", p.getText());
        return null;
      });

    // the master text is not a valid base for a non-owner, so a commit using it is rejected
    notebookService.updateParagraph(noteId, paragraphId, "stale title", "stale edit",
        new HashMap<>(), new HashMap<>(), "master text".hashCode(), user1Context, callback);
    notebook.processNote(noteId,
      note -> {
        assertEquals("user1 edit",
            note.getParagraph(paragraphId).getUserParagraph("user1").getText());
        return null;
      });
  }

  @Test
  void testGetParagraphReturnsTheUserCopyInPersonalizedMode() throws IOException {
    String noteId = notebookService.createNote("/note_personalized_get", "test", true,
        context, callback);
    authorizationService.setOwners(noteId, Collections.singleton("admin"));
    ServiceContext user1Context = new ServiceContext(new AuthenticationInfo("user1"),
        new HashSet<>(Collections.singleton("user1")));

    String paragraphId = notebook.processNote(noteId,
      note -> {
        note.setPersonalizedMode(true);
        Paragraph p = note.getParagraph(0);
        p.setText("master text");
        p.getUserParagraph("user1").setText("user1 text");
        return p.getId();
      });

    reset(callback);
    notebookService.getParagraph(noteId, paragraphId, user1Context, callback);
    ArgumentCaptor<Paragraph> captor = ArgumentCaptor.forClass(Paragraph.class);
    verify(callback).onSuccess(captor.capture(), any(ServiceContext.class));
    assertEquals("user1 text", captor.getValue().getText());
  }

  @Test
  void testUpdateParagraphChecksIsBasedOnCurrentServerText() throws IOException {
    String noteId = notebookService.createNote("/note_checksum", "test", true, context, callback);
    String paragraphId = notebook.processNote(noteId, note -> {
      Paragraph p = note.getParagraph(0);
      p.setText("server text");
      return p.getId();
    });

    // a commit based on the text the server holds is stored
    notebookService.updateParagraph(noteId, paragraphId, "title", "agreed text",
        new HashMap<>(), new HashMap<>(), "server text".hashCode(), context, callback);
    notebook.processNote(noteId, note -> {
      assertEquals("agreed text", note.getParagraph(paragraphId).getText());
      return null;
    });

    // a commit based on text the server no longer holds is rejected, keeping the server copy
    notebookService.updateParagraph(noteId, paragraphId, "stale title", "diverged text",
        new HashMap<>(), new HashMap<>(), "text nobody has".hashCode(), context, callback);
    notebook.processNote(noteId, note -> {
      assertEquals("agreed text", note.getParagraph(paragraphId).getText());
      assertEquals("title", note.getParagraph(paragraphId).getTitle());
      return null;
    });

    // clients that send no checksum keep the previous behaviour
    notebookService.updateParagraph(noteId, paragraphId, "no checksum", "text without checksum",
        new HashMap<>(), new HashMap<>(), context, callback);
    notebook.processNote(noteId, note -> {
      assertEquals("text without checksum", note.getParagraph(paragraphId).getText());
      return null;
    });
  }
}
