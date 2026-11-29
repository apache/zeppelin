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
import org.apache.zeppelin.common.SessionInfo;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.ExecutionContext;
import org.apache.zeppelin.interpreter.InterpreterSetting;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class SessionManagerServiceTest {
  private final AuthenticationInfo owner = new AuthenticationInfo("owner");
  private final AuthenticationInfo otherUser = new AuthenticationInfo("otherUser");
  private final Notebook notebook = mock(Notebook.class);
  private final InterpreterSettingManager settings = mock(InterpreterSettingManager.class);
  private SessionManagerService service;

  @BeforeEach
  void setUp() throws IOException {
    when(notebook.createNote(anyString(), any(AuthenticationInfo.class))).thenReturn("note-id");
    service = new SessionManagerService(notebook, settings, ZeppelinConfiguration.load());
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
  void ownerStopsInterpreterAndRemovesNote() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    String sessionId = session.getSessionId();
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    InterpreterSetting setting = mock(InterpreterSetting.class);
    when(settings.getInterpreterGroupById(sessionId)).thenReturn(group);
    when(group.getInterpreterSetting()).thenReturn(setting);

    AuthenticationInfo caller = new AuthenticationInfo(owner.getUser());
    assertTrue(service.stopSession(sessionId, caller));

    ArgumentCaptor<ExecutionContext> context = ArgumentCaptor.forClass(ExecutionContext.class);
    verify(setting).closeInterpreters(context.capture());
    assertEquals(owner.getUser(), context.getValue().getUser());
    assertEquals(session.getNoteId(), context.getValue().getNoteId());
    assertEquals(sessionId, context.getValue().getInterpreterGroupId());
    verify(notebook).removeNote(session.getNoteId(), caller);
    assertNull(service.getSessionInfo(sessionId, owner));
    assertFalse(service.stopSession(sessionId, owner));
  }

  @Test
  void ownerCanRetryNoteRemovalWithoutAnInterpreter() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    String sessionId = session.getSessionId();
    doThrow(new IOException("Temporary notebook failure")).doNothing()
        .when(notebook).removeNote(session.getNoteId(), owner);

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

    ArgumentCaptor<AuthenticationInfo> subject = ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook).removeNote(eq(session.getNoteId()), subject.capture());
    assertEquals(owner.getUser(), subject.getValue().getUser());
    assertNull(service.getSessionInfo(sessionId, owner));
    assertFalse(service.stopSession(sessionId, owner));
  }
}
