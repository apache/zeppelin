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

package org.apache.zeppelin.notebook.repo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.apache.commons.io.FileUtils;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars;
import org.apache.zeppelin.display.AngularObjectRegistryListener;
import org.apache.zeppelin.eventbus.EventBus;
import org.apache.zeppelin.eventbus.ZeppelinEventBus;
import org.apache.zeppelin.interpreter.InterpreterFactory;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcessListener;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.GsonNoteParser;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteEventListener;
import org.apache.zeppelin.notebook.NoteInfo;
import org.apache.zeppelin.notebook.NoteManager;
import org.apache.zeppelin.notebook.NoteParser;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.notebook.repo.mock.VFSNotebookRepoMock;
import org.apache.zeppelin.plugin.PluginManager;
import org.apache.zeppelin.storage.ConfigStorage;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.apache.zeppelin.user.Credentials;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.quartz.SchedulerException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

class NotebookRepoSyncTest {

  private File zeppelinHome;
  private ZeppelinConfiguration zConf;
  private NoteParser noteParser;
  private ConfigStorage storage;
  private PluginManager pluginManager;
  private File mainNotebookDir;
  private File secNotebookDir;
  private Notebook notebook;
  private NotebookRepoSync notebookRepoSync;
  private InterpreterFactory factory;
  private InterpreterSettingManager interpreterSettingManager;
  private Credentials credentials;
  private EventBus eventBus;
  private AuthenticationInfo anonymous;
  private NoteManager noteManager;
  private AuthorizationService authorizationService;
  private static final Logger LOGGER = LoggerFactory.getLogger(NotebookRepoSyncTest.class);

  @BeforeEach
  public void setUp() throws Exception {
    System.setProperty("zeppelin.isTest", "true");
    zeppelinHome = Files.createTempDirectory(this.getClass().getSimpleName()).toFile();
    File confDir = new File(zeppelinHome, "conf");
    confDir.mkdirs();
    String mainNotePath = zeppelinHome.getAbsolutePath() + "/notebook";
    String secNotePath = zeppelinHome.getAbsolutePath() + "/notebook_secondary";
    mainNotebookDir = new File(zeppelinHome, "notebook");
    secNotebookDir = new File(zeppelinHome, "notebook_secondary");
    mainNotebookDir.mkdirs();
    secNotebookDir.mkdirs();
    zConf = ZeppelinConfiguration.load();
    noteParser = new GsonNoteParser(zConf);
    storage = ConfigStorage.createConfigStorage(zConf);
    zConf.setProperty(ConfVars.ZEPPELIN_HOME.getVarName(), zeppelinHome.getAbsolutePath());
    zConf.setProperty(ConfVars.ZEPPELIN_NOTEBOOK_DIR.getVarName(), mainNotebookDir.getAbsolutePath());
    zConf.setProperty(ConfVars.ZEPPELIN_NOTEBOOK_STORAGE.getVarName(), "org.apache.zeppelin.notebook.repo.VFSNotebookRepo,org.apache.zeppelin.notebook.repo.mock.VFSNotebookRepoMock");
    zConf.setProperty(ConfVars.ZEPPELIN_NOTEBOOK_ONE_WAY_SYNC.getVarName(), "false");
    zConf.setProperty(ConfVars.ZEPPELIN_CONFIG_FS_DIR.getVarName(), zeppelinHome.getAbsolutePath() + "/conf");
    zConf.setProperty(ConfVars.ZEPPELIN_PLUGINS_DIR.getVarName(), new File("../../../plugins").getAbsolutePath());

    LOGGER.info("main Note dir : " + mainNotePath);
    LOGGER.info("secondary note dir : " + secNotePath);
    pluginManager = new PluginManager(zConf);
    interpreterSettingManager = new InterpreterSettingManager(zConf,
        mock(AngularObjectRegistryListener.class), mock(RemoteInterpreterProcessListener.class),
        storage, pluginManager);
    factory = new InterpreterFactory(interpreterSettingManager);

    notebookRepoSync = new NotebookRepoSync(pluginManager);
    notebookRepoSync.init(zConf, noteParser);
    noteManager = new NoteManager(notebookRepoSync, zConf);
    authorizationService = new AuthorizationService(noteManager, zConf, storage);
    credentials = new Credentials(zConf, storage);
    eventBus = new ZeppelinEventBus();
    notebook = new Notebook(zConf, authorizationService, notebookRepoSync, noteManager, factory, interpreterSettingManager, credentials, eventBus);
    anonymous = new AuthenticationInfo("anonymous");
  }

  @AfterEach
  public void tearDown() throws Exception {
    FileUtils.deleteDirectory(zeppelinHome);
    System.clearProperty("zeppelin.isTest");
  }

  @Test
  void testRepoCount() throws IOException {
    assertTrue(notebookRepoSync.getMaxRepoNum() >= notebookRepoSync.getRepoCount());
  }

  @Test
  void testSyncOnCreate() throws IOException {
    /* check that both storage systems are empty */
    assertTrue(notebookRepoSync.getRepoCount() > 1);
    assertEquals(0, notebookRepoSync.list(0, anonymous).size());
    assertEquals(0, notebookRepoSync.list(1, anonymous).size());

    /* create note */
    notebook.createNote("test", "", anonymous);

    // check that automatically saved on both storages
    assertEquals(1, notebookRepoSync.list(0, anonymous).size());
    assertEquals(1, notebookRepoSync.list(1, anonymous).size());
    assertEquals(notebookRepoSync.list(0, anonymous).get(0).getId(), notebookRepoSync.list(1, anonymous).get(0).getId());

    NoteInfo noteInfo = notebookRepoSync.list(0, null).get(0);
    notebook.removeNote(noteInfo.getId(), anonymous);
  }

  @Test
  void testSyncOnDelete() throws IOException {
    /* create note */
    assertTrue(notebookRepoSync.getRepoCount() > 1);
    assertEquals(0, notebookRepoSync.list(0, anonymous).size());
    assertEquals(0, notebookRepoSync.list(1, anonymous).size());

    notebook.createNote("test", "", anonymous);

    /* check that created in both storage systems */
    assertEquals(1, notebookRepoSync.list(0, anonymous).size());
    assertEquals(1, notebookRepoSync.list(1, anonymous).size());
    assertEquals(notebookRepoSync.list(0, anonymous).get(0).getId(), notebookRepoSync.list(1, anonymous).get(0).getId());

    /* remove Note */
    NoteInfo noteInfo = notebookRepoSync.list(0, null).get(0);
    notebook.removeNote(noteInfo.getId(), anonymous);

    /* check that deleted in both storages */
    assertEquals(0, notebookRepoSync.list(0, anonymous).size());
    assertEquals(0, notebookRepoSync.list(1, anonymous).size());

  }

  @Test
  void testSyncUpdateMain() throws IOException {

    /* create note */
    String noteId = notebook.createNote("/test", "test", anonymous);
    notebook.processNote(noteId,
      note -> {
        note.setInterpreterFactory(mock(InterpreterFactory.class));
        Paragraph p1 = note.addNewParagraph(AuthenticationInfo.ANONYMOUS);
        Map<String, Object> config = p1.getConfig();
        config.put("enabled", true);
        p1.setConfig(config);
        p1.setText("hello world");

        /* new paragraph exists in note instance */
        assertEquals(1, note.getParagraphs().size());
        return null;
      });

    /* new paragraph not yet saved into storages */
    assertEquals(0, notebookRepoSync.get(0,
        notebookRepoSync.list(0, anonymous).get(0).getId(),
        notebookRepoSync.list(0, anonymous).get(0).getPath(), anonymous).getParagraphs().size());
    assertEquals(0, notebookRepoSync.get(1,
        notebookRepoSync.list(1, anonymous).get(0).getId(),
        notebookRepoSync.list(1, anonymous).get(0).getPath(), anonymous).getParagraphs().size());

    /* save to storage under index 0 (first storage) */
    notebook.processNote(noteId,
      note -> {
        notebookRepoSync.save(0, note, anonymous);
        return null;
      });

    /* check paragraph saved to first storage */
    assertEquals(1, notebookRepoSync.get(0,
        notebookRepoSync.list(0, anonymous).get(0).getId(),
        notebookRepoSync.list(0, anonymous).get(0).getPath(),
        anonymous).getParagraphs().size());
    /* check paragraph isn't saved to second storage */
    assertEquals(0, notebookRepoSync.get(1,
        notebookRepoSync.list(1, anonymous).get(0).getId(),
        notebookRepoSync.list(0, anonymous).get(0).getPath(),
        anonymous).getParagraphs().size());
    /* apply sync */
    notebookRepoSync.sync(null);
    /* check whether added to second storage */
    assertEquals(1, notebookRepoSync.get(1,
        notebookRepoSync.list(1, anonymous).get(0).getId(),
        notebookRepoSync.list(1, anonymous).get(0).getPath(), anonymous).getParagraphs().size());
    /* check whether same paragraph id */
    notebook.processNote(noteId,
      note -> {
        Paragraph p1 = note.getParagraph(0);
        assertEquals(p1.getId(), notebookRepoSync.get(0,
          notebookRepoSync.list(0, anonymous).get(0).getId(),
          notebookRepoSync.list(0, anonymous).get(0).getPath(), anonymous).getLastParagraph().getId());
        assertEquals(p1.getId(), notebookRepoSync.get(1,
            notebookRepoSync.list(1, anonymous).get(0).getId(),
            notebookRepoSync.list(1, anonymous).get(0).getPath(), anonymous).getLastParagraph().getId());
        notebookRepoSync.remove(note.getId(), note.getPath(), anonymous);
        return null;
      });

  }

  @Test
  void testSyncOnReloadedList() throws Exception {
    /* check that both storage repos are empty */
    assertTrue(notebookRepoSync.getRepoCount() > 1);
    assertEquals(0, notebookRepoSync.list(0, anonymous).size());
    assertEquals(0, notebookRepoSync.list(1, anonymous).size());

    File srcDir = new File("src/test/resources/notebook");
    File destDir = secNotebookDir;

    /* copy manually new notebook into secondary storage repo and check repos */
    try {
      FileUtils.copyDirectory(srcDir, destDir);
    } catch (IOException e) {
      LOGGER.error(e.toString(), e);
    }

    assertEquals(0, notebookRepoSync.list(0, anonymous).size());
    assertEquals(2, notebookRepoSync.list(1, anonymous).size());

    // After reloading notebooks repos should be synchronized
    notebook.reloadAllNotes(anonymous);
    assertEquals(2, notebookRepoSync.list(0, anonymous).size());
    assertEquals(2, notebookRepoSync.list(1, anonymous).size());
  }

  @Test
  void testOneWaySyncOnReloadedList() throws IOException, SchedulerException {
    zConf.setProperty(ConfVars.ZEPPELIN_NOTEBOOK_DIR.getVarName(),
        mainNotebookDir.getAbsolutePath());
    zConf.setProperty(ConfVars.ZEPPELIN_NOTEBOOK_ONE_WAY_SYNC.getVarName(), "true");

    notebookRepoSync = new NotebookRepoSync(pluginManager);
    notebookRepoSync.init(zConf, noteParser);
    notebook = new Notebook(zConf, mock(AuthorizationService.class), notebookRepoSync, new NoteManager(notebookRepoSync, zConf), factory, interpreterSettingManager, credentials, null);

    // check that both storage repos are empty
    assertTrue(notebookRepoSync.getRepoCount() > 1);
    assertEquals(0, notebookRepoSync.list(0, null).size());
    assertEquals(0, notebookRepoSync.list(1, null).size());

    File srcDir = new File("src/test/resources/notebook");
    File destDir = secNotebookDir;

    /* copy manually new notebook into secondary storage repo and check repos */
    try {
      FileUtils.copyDirectory(srcDir, destDir);
    } catch (IOException e) {
      LOGGER.error(e.toString(), e);
    }
    assertEquals(0, notebookRepoSync.list(0, null).size());
    assertEquals(2, notebookRepoSync.list(1, null).size());

    // after reloading the notebook should be wiped from secondary storage
    notebook.reloadAllNotes(null);
    assertEquals(0, notebookRepoSync.list(0, null).size());
    assertEquals(0, notebookRepoSync.list(1, null).size());

    destDir = mainNotebookDir;

    // copy manually new notebook into primary storage repo and check repos
    try {
      FileUtils.copyDirectory(srcDir, destDir);
    } catch (IOException e) {
      LOGGER.error(e.toString(), e);
    }
    assertEquals(2, notebookRepoSync.list(0, null).size());
    assertEquals(0, notebookRepoSync.list(1, null).size());

    // after reloading notebooks repos should be synchronized
    notebook.reloadAllNotes(null);
    assertEquals(2, notebookRepoSync.list(0, null).size());
    assertEquals(2, notebookRepoSync.list(1, null).size());
  }

  @Test
  void testCheckpointOneStorage() throws IOException, SchedulerException {
    zConf.setProperty(ConfVars.ZEPPELIN_NOTEBOOK_STORAGE.getVarName(),
        "org.apache.zeppelin.notebook.repo.GitNotebookRepo");

    NotebookRepoSync vRepoSync = new NotebookRepoSync(pluginManager);
    vRepoSync.init(zConf, noteParser);
    Notebook vNotebookSync = new Notebook(zConf, mock(AuthorizationService.class), vRepoSync,
        new NoteManager(vRepoSync, zConf), factory, interpreterSettingManager, credentials, null);

    // one git versioned storage initialized
    assertEquals(1, vRepoSync.getRepoCount());
    assertTrue(vRepoSync.getRepo(0) instanceof GitNotebookRepo);

    GitNotebookRepo gitRepo = (GitNotebookRepo) vRepoSync.getRepo(0);

    // no notes
    assertEquals(0, vRepoSync.list(anonymous).size());
    // create note
    String noteIdTmp = vNotebookSync.createNote("/test", "test", anonymous);
    System.out.println(noteIdTmp);
    Note note = vNotebookSync.processNote(noteIdTmp,
      noteTmp -> {
        return noteTmp;
    });
    assertEquals(1, vRepoSync.list(anonymous).size());
    System.out.println(note);

    NoteInfo noteInfo = vRepoSync.list(anonymous).values().iterator().next();
    String noteId = noteInfo.getId();
    String notePath = noteInfo.getPath();
    // first checkpoint
    vRepoSync.checkpoint(noteId, notePath, "checkpoint message", anonymous);
    int vCount = gitRepo.revisionHistory(noteId, notePath, anonymous).size();
    assertEquals(1, vCount);

    note.setInterpreterFactory(mock(InterpreterFactory.class));
    Paragraph p = note.addNewParagraph(AuthenticationInfo.ANONYMOUS);
    Map<String, Object> config = p.getConfig();
    config.put("enabled", true);
    p.setConfig(config);
    p.setText("%md checkpoint test");

    // save and checkpoint again
    vRepoSync.save(note, anonymous);
    vRepoSync.checkpoint(noteId, notePath, "checkpoint message 2", anonymous);
    assertEquals(vCount + 1, gitRepo.revisionHistory(noteId, notePath, anonymous).size());
    notebookRepoSync.remove(note.getId(), note.getPath(), anonymous);
  }

  @Test
  void testSyncWithAcl() throws IOException {
    /* scenario 1 - note exists with acl on main storage */
    AuthenticationInfo user1 = new AuthenticationInfo("user1");
    String noteId = notebook.createNote("/test", "test", user1);
    notebook.processNote(noteId,
      note -> {
        assertEquals(0, note.getParagraphs().size());
        return null;
      });

    // saved on both storages
    assertEquals(1, notebookRepoSync.list(0, null).size());
    assertEquals(1, notebookRepoSync.list(1, null).size());

    /* check that user1 is the only owner */
    Set<String> entity = new HashSet<String>();
    entity.add(user1.getUser());
    assertEquals(true, authorizationService.isOwner(noteId, entity));
    assertEquals(1, authorizationService.getOwners(noteId).size());
    assertEquals(0, authorizationService.getReaders(noteId).size());
    assertEquals(0, authorizationService.getRunners(noteId).size());
    assertEquals(0, authorizationService.getWriters(noteId).size());

    /* update note and save on secondary storage */
    notebook.processNote(noteId,
      note -> {
        note.setInterpreterFactory(mock(InterpreterFactory.class));
        Paragraph p1 = note.addNewParagraph(AuthenticationInfo.ANONYMOUS);
        p1.setText("hello world");
        assertEquals(1, note.getParagraphs().size());
        notebookRepoSync.save(1, note, null);
        return null;
      });


    /* check paragraph isn't saved into first storage */
    assertEquals(0, notebookRepoSync.get(0,
        notebookRepoSync.list(0, null).get(0).getId(),
        notebookRepoSync.list(0, null).get(0).getPath(), null).getParagraphs().size());
    /* check paragraph is saved into second storage */
    assertEquals(1, notebookRepoSync.get(1,
        notebookRepoSync.list(1, null).get(0).getId(),
        notebookRepoSync.list(1, null).get(0).getPath(), null).getParagraphs().size());

    /* now sync by user1 */
    notebookRepoSync.sync(user1);

    /* check that note updated and acl are same on main storage*/
    assertEquals(1, notebookRepoSync.get(0,
        notebookRepoSync.list(0, null).get(0).getId(),
        notebookRepoSync.list(0, null).get(0).getPath(), null).getParagraphs().size());
    assertEquals(true, authorizationService.isOwner(noteId, entity));
    assertEquals(1, authorizationService.getOwners(noteId).size());
    assertEquals(0, authorizationService.getReaders(noteId).size());
    assertEquals(0, authorizationService.getRunners(noteId).size());
    assertEquals(0, authorizationService.getWriters(noteId).size());

    /* scenario 2 - note doesn't exist on main storage */
    /* remove from main storage */
    notebook.processNote(noteId,
      note -> {
        notebookRepoSync.remove(0, noteId, note.getPath(), user1);
        return null;
      });
    assertEquals(0, notebookRepoSync.list(0, null).size());
    assertEquals(1, notebookRepoSync.list(1, null).size());

    /* now sync - should bring note from secondary storage with added acl */
    notebookRepoSync.sync(user1);
    assertEquals(1, notebookRepoSync.list(0, null).size());
    assertEquals(1, notebookRepoSync.list(1, null).size());
    assertEquals(1, authorizationService.getOwners(noteId).size());
    assertEquals(0, authorizationService.getReaders(noteId).size());
    assertEquals(0, authorizationService.getRunners(noteId).size());
    assertEquals(0, authorizationService.getWriters(noteId).size());
  }

  @Test
  void testRemoveFailureInSecondaryRepoIsRetryable() throws IOException {
    NotebookRepo primaryRepo = mock(NotebookRepo.class);
    NotebookRepo secondaryRepo = mock(NotebookRepo.class);
    doThrow(new IOException("secondary remove failed"))
        .doNothing()
        .when(secondaryRepo).remove("noteId", "notePath", anonymous);

    try (NotebookRepoSync repoSync = newSyncWithRepos(primaryRepo, secondaryRepo)) {
      Map<String, NoteInfo> secondaryNotes = new HashMap<>();
      secondaryNotes.put("noteId", mock(NoteInfo.class));
      when(secondaryRepo.list(any())).thenReturn(secondaryNotes);
      assertThrows(IOException.class,
          () -> repoSync.remove("noteId", "notePath", anonymous));

      // Notes are loaded from the primary repository, so it keeps the note until the
      // secondary repository has removed it.
      verify(primaryRepo, never()).remove("noteId", "notePath", anonymous);

      repoSync.remove("noteId", "notePath", anonymous);

      verify(secondaryRepo, times(2)).remove("noteId", "notePath", anonymous);
      verify(primaryRepo, times(1)).remove("noteId", "notePath", anonymous);
    }
  }

  @Test
  void testSecondaryRemoveFailureRetainsNoteAndAuthorizationForRetry() throws Exception {
    NotebookRepo primaryRepo = mock(NotebookRepo.class);
    NotebookRepo secondaryRepo = mock(NotebookRepo.class);

    try (NotebookRepoSync repoSync = newSyncWithRepos(primaryRepo, secondaryRepo)) {
      NoteManager retryNoteManager = new NoteManager(repoSync, zConf);
      AuthorizationService retryAuthorization =
          new AuthorizationService(retryNoteManager, zConf, storage);
      Notebook retryNotebook = new Notebook(
          zConf, retryAuthorization, repoSync, retryNoteManager, factory,
          interpreterSettingManager, credentials, new ZeppelinEventBus());
      AuthenticationInfo creator = new AuthenticationInfo("user1");
      String noteId = retryNotebook.createNote("secondary-remove-retry", "", creator);
      Note note = retryNotebook.processNote(noteId, current -> current);
      doThrow(new IOException("secondary remove failed"))
          .doNothing()
          .when(secondaryRepo).remove(noteId, note.getPath(), creator);
      Map<String, NoteInfo> secondaryNotes = new HashMap<>();
      secondaryNotes.put(noteId, mock(NoteInfo.class));
      when(secondaryRepo.list(any())).thenReturn(secondaryNotes);

      assertThrows(IOException.class, () -> retryNotebook.removeNote(noteId, creator));

      assertFalse(note.isRemoved());
      assertTrue(retryNoteManager.getNotesInfo().containsKey(noteId));
      assertTrue(retryAuthorization.hasNoteAuth(noteId));
      assertTrue(retryAuthorization.getOwners(noteId).contains("user1"));
      assertTrue(storage.loadNotebookAuthorization().getAuthInfo().containsKey(noteId));

      retryNotebook.removeNote(noteId, creator);

      assertFalse(retryNoteManager.getNotesInfo().containsKey(noteId));
      assertFalse(retryAuthorization.hasNoteAuth(noteId));
      assertFalse(storage.loadNotebookAuthorization().getAuthInfo().containsKey(noteId));
      verify(primaryRepo, times(1)).remove(noteId, note.getPath(), creator);
      verify(secondaryRepo, times(2)).remove(noteId, note.getPath(), creator);
    }
  }

  @Test
  void testRemoveFailsWhenPrimaryRepoFails() throws IOException {
    NotebookRepo primaryRepo = mock(NotebookRepo.class);
    NotebookRepo secondaryRepo = mock(NotebookRepo.class);
    doThrow(new IOException("primary remove failed"))
        .doNothing()
        .when(primaryRepo).remove("noteId", "notePath", anonymous);
    doNothing()
        .doThrow(new IOException("secondary note is already absent"))
        .when(secondaryRepo).remove("noteId", "notePath", anonymous);

    try (NotebookRepoSync repoSync = newSyncWithRepos(primaryRepo, secondaryRepo)) {
      Map<String, NoteInfo> primaryNotes = new HashMap<>();
      primaryNotes.put("noteId", mock(NoteInfo.class));
      when(primaryRepo.list(any())).thenReturn(primaryNotes);
      // primary storage failure must propagate the exception
      assertThrows(IOException.class,
          () -> repoSync.remove("noteId", "notePath", anonymous));

      verify(primaryRepo, times(1)).remove("noteId", "notePath", anonymous);
      verify(secondaryRepo, times(1)).remove("noteId", "notePath", anonymous);

      // The secondary reports an already-absent error on retry. NotebookRepoSync confirms
      // absence and still reaches the unfinished primary repository.
      repoSync.remove("noteId", "notePath", anonymous);

      verify(primaryRepo, times(2)).remove("noteId", "notePath", anonymous);
      verify(secondaryRepo, times(2)).remove("noteId", "notePath", anonymous);
    }
  }

  @Test
  void testRemoveAfterReloadKeepsAuthorizationUntilEveryStorageRemovedNote() throws Exception {
    VFSNotebookRepo primaryRepo = new VFSNotebookRepo();
    FailingRemoveVFSNotebookRepo secondaryRepo = new FailingRemoveVFSNotebookRepo();

    try (NotebookRepoSync repoSync = newSyncWithStorages(primaryRepo, secondaryRepo)) {
      NoteManager retryNoteManager = new NoteManager(repoSync, zConf);
      AuthorizationService retryAuthorization =
          new AuthorizationService(retryNoteManager, zConf, storage);
      Notebook retryNotebook = new Notebook(
          zConf, retryAuthorization, repoSync, retryNoteManager, factory,
          interpreterSettingManager, credentials, new ZeppelinEventBus());
      AuthenticationInfo creator = new AuthenticationInfo("user1");
      String noteId = retryNotebook.createNote("reload-after-partial-remove", "", creator);

      secondaryRepo.failRemove = true;
      assertThrows(IOException.class, () -> retryNotebook.removeNote(noteId, creator));
      assertTrue(secondaryRepo.list(creator).containsKey(noteId));

      // A reload rebuilds the note tree from the primary storage and then syncs the storages.
      retryNotebook.reloadAllNotes(creator);
      assertTrue(primaryRepo.list(creator).containsKey(noteId));

      // The note is still stored, so a retry must fail instead of dropping the authorization.
      assertThrows(IOException.class, () -> retryNotebook.removeNote(noteId, creator));
      assertTrue(secondaryRepo.list(creator).containsKey(noteId));
      assertTrue(retryAuthorization.getOwners(noteId).contains("user1"));
      assertTrue(storage.loadNotebookAuthorization().getAuthInfo().containsKey(noteId));

      secondaryRepo.failRemove = false;
      retryNotebook.removeNote(noteId, creator);

      assertFalse(primaryRepo.list(creator).containsKey(noteId));
      assertFalse(secondaryRepo.list(creator).containsKey(noteId));
      assertFalse(retryAuthorization.hasNoteAuth(noteId));
      assertFalse(storage.loadNotebookAuthorization().getAuthInfo().containsKey(noteId));

      // Nothing is left for a later reload to bring back without its authorization.
      retryNotebook.reloadAllNotes(creator);
      assertFalse(retryNotebook.containsNoteById(noteId));
    }
  }

  @Test
  void testRemoveRetryAfterCacheEvictionLoadsNoteAgain() throws Exception {
    zConf.setProperty(ConfVars.ZEPPELIN_NOTE_CACHE_THRESHOLD.getVarName(), "1");
    VFSNotebookRepo primaryRepo = new VFSNotebookRepo();
    FailingRemoveVFSNotebookRepo secondaryRepo = new FailingRemoveVFSNotebookRepo();

    try (NotebookRepoSync repoSync = newSyncWithStorages(primaryRepo, secondaryRepo)) {
      NoteManager retryNoteManager = new NoteManager(repoSync, zConf);
      AuthorizationService retryAuthorization =
          new AuthorizationService(retryNoteManager, zConf, storage);
      Notebook retryNotebook = new Notebook(
          zConf, retryAuthorization, repoSync, retryNoteManager, factory,
          interpreterSettingManager, credentials, new ZeppelinEventBus());
      NoteEventListener listener = mock(NoteEventListener.class);
      retryNotebook.addNotebookEventListener(listener);
      AuthenticationInfo creator = new AuthenticationInfo("user1");
      String noteId = retryNotebook.createNote("evicted-after-partial-remove", "", creator);

      secondaryRepo.failRemove = true;
      assertThrows(IOException.class, () -> retryNotebook.removeNote(noteId, creator));

      // Another note takes the only cache slot, so a retry has to load the note again.
      String otherNoteId = retryNotebook.createNote("evicts-the-pending-note", "", creator);
      assertEquals(1, retryNoteManager.getCacheSize());
      assertTrue(retryNotebook.containsNoteById(noteId));

      // While the secondary storage keeps failing, the note and its authorization stay.
      assertThrows(IOException.class, () -> retryNotebook.removeNote(noteId, creator));
      assertTrue(retryNotebook.containsNoteById(noteId));
      assertTrue(retryAuthorization.getOwners(noteId).contains("user1"));
      assertTrue(storage.loadNotebookAuthorization().getAuthInfo().containsKey(noteId));

      // Evict the note once more, so that the final retry starts without a cached copy too.
      retryNotebook.processNote(otherNoteId, note -> note);
      assertEquals(1, retryNoteManager.getCacheSize());

      secondaryRepo.failRemove = false;
      retryNotebook.removeNote(noteId, creator);

      assertFalse(retryNotebook.containsNoteById(noteId));
      assertFalse(primaryRepo.list(creator).containsKey(noteId));
      assertFalse(secondaryRepo.list(creator).containsKey(noteId));
      assertFalse(retryAuthorization.hasNoteAuth(noteId));
      assertFalse(storage.loadNotebookAuthorization().getAuthInfo().containsKey(noteId));
      // The retry removed a loaded note, so the listeners that keep data per note were told.
      verify(listener).onNoteRemove(argThat(note -> noteId.equals(note.getId())), eq(creator));
      assertTrue(retryNotebook.containsNoteById(otherNoteId));
    }
  }

  /**
   * Builds a NotebookRepoSync over two real storages, so that a removal leaves behind exactly
   * what each storage really holds.
   */
  private NotebookRepoSync newSyncWithStorages(NotebookRepo primaryRepo,
      NotebookRepo secondaryRepo) throws IOException {
    PluginManager mockPluginManager = mock(PluginManager.class);
    when(mockPluginManager.loadNotebookRepo("primaryRepo")).thenReturn(primaryRepo);
    when(mockPluginManager.loadNotebookRepo("secondaryRepo")).thenReturn(secondaryRepo);

    zConf.setProperty(ConfVars.ZEPPELIN_NOTEBOOK_STORAGE.getVarName(),
        "primaryRepo,secondaryRepo");
    NotebookRepoSync repoSync = new NotebookRepoSync(mockPluginManager);
    repoSync.init(zConf, noteParser);
    return repoSync;
  }

  /** Secondary storage that keeps its notes while removal is failing. */
  private static class FailingRemoveVFSNotebookRepo extends VFSNotebookRepoMock {
    private boolean failRemove;

    @Override
    public void remove(String noteId, String notePath, AuthenticationInfo subject)
        throws IOException {
      if (failRemove) {
        throw new IOException("Injected secondary remove failure");
      }
      super.remove(noteId, notePath, subject);
    }
  }

  /**
   * Builds a NotebookRepoSync backed by the two given repos, injected through a mocked
   * PluginManager so the real init() path is exercised without touching internal fields.
   */
  private NotebookRepoSync newSyncWithRepos(NotebookRepo primaryRepo, NotebookRepo secondaryRepo)
      throws IOException {
    PluginManager mockPluginManager = mock(PluginManager.class);
    when(mockPluginManager.loadNotebookRepo("primaryRepo")).thenReturn(primaryRepo);
    when(mockPluginManager.loadNotebookRepo("secondaryRepo")).thenReturn(secondaryRepo);
    // list() is queried during the init-time anonymous sync; keep it a no-op
    when(primaryRepo.list(any())).thenReturn(new HashMap<>());
    when(secondaryRepo.list(any())).thenReturn(new HashMap<>());

    zConf.setProperty(ConfVars.ZEPPELIN_NOTEBOOK_STORAGE.getVarName(),
        "primaryRepo,secondaryRepo");
    NotebookRepoSync repoSync = new NotebookRepoSync(mockPluginManager);
    repoSync.init(zConf, noteParser);
    return repoSync;
  }
}
