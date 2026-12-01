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

import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.apache.zeppelin.common.SessionInfo;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.scheduler.ExecutorFactory;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class SessionManagerServiceTest {
  private final AuthenticationInfo owner =
      new AuthenticationInfo("owner", Set.of("shared-role"), null);
  private final AuthenticationInfo otherUser =
      new AuthenticationInfo("otherUser", Set.of("shared-role"), null);
  private final Notebook notebook = mock(Notebook.class);
  private final InterpreterSettingManager settings = mock(InterpreterSettingManager.class);
  private SessionManagerService service;

  @BeforeEach
  void setUp() throws IOException {
    when(notebook.createNote(anyString(), any(AuthenticationInfo.class))).thenReturn("note-id");
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load();
    zConf.setProperty(ConfVars.ZEPPELIN_OWNER_ROLE.getVarName(), "zeppelin-admin");
    service = new SessionManagerService(notebook, settings, zConf);
  }

  @AfterEach
  void stopSessionChecker() {
    ExecutorFactory.singleton().shutdown("Session-Checker-Executor");
  }

  @Test
  void otherUsersCannotReadOrStopSessions() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    String sessionId = session.getSessionId();
    verify(notebook).createNote("/_ZSession/md/" + sessionId, owner);

    assertTrue(service.listSessions(null, otherUser).isEmpty());
    assertTrue(service.listSessions("md", otherUser).isEmpty());
    assertNull(service.getSessionInfo(sessionId, otherUser));
    assertFalse(service.stopSession(sessionId, otherUser));
    verifyNoInteractions(settings);
    verifyNoMoreInteractions(notebook);

    assertEquals(List.of(session), service.listSessions(null, owner));
    assertEquals(List.of(session), service.listSessions("md", owner));
    assertTrue(service.listSessions("shell", owner).isEmpty());
    assertEquals(session, service.getSessionInfo(sessionId, owner));
  }

  @Test
  void ownerStopsExactInterpreterGroupAndRemovesNoteAsOwner() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    String sessionId = session.getSessionId();
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    when(settings.getInterpreterGroupById(sessionId)).thenReturn(group);

    AuthenticationInfo caller = new AuthenticationInfo(owner.getUser());
    assertTrue(service.stopSession(sessionId, caller));

    verify(group).close();
    verifyNoMoreInteractions(group);
    ArgumentCaptor<AuthenticationInfo> subject = ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook).removeNote(eq(session.getNoteId()), subject.capture());
    assertEquals(owner.getUser(), subject.getValue().getUser());
    assertNull(service.getSessionInfo(sessionId, owner));
    assertFalse(service.stopSession(sessionId, owner));
  }

  @Test
  void configuredAdministratorCanManageAnotherUsersSession() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    AuthenticationInfo administrator =
        new AuthenticationInfo("administrator", Set.of("zeppelin-admin"), null);

    assertEquals(List.of(session), service.listSessions(null, administrator));
    assertEquals(session, service.getSessionInfo(session.getSessionId(), administrator));
    assertTrue(service.stopSession(session.getSessionId(), administrator));

    ArgumentCaptor<AuthenticationInfo> subject = ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook).removeNote(eq(session.getNoteId()), subject.capture());
    assertEquals(owner.getUser(), subject.getValue().getUser());
    assertNull(service.getSessionInfo(session.getSessionId(), administrator));
  }

  @Test
  void ownerCanRetryNoteRemovalWithoutAnInterpreter() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    String sessionId = session.getSessionId();
    doThrow(new IOException("Temporary notebook failure")).doNothing()
        .when(notebook).removeNote(eq(session.getNoteId()),
            argThat(subject -> owner.getUser().equals(subject.getUser())));

    assertThrows(IOException.class, () -> service.stopSession(sessionId, owner));
    assertEquals(session, service.getSessionInfo(sessionId, owner));
    assertFalse(service.stopSession(sessionId, otherUser));
    assertTrue(service.stopSession(sessionId, owner));
    assertNull(service.getSessionInfo(sessionId, owner));
  }

  @Test
  void expiredSessionNoteIsRemovedAsOwner() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    String sessionId = session.getSessionId();
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    RemoteInterpreterProcess process = mock(RemoteInterpreterProcess.class);
    when(settings.getInterpreterGroupById(sessionId)).thenReturn(group);
    when(group.getRemoteInterpreterProcess()).thenReturn(process);
    when(process.isRunning()).thenReturn(true, false);

    assertEquals("RUNNING", service.getSessionInfo(sessionId, owner).getState());
    service.checkSessions();

    verify(group).close();
    ArgumentCaptor<AuthenticationInfo> subject = ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook).removeNote(eq(session.getNoteId()), subject.capture());
    assertEquals(owner.getUser(), subject.getValue().getUser());
    assertNull(service.getSessionInfo(sessionId, owner));
    assertFalse(service.stopSession(sessionId, owner));
  }
}
