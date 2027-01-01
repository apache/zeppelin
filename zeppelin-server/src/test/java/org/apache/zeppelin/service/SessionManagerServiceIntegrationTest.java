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

import org.apache.zeppelin.common.SessionInfo;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.AbstractInterpreterTest;
import org.apache.zeppelin.interpreter.ExecutionContext;
import org.apache.zeppelin.interpreter.Interpreter;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteManager;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.notebook.repo.InMemoryNotebookRepo;
import org.apache.zeppelin.notebook.scheduler.SchedulerService;
import org.apache.zeppelin.scheduler.ExecutorFactory;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.apache.zeppelin.user.Credentials;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionManagerServiceIntegrationTest extends AbstractInterpreterTest {

  @AfterEach
  void stopSessionChecker() {
    ExecutorFactory.singleton().shutdown("Session-Checker-Executor");
  }

  @Test
  void expiredZSessionCleanupDoesNotCloseOrdinaryInterpreterGroup() throws Exception {
    String ownerName = "owner";
    AuthenticationInfo owner = new AuthenticationInfo(ownerName);
    String ordinaryNoteId = notebook.createNote("/ordinary", owner);
    InterpreterSetting interpreterSetting = interpreterSettingManager.getByName("test");
    interpreterSetting.getOption().setPerUser("isolated");
    interpreterSetting.getOption().setPerNote("shared");

    Interpreter ordinaryInterpreter =
        interpreterSetting.getDefaultInterpreter(ownerName, ordinaryNoteId);
    ManagedInterpreterGroup ordinaryGroup =
        (ManagedInterpreterGroup) ordinaryInterpreter.getInterpreterGroup();
    RemoteInterpreterProcess ordinaryProcess = mock(RemoteInterpreterProcess.class);
    setRemoteInterpreterProcess(ordinaryGroup, ordinaryProcess);

    zConf.setProperty(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL.getVarName(), "3600000");
    SessionManagerService sessionManager =
        new SessionManagerService(notebook, interpreterSettingManager, zConf);
    SessionInfo session = sessionManager.createSession("test", owner);
    Note sessionNote = notebook.processNote(session.getNoteId(), note -> note);
    ExecutionContext sessionContext = sessionNote.getExecutionContext();
    sessionContext.setUser(ownerName);
    sessionContext.setInterpreterGroupId(session.getSessionId());
    Interpreter sessionInterpreter = interpreterSetting.getDefaultInterpreter(sessionContext);
    ManagedInterpreterGroup sessionGroup =
        (ManagedInterpreterGroup) sessionInterpreter.getInterpreterGroup();
    RemoteInterpreterProcess sessionProcess = mock(RemoteInterpreterProcess.class);
    when(sessionProcess.isRunning()).thenReturn(true, false);
    setRemoteInterpreterProcess(sessionGroup, sessionProcess);

    Paragraph sessionParagraph = sessionNote.addNewParagraph(owner);
    sessionParagraph.setInterpreter(sessionInterpreter);
    Paragraph ordinaryParagraph = sessionNote.addNewParagraph(owner);
    ordinaryParagraph.setInterpreter(ordinaryInterpreter);
    sessionContext.setInterpreterGroupId(null);

    assertNotSame(ordinaryGroup, sessionGroup);
    assertEquals("RUNNING",
        sessionManager.getSessionInfo(session.getSessionId(), owner).getState());

    sessionManager.checkSessions();

    assertNull(interpreterSettingManager.getInterpreterGroupById(
        "test", session.getSessionId()));
    assertFalse(interpreterSetting.getAllInterpreterGroups().contains(sessionGroup));
    assertTrue(interpreterSetting.getAllInterpreterGroups().contains(ordinaryGroup));
    assertSame(ordinaryGroup,
        interpreterSetting.getInterpreterGroup(ownerName, ordinaryNoteId));
    assertSame(ordinaryProcess, ordinaryGroup.getRemoteInterpreterProcess());
    assertEquals(1, ordinaryGroup.getSessionNum());
    assertTrue(notebook.containsNoteById(ordinaryNoteId));
    assertFalse(notebook.containsNoteById(session.getNoteId()));
    assertNull(sessionManager.getSessionInfo(session.getSessionId(), owner));
    verify(sessionProcess).stop();
    verify(ordinaryProcess, never()).stop();
  }

  @Test
  void expiredSessionRetriesBackingNoteRemovalAfterRepositoryFailure() throws Exception {
    String ownerName = "owner";
    AuthenticationInfo owner = new AuthenticationInfo(ownerName);
    FailOnceRemoveNotebookRepo repo = new FailOnceRemoveNotebookRepo();
    NoteManager retryNoteManager = new NoteManager(repo, zConf);
    AuthorizationService retryAuthorizationService =
        new AuthorizationService(retryNoteManager, zConf, storage);
    Notebook retryNotebook = new Notebook(zConf, retryAuthorizationService, repo,
        retryNoteManager, interpreterFactory, interpreterSettingManager,
        new Credentials(zConf, storage), eventBus);
    interpreterSettingManager.setNotebook(retryNotebook);

    zConf.setProperty(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL.getVarName(), "3600000");
    SessionManagerService sessionManager =
        new SessionManagerService(retryNotebook, interpreterSettingManager, zConf);
    SessionInfo session = sessionManager.createSession("test", owner);
    Note sessionNote = retryNotebook.processNote(session.getNoteId(), note -> note);
    ExecutionContext sessionContext = sessionNote.getExecutionContext();
    sessionContext.setUser(ownerName);
    sessionContext.setInterpreterGroupId(session.getSessionId());
    InterpreterSetting interpreterSetting = interpreterSettingManager.getByName("test");
    Interpreter sessionInterpreter = interpreterSetting.getDefaultInterpreter(sessionContext);
    ManagedInterpreterGroup sessionGroup =
        (ManagedInterpreterGroup) sessionInterpreter.getInterpreterGroup();
    RemoteInterpreterProcess sessionProcess = mock(RemoteInterpreterProcess.class);
    when(sessionProcess.isRunning()).thenReturn(true, false);
    setRemoteInterpreterProcess(sessionGroup, sessionProcess);
    Paragraph sessionParagraph = sessionNote.addNewParagraph(owner);
    sessionParagraph.setInterpreter(sessionInterpreter);

    assertEquals("RUNNING",
        sessionManager.getSessionInfo(session.getSessionId(), owner).getState());

    sessionManager.checkSessions();

    assertEquals(1, repo.removeAttempts.get());
    assertTrue(retryNotebook.containsNoteById(session.getNoteId()));
    assertEquals("STOPPED",
        sessionManager.getSessionInfo(session.getSessionId(), owner).getState());

    sessionManager.checkSessions();

    assertEquals(2, repo.removeAttempts.get());
    assertFalse(retryNotebook.containsNoteById(session.getNoteId()));
    assertNull(sessionManager.getSessionInfo(session.getSessionId(), owner));
    verify(sessionProcess, times(1)).stop();
  }

  @Test
  void qualifiedSelectorCleanupUsesResolvedInterpreterSetting() throws Exception {
    String ownerName = "owner";
    AuthenticationInfo owner = new AuthenticationInfo(ownerName);
    zConf.setProperty(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL.getVarName(), "3600000");
    SessionManagerService sessionManager =
        new SessionManagerService(notebook, interpreterSettingManager, zConf);
    SessionInfo session = sessionManager.createSession("test.echo", owner);
    Note sessionNote = notebook.processNote(session.getNoteId(), note -> note);
    Paragraph sessionParagraph = sessionNote.addNewParagraph(owner);
    runParagraph(sessionNote, sessionParagraph, "%test.echo hello",
        session.getSessionId(), owner);
    Interpreter sessionInterpreter = sessionParagraph.getInterpreter();
    ManagedInterpreterGroup sessionGroup =
        (ManagedInterpreterGroup) sessionInterpreter.getInterpreterGroup();
    RemoteInterpreterProcess sessionProcess = mock(RemoteInterpreterProcess.class);
    when(sessionProcess.isRunning()).thenReturn(true);
    setRemoteInterpreterProcess(sessionGroup, sessionProcess);

    runParagraph(sessionNote, sessionParagraph, "%test.echo ordinary", null, owner);
    ManagedInterpreterGroup ordinaryGroup =
        (ManagedInterpreterGroup) sessionParagraph.getInterpreter().getInterpreterGroup();
    RemoteInterpreterProcess ordinaryProcess = mock(RemoteInterpreterProcess.class);
    setRemoteInterpreterProcess(ordinaryGroup, ordinaryProcess);
    assertNotSame(sessionGroup, ordinaryGroup);
    assertEquals(session.getSessionId(), sessionParagraph.getSessionInterpreterGroupId());
    assertEquals(sessionGroup.getLifecycleId(),
        sessionParagraph.getSessionInterpreterGroupLifecycleId());
    notebook.saveNote(sessionNote, owner);

    Note reloadedSessionNote = noteParser.fromJson(
        session.getNoteId(), noteParser.toJson(sessionNote));
    assertNotSame(sessionNote, reloadedSessionNote);
    Paragraph reloadedParagraph = reloadedSessionNote.getParagraph(sessionParagraph.getId());
    assertNull(reloadedParagraph.getInterpreter());
    assertEquals("anonymous", reloadedParagraph.getUser());
    assertEquals(session.getSessionId(), reloadedParagraph.getSessionInterpreterGroupId());
    assertEquals("test", reloadedParagraph.getSessionInterpreterSettingName());
    assertEquals(sessionGroup.getLifecycleId(),
        reloadedParagraph.getSessionInterpreterGroupLifecycleId());

    assertEquals("test.echo", session.getInterpreter());
    assertEquals("RUNNING",
        sessionManager.getSessionInfo(session.getSessionId(), owner).getState());
    assertSame(sessionGroup, interpreterSettingManager.getInterpreterGroupById(
        "test", session.getSessionId()));

    assertTrue(sessionManager.stopSession(session.getSessionId(), owner));

    assertNull(interpreterSettingManager.getInterpreterGroupById(
        "test", session.getSessionId()));
    assertTrue(interpreterSettingManager.getInterpreterSettingByName("test")
        .getAllInterpreterGroups().contains(ordinaryGroup));
    assertFalse(interpreterSettingManager.getInterpreterSettingByName("test")
        .getAllInterpreterGroups().contains(sessionGroup));
    assertFalse(notebook.containsNoteById(session.getNoteId()));
    assertNull(sessionManager.getSessionInfo(session.getSessionId(), owner));
    verify(sessionProcess).stop();
    verify(ordinaryProcess, never()).stop();
  }

  @Test
  void qualifiedSelectorDoesNotClaimSameIdGroupBeforeExecution() throws Exception {
    String ownerName = "owner";
    AuthenticationInfo owner = new AuthenticationInfo(ownerName);
    zConf.setProperty(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL.getVarName(), "3600000");
    SessionManagerService sessionManager =
        new SessionManagerService(notebook, interpreterSettingManager, zConf);
    SessionInfo session = sessionManager.createSession("test.echo", owner);
    InterpreterSetting setting = interpreterSettingManager.getByName("test");
    ExecutionContext decoyContext =
        new ExecutionContext(ownerName, session.getNoteId(), "test");
    decoyContext.setInterpreterGroupId(session.getSessionId());
    ManagedInterpreterGroup decoyGroup = (ManagedInterpreterGroup)
        setting.getDefaultInterpreter(decoyContext).getInterpreterGroup();
    RemoteInterpreterProcess decoyProcess = mock(RemoteInterpreterProcess.class);
    setRemoteInterpreterProcess(decoyGroup, decoyProcess);

    assertNull(sessionManager.getSessionInfo(session.getSessionId(), owner).getState());
    assertTrue(sessionManager.stopSession(session.getSessionId(), owner));

    assertSame(decoyGroup,
        interpreterSettingManager.getInterpreterGroupById("test", session.getSessionId()));
    verify(decoyProcess, never()).stop();
  }

  @Test
  void unqualifiedSelectorCleanupUsesBackingNoteDefaultSetting() throws Exception {
    String ownerName = "owner";
    AuthenticationInfo owner = new AuthenticationInfo(ownerName);
    zConf.setProperty(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL.getVarName(), "3600000");
    SessionManagerService sessionManager =
        new SessionManagerService(notebook, interpreterSettingManager, zConf);
    SessionInfo session = sessionManager.createSession("double_echo", owner);
    Note sessionNote = notebook.processNote(session.getNoteId(), note -> note);
    assertEquals("test", sessionNote.getDefaultInterpreterGroup());

    InterpreterSetting decoySetting = interpreterSettingManager.getByName("test");
    ExecutionContext decoyContext =
        new ExecutionContext(ownerName, session.getNoteId(), "test");
    decoyContext.setInterpreterGroupId(session.getSessionId());
    Interpreter decoyInterpreter = decoySetting.getDefaultInterpreter(decoyContext);
    ManagedInterpreterGroup decoyGroup =
        (ManagedInterpreterGroup) decoyInterpreter.getInterpreterGroup();
    RemoteInterpreterProcess decoyProcess = mock(RemoteInterpreterProcess.class);
    setRemoteInterpreterProcess(decoyGroup, decoyProcess);

    // A status read before the ZSession paragraph binds must not claim an unrelated same-ID group.
    assertNull(sessionManager.getSessionInfo(session.getSessionId(), owner).getState());

    sessionNote.setDefaultInterpreterGroup("test2");
    notebook.saveNote(sessionNote, owner);

    Paragraph sessionParagraph = sessionNote.addNewParagraph(owner);
    runParagraph(sessionNote, sessionParagraph, "%double_echo hello",
        session.getSessionId(), owner);
    Interpreter sessionInterpreter = sessionParagraph.getInterpreter();
    ManagedInterpreterGroup sessionGroup =
        (ManagedInterpreterGroup) sessionInterpreter.getInterpreterGroup();
    RemoteInterpreterProcess sessionProcess = mock(RemoteInterpreterProcess.class);
    when(sessionProcess.isRunning()).thenReturn(true);
    setRemoteInterpreterProcess(sessionGroup, sessionProcess);

    assertEquals("double_echo", session.getInterpreter());
    assertSame(sessionGroup, interpreterSettingManager.getInterpreterGroupById(
        "test2", session.getSessionId()));
    assertSame(decoyGroup, interpreterSettingManager.getInterpreterGroupById(
        "test", session.getSessionId()));
    Note reloadedSessionNote = noteParser.fromJson(
        session.getNoteId(), noteParser.toJson(sessionNote));
    assertNotSame(sessionNote, reloadedSessionNote);
    Paragraph reloadedParagraph = reloadedSessionNote.getParagraph(sessionParagraph.getId());
    assertNull(reloadedParagraph.getInterpreter());
    assertEquals("anonymous", reloadedParagraph.getUser());
    assertEquals(session.getSessionId(), reloadedParagraph.getSessionInterpreterGroupId());
    assertEquals("test2", reloadedParagraph.getSessionInterpreterSettingName());
    assertEquals(sessionGroup.getLifecycleId(),
        reloadedParagraph.getSessionInterpreterGroupLifecycleId());

    assertEquals("RUNNING",
        sessionManager.getSessionInfo(session.getSessionId(), owner).getState());

    assertTrue(sessionManager.stopSession(session.getSessionId(), owner));

    assertNull(interpreterSettingManager.getInterpreterGroupById(
        "test2", session.getSessionId()));
    assertSame(decoyGroup, interpreterSettingManager.getInterpreterGroupById(
        "test", session.getSessionId()));
    assertFalse(notebook.containsNoteById(session.getNoteId()));
    assertNull(sessionManager.getSessionInfo(session.getSessionId(), owner));
    verify(sessionProcess).stop();
    verify(decoyProcess, never()).stop();
  }

  @Test
  void retiredSessionGroupBindingAdvancesToTheReplacement() throws Exception {
    String ownerName = "owner";
    AuthenticationInfo owner = new AuthenticationInfo(ownerName);
    zConf.setProperty(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL.getVarName(), "3600000");
    SessionManagerService sessionManager =
        new SessionManagerService(notebook, interpreterSettingManager, zConf);
    SessionInfo session = sessionManager.createSession("test.echo", owner);
    Note sessionNote = notebook.processNote(session.getNoteId(), note -> note);

    Paragraph firstParagraph = sessionNote.addNewParagraph(owner);
    runParagraph(sessionNote, firstParagraph, "%test.echo first", session.getSessionId(), owner);
    ManagedInterpreterGroup firstGroup =
        (ManagedInterpreterGroup) firstParagraph.getInterpreter().getInterpreterGroup();
    RemoteInterpreterProcess firstProcess = mock(RemoteInterpreterProcess.class);
    when(firstProcess.isRunning()).thenReturn(true);
    setRemoteInterpreterProcess(firstGroup, firstProcess);

    assertEquals("RUNNING",
        sessionManager.getSessionInfo(session.getSessionId(), owner).getState());

    firstGroup.close();
    assertNull(interpreterSettingManager.getInterpreterGroupById(
        "test", session.getSessionId()));

    Paragraph secondParagraph = sessionNote.addNewParagraph(owner);
    runParagraph(sessionNote, secondParagraph, "%test.echo second", session.getSessionId(), owner);
    ManagedInterpreterGroup secondGroup =
        (ManagedInterpreterGroup) secondParagraph.getInterpreter().getInterpreterGroup();
    RemoteInterpreterProcess secondProcess = mock(RemoteInterpreterProcess.class);
    when(secondProcess.isRunning()).thenReturn(true);
    setRemoteInterpreterProcess(secondGroup, secondProcess);

    assertNotSame(firstGroup, secondGroup);
    Note reloadedSessionNote = noteParser.fromJson(
        session.getNoteId(), noteParser.toJson(sessionNote));
    Paragraph reloadedSecondParagraph = reloadedSessionNote.getParagraph(secondParagraph.getId());
    assertNull(reloadedSecondParagraph.getInterpreter());
    assertEquals(secondGroup.getLifecycleId(),
        reloadedSecondParagraph.getSessionInterpreterGroupLifecycleId());
    assertEquals("RUNNING",
        sessionManager.getSessionInfo(session.getSessionId(), owner).getState());

    assertTrue(sessionManager.stopSession(session.getSessionId(), owner));

    verify(firstProcess).stop();
    verify(secondProcess).stop();
    assertFalse(notebook.containsNoteById(session.getNoteId()));
  }

  @Test
  void stalePersistedBindingDoesNotClaimAnUnrelatedSameIdReplacement() throws Exception {
    String ownerName = "owner";
    AuthenticationInfo owner = new AuthenticationInfo(ownerName);
    zConf.setProperty(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL.getVarName(), "3600000");
    SessionManagerService sessionManager =
        new SessionManagerService(notebook, interpreterSettingManager, zConf);
    SessionInfo session = sessionManager.createSession("test.echo", owner);
    Note sessionNote = notebook.processNote(session.getNoteId(), note -> note);
    Paragraph sessionParagraph = sessionNote.addNewParagraph(owner);
    runParagraph(sessionNote, sessionParagraph, "%test.echo session",
        session.getSessionId(), owner);
    ManagedInterpreterGroup sessionGroup =
        (ManagedInterpreterGroup) sessionParagraph.getInterpreter().getInterpreterGroup();
    RemoteInterpreterProcess sessionProcess = mock(RemoteInterpreterProcess.class);
    when(sessionProcess.isRunning()).thenReturn(true);
    setRemoteInterpreterProcess(sessionGroup, sessionProcess);
    assertSame(sessionGroup, notebook.getRetainedSessionInterpreterGroup(
        session.getNoteId(), session.getSessionId()));
    Note persistedSessionNote = noteParser.fromJson(
        session.getNoteId(), noteParser.toJson(sessionNote));
    assertEquals(sessionGroup.getLifecycleId(), persistedSessionNote
        .getParagraph(sessionParagraph.getId()).getSessionInterpreterGroupLifecycleId());

    sessionGroup.close();
    // Model the transient-state reset performed by a serialized repository reload while retaining
    // the persisted binding tuple on the live paragraph that the service resolves.
    sessionParagraph.setInterpreter(null);
    InterpreterSetting setting = interpreterSettingManager.getByName("test");
    ExecutionContext replacementContext =
        new ExecutionContext(ownerName, session.getNoteId(), "test");
    replacementContext.setInterpreterGroupId(session.getSessionId());
    ManagedInterpreterGroup replacementGroup = (ManagedInterpreterGroup)
        setting.getDefaultInterpreter(replacementContext).getInterpreterGroup();
    RemoteInterpreterProcess replacementProcess = mock(RemoteInterpreterProcess.class);
    setRemoteInterpreterProcess(replacementGroup, replacementProcess);

    assertTrue(sessionManager.stopSession(session.getSessionId(), owner));

    assertSame(replacementGroup,
        interpreterSettingManager.getInterpreterGroupById("test", session.getSessionId()));
    verify(sessionProcess).stop();
    verify(replacementProcess, never()).stop();
  }

  @Test
  void bindingSaveFailureCannotLaunchBeforePersistence() throws Exception {
    String ownerName = "owner";
    AuthenticationInfo owner = new AuthenticationInfo(ownerName);
    zConf.setProperty(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL.getVarName(), "3600000");
    Notebook failingNotebook = spy(notebook);
    SessionManagerService sessionManager =
        new SessionManagerService(failingNotebook, interpreterSettingManager, zConf);
    SessionInfo session = sessionManager.createSession("test.echo", owner);
    Note sessionNote = failingNotebook.processNote(session.getNoteId(), note -> note);
    Paragraph sessionParagraph = sessionNote.addNewParagraph(owner);
    AuthorizationService authorizationService = mock(AuthorizationService.class);
    when(authorizationService.isRunner(eq(session.getNoteId()), any())).thenReturn(true);
    NotebookService notebookService = new NotebookService(
        failingNotebook, authorizationService, zConf, mock(SchedulerService.class));
    ServiceContext context = new ServiceContext(
        owner, new HashSet<>(Collections.singleton(ownerName)));
    ServiceCallback<Paragraph> callback = mock(ServiceCallback.class);
    AtomicInteger saveAttempts = new AtomicInteger();
    AtomicReference<String> lastPersistedNoteJson = new AtomicReference<>();
    doAnswer(invocation -> {
      if (saveAttempts.incrementAndGet() == 2) {
        throw new IOException("binding save failure");
      }
      lastPersistedNoteJson.set(noteParser.toJson(sessionNote));
      return invocation.callRealMethod();
    }).when(failingNotebook).saveNote(eq(sessionNote), any(AuthenticationInfo.class));

    assertFalse(notebookService.runParagraph(
        sessionNote, sessionParagraph.getId(), null, "%echo value",
        Collections.emptyMap(), Collections.singletonMap("enabled", true), session.getSessionId(),
        false, false, context, callback));

    ManagedInterpreterGroup failedGroup =
        (ManagedInterpreterGroup) sessionParagraph.getInterpreter().getInterpreterGroup();
    assertEquals(2, saveAttempts.get());
    assertEquals("test", sessionParagraph.getSessionInterpreterSettingName());
    assertNull(failedGroup.getRemoteInterpreterProcess());
    assertSame(failedGroup, failingNotebook.getRetainedSessionInterpreterGroup(
        session.getNoteId(), session.getSessionId()));
    Note reloadedSessionNote = noteParser.fromJson(
        session.getNoteId(), lastPersistedNoteJson.get());
    assertNull(reloadedSessionNote.getParagraph(sessionParagraph.getId())
        .getSessionInterpreterGroupId());

    assertTrue(sessionManager.stopSession(session.getSessionId(), owner));
    assertFalse(failingNotebook.containsNoteById(session.getNoteId()));
    assertNull(interpreterSettingManager.getInterpreterGroupById(
        "test", session.getSessionId()));
  }

  @Test
  void personalizedSessionBindingIsPersistedOnTheMasterParagraph() throws Exception {
    String ownerName = "owner";
    AuthenticationInfo owner = new AuthenticationInfo(ownerName);
    zConf.setProperty(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL.getVarName(), "3600000");
    SessionManagerService sessionManager =
        new SessionManagerService(notebook, interpreterSettingManager, zConf);
    SessionInfo session = sessionManager.createSession("test.echo", owner);
    Note sessionNote = notebook.processNote(session.getNoteId(), note -> note);
    sessionNote.setPersonalizedMode(true);
    Paragraph masterParagraph = sessionNote.addNewParagraph(owner);

    runParagraph(sessionNote, masterParagraph, "%test.echo personalized",
        session.getSessionId(), owner);

    Paragraph ownerParagraph = masterParagraph.getUserParagraph(ownerName);
    ManagedInterpreterGroup sessionGroup =
        (ManagedInterpreterGroup) ownerParagraph.getInterpreter().getInterpreterGroup();
    RemoteInterpreterProcess sessionProcess = mock(RemoteInterpreterProcess.class);
    when(sessionProcess.isRunning()).thenReturn(true);
    setRemoteInterpreterProcess(sessionGroup, sessionProcess);

    Note reloadedSessionNote = noteParser.fromJson(
        session.getNoteId(), noteParser.toJson(sessionNote));
    Paragraph reloadedMaster = reloadedSessionNote.getParagraph(masterParagraph.getId());
    assertEquals(session.getSessionId(), reloadedMaster.getSessionInterpreterGroupId());
    assertEquals("test", reloadedMaster.getSessionInterpreterSettingName());
    assertEquals(sessionGroup.getLifecycleId(),
        reloadedMaster.getSessionInterpreterGroupLifecycleId());
    assertEquals("RUNNING",
        sessionManager.getSessionInfo(session.getSessionId(), owner).getState());

    assertTrue(sessionManager.stopSession(session.getSessionId(), owner));
    verify(sessionProcess).stop();
    assertFalse(notebook.containsNoteById(session.getNoteId()));
  }

  private void runParagraph(Note note, Paragraph paragraph, String text, String sessionId,
                            AuthenticationInfo owner)
      throws Exception {
    AuthorizationService authorizationService = mock(AuthorizationService.class);
    when(authorizationService.isRunner(eq(note.getId()), any())).thenReturn(true);
    NotebookService notebookService = new NotebookService(
        notebook, authorizationService, zConf, mock(SchedulerService.class));
    ServiceContext context = new ServiceContext(
        owner, new HashSet<>(Collections.singleton(owner.getUser())));
    ServiceCallback<Paragraph> callback = mock(ServiceCallback.class);

    assertTrue(notebookService.runParagraph(
        note, paragraph.getId(), null, text, Collections.emptyMap(),
        Collections.singletonMap("enabled", false), sessionId, false, false,
        context, callback));
  }

  private static void setRemoteInterpreterProcess(
      ManagedInterpreterGroup group, RemoteInterpreterProcess process) throws Exception {
    Field field = ManagedInterpreterGroup.class.getDeclaredField("remoteInterpreterProcess");
    field.setAccessible(true);
    field.set(group, process);
  }

  private static class FailOnceRemoveNotebookRepo extends InMemoryNotebookRepo {
    private final AtomicBoolean failNextRemove = new AtomicBoolean(true);
    private final AtomicInteger removeAttempts = new AtomicInteger();

    @Override
    public void remove(String noteId, String notePath, AuthenticationInfo subject)
        throws IOException {
      removeAttempts.incrementAndGet();
      if (failNextRemove.compareAndSet(true, false)) {
        throw new IOException("Injected remove failure");
      }
      super.remove(noteId, notePath, subject);
    }
  }
}
