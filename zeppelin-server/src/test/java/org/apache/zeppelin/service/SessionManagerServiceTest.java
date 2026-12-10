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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;

import org.apache.zeppelin.common.SessionInfo;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.notebook.NoteAuth;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.rest.exception.ForbiddenException;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.apache.zeppelin.user.UserCredentials;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

class SessionManagerServiceTest {

  private Notebook notebook;
  private InterpreterSettingManager interpreterSettingManager;
  private ZeppelinConfiguration zConf;
  private SessionManagerService service;

  @BeforeEach
  void setUp() {
    notebook = mock(Notebook.class);
    interpreterSettingManager = mock(InterpreterSettingManager.class);
    zConf = mock(ZeppelinConfiguration.class);
    ScheduledExecutorService checkerExecutor = mock(ScheduledExecutorService.class);

    when(zConf.getInt(ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL))
        .thenReturn(1000);
    service = new SessionManagerService(
        notebook, interpreterSettingManager, zConf, checkerExecutor);
  }

  @Test
  void authenticatedCreatorIsSnapshottedWithoutCredentialsAndUsedForExplicitCleanup()
      throws Exception {
    when(zConf.isUsernameForceLowerCase()).thenReturn(true);
    when(notebook.createNote(any(String.class), any(AuthenticationInfo.class)))
        .thenReturn("note-1");
    doThrow(new IOException("repository failure"))
        .doNothing()
        .when(notebook).removeNote(eq("note-1"), any(AuthenticationInfo.class));

    AuthenticationInfo caller = new AuthenticationInfo("USER1", Set.of("role1"), "ticket");
    caller.setUserCredentials(mock(UserCredentials.class));
    SessionInfo info = service.createSession("md", caller);
    caller.setUser("mutated");
    caller.setTicket("mutated-ticket");
    info.setNoteId("mutated-note");

    AuthenticationInfo creator = new AuthenticationInfo("USER1");
    assertThrows(IOException.class, () -> service.stopSession(info.getSessionId(), creator));
    assertNotNull(service.getSessionInfo(info.getSessionId()));
    service.stopSession(info.getSessionId(), creator);
    assertNull(service.getSessionInfo(info.getSessionId()));

    ArgumentCaptor<AuthenticationInfo> createSubject =
        ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook).createNote(any(String.class), createSubject.capture());
    assertMinimalSubject(createSubject.getValue(), "user1");

    ArgumentCaptor<AuthenticationInfo> removeSubjects =
        ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook, org.mockito.Mockito.times(2))
        .removeNote(eq("note-1"), removeSubjects.capture());
    for (AuthenticationInfo removeSubject : removeSubjects.getAllValues()) {
      assertMinimalSubject(removeSubject, "user1");
    }

    String serialized = new Gson().toJson(info);
    assertFalse(serialized.contains("creator"));
    assertFalse(serialized.contains("ticket"));
    assertFalse(serialized.contains("roles"));
  }

  @Test
  void explicitStopRejectsAnotherUserBeforeChangingSessionState() throws Exception {
    when(notebook.createNote(any(String.class), any(AuthenticationInfo.class)))
        .thenReturn("note-denied");
    SessionInfo info = service.createSession("md", new AuthenticationInfo("user1"));

    assertThrows(ForbiddenException.class,
        () -> service.stopSession(info.getSessionId(), new AuthenticationInfo("user2")));

    verify(notebook, org.mockito.Mockito.never())
        .removeNote(eq("note-denied"), any(AuthenticationInfo.class));
    verify(interpreterSettingManager, org.mockito.Mockito.never())
        .getInterpreterGroupById(info.getSessionId());
    assertNotNull(service.getSessionInfo(info.getSessionId()));

    service.stopSession(info.getSessionId(), new AuthenticationInfo("user1"));
    verify(notebook).removeNote(eq("note-denied"), any(AuthenticationInfo.class));
  }

  @Test
  void configuredAdminRoleCanStopAnotherUsersSession() throws Exception {
    when(zConf.getString(ZeppelinConfiguration.ConfVars.ZEPPELIN_OWNER_ROLE))
        .thenReturn("admin-role");
    when(notebook.createNote(any(String.class), any(AuthenticationInfo.class)))
        .thenReturn("note-admin");
    SessionInfo info = service.createSession("md", new AuthenticationInfo("user1"));
    AuthenticationInfo admin =
        new AuthenticationInfo("administrator", Set.of("admin-role"), null);

    service.stopSession(info.getSessionId(), admin);

    assertNull(service.getSessionInfo(info.getSessionId()));
    verify(notebook).removeNote(eq("note-admin"), any(AuthenticationInfo.class));
  }

  @Test
  void configuredAdminUsernameCanStopAnotherUsersSession() throws Exception {
    when(zConf.getString(ZeppelinConfiguration.ConfVars.ZEPPELIN_OWNER_ROLE))
        .thenReturn("administrator");
    when(notebook.createNote(any(String.class), any(AuthenticationInfo.class)))
        .thenReturn("note-admin-user");
    SessionInfo info = service.createSession("md", new AuthenticationInfo("user1"));

    service.stopSession(info.getSessionId(), new AuthenticationInfo("administrator"));

    assertNull(service.getSessionInfo(info.getSessionId()));
    verify(notebook).removeNote(eq("note-admin-user"), any(AuthenticationInfo.class));
  }

  @Test
  void checkerCompletesPendingCleanupAfterExplicitStopFailureBeforeSessionRuns()
      throws Exception {
    when(notebook.createNote(any(String.class), any(AuthenticationInfo.class)))
        .thenReturn("note-pending");
    doThrow(new IOException("repository failure"))
        .doNothing()
        .when(notebook).removeNote(eq("note-pending"), any(AuthenticationInfo.class));
    AuthenticationInfo creator = new AuthenticationInfo("user1");
    SessionInfo info = service.createSession("md", creator);

    assertThrows(IOException.class, () -> service.stopSession(info.getSessionId(), creator));
    assertNotNull(service.getSessionInfo(info.getSessionId()));

    service.checkSessions();

    assertNull(service.getSessionInfo(info.getSessionId()));
    verify(notebook, org.mockito.Mockito.times(2))
        .removeNote(eq("note-pending"), any(AuthenticationInfo.class));
  }

  @Test
  void checkerRetriesPrivateNoteCleanupAfterRepositoryFailure() throws Exception {
    when(notebook.createNote(any(String.class), any(AuthenticationInfo.class)))
        .thenReturn("note-2");
    doThrow(new IOException("repository failure"))
        .doNothing()
        .when(notebook).removeNote(eq("note-2"), any(AuthenticationInfo.class));

    ManagedInterpreterGroup interpreterGroup = mock(ManagedInterpreterGroup.class);
    InterpreterSetting interpreterSetting = mock(InterpreterSetting.class);
    RemoteInterpreterProcess process = mock(RemoteInterpreterProcess.class);
    when(interpreterGroup.getInterpreterSetting()).thenReturn(interpreterSetting);
    when(interpreterGroup.getRemoteInterpreterProcess()).thenReturn(process);
    when(process.isRunning()).thenReturn(true, false, false);

    SessionInfo info = service.createSession("md", new AuthenticationInfo("user1"));
    when(interpreterSettingManager.getInterpreterGroupById(info.getSessionId()))
        .thenReturn(interpreterGroup);

    service.checkSessions();
    assertEquals("RUNNING", info.getState());

    service.checkSessions();
    assertNotNull(service.getSessionInfo(info.getSessionId()));
    service.checkSessions();
    assertNull(service.getSessionInfo(info.getSessionId()));

    verify(interpreterSetting, org.mockito.Mockito.times(2))
        .closeInterpreters(info.getSessionId());
    ArgumentCaptor<AuthenticationInfo> removeSubjects =
        ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook, org.mockito.Mockito.times(2))
        .removeNote(eq("note-2"), removeSubjects.capture());
    for (AuthenticationInfo removeSubject : removeSubjects.getAllValues()) {
      assertMinimalSubject(removeSubject, "user1");
    }
  }

  @Test
  void legacyCreateSessionUsesAnonymousForCreationAndCleanup() throws Exception {
    when(notebook.createNote(any(String.class), any(AuthenticationInfo.class)))
        .thenReturn("note-3");

    SessionInfo info = service.createSession("md");
    service.stopSession(info.getSessionId());

    ArgumentCaptor<AuthenticationInfo> createSubject =
        ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook).createNote(any(String.class), createSubject.capture());
    assertTrue(AuthenticationInfo.isAnonymous(createSubject.getValue()));

    ArgumentCaptor<AuthenticationInfo> removeSubject =
        ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook).removeNote(eq("note-3"), removeSubject.capture());
    assertTrue(AuthenticationInfo.isAnonymous(removeSubject.getValue()));
  }

  @ParameterizedTest
  @CsvSource({"true, false", "true, true", "false, false", "false, true"})
  void creatorSnapshotPreservesNotebookPermissionDefaults(
      boolean authenticated, boolean publicNotebooks) throws Exception {
    when(zConf.isNotebookPublic()).thenReturn(publicNotebooks);
    when(notebook.createNote(any(String.class), any(AuthenticationInfo.class)))
        .thenReturn("note-4");
    AuthenticationInfo caller = authenticated
        ? new AuthenticationInfo("user1") : AuthenticationInfo.ANONYMOUS;

    SessionInfo info = service.createSession("md", caller);

    ArgumentCaptor<AuthenticationInfo> createSubject =
        ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook).createNote(any(String.class), createSubject.capture());
    NoteAuth noteAuth = new NoteAuth("note-4", createSubject.getValue(), zConf);
    Set<String> owners = authenticated ? Set.of("user1") : Set.of();
    Set<String> grants = publicNotebooks ? Set.of() : owners;
    assertEquals(owners, noteAuth.getOwners());
    assertEquals(grants, noteAuth.getReaders());
    assertEquals(grants, noteAuth.getWriters());
    assertEquals(grants, noteAuth.getRunners());

    service.stopSession(info.getSessionId(), caller);
  }

  private void assertMinimalSubject(AuthenticationInfo subject, String expectedUser) {
    assertEquals(expectedUser, subject.getUser());
    assertNull(subject.getRoles());
    assertNull(subject.getTicket());
    assertNull(subject.getUserCredentials());
  }
}
