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
import org.apache.zeppelin.interpreter.Interpreter;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.rest.SessionRestApi;
import org.apache.zeppelin.scheduler.ExecutorFactory;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
    verify(notebook).registerSessionInterpreterGroup(session.getNoteId(), sessionId);
    clearInvocations(settings);

    assertTrue(service.listSessions(null, otherUser).isEmpty());
    assertTrue(service.listSessions("md", otherUser).isEmpty());
    assertNull(service.getSessionInfo(sessionId, otherUser));
    assertFalse(service.stopSession(sessionId, otherUser));
    verifyNoInteractions(settings);
    verifyNoMoreInteractions(notebook);

    assertSessionListEquals(List.of(session), service.listSessions(null, owner));
    assertSessionListEquals(List.of(session), service.listSessions("md", owner));
    assertTrue(service.listSessions("shell", owner).isEmpty());
    assertSessionEquals(session, service.getSessionInfo(sessionId, owner));
  }

  @Test
  void legacyPublicDescriptorsRetainAnonymousSemantics() throws Exception {
    assertNotNull(SessionRestApi.class.getConstructor(Notebook.class,
        InterpreterSettingManager.class, ZeppelinConfiguration.class));
    assertNotNull(SessionManagerService.class.getMethod("createSession", String.class));
    assertNotNull(SessionManagerService.class.getMethod("stopSession", String.class));
    assertNotNull(SessionManagerService.class.getMethod("getSessionInfo", String.class));
    assertNotNull(SessionManagerService.class.getMethod("listSessions"));
    assertNotNull(SessionManagerService.class.getMethod("listSessions", String.class));

    SessionInfo session = service.createSession("md");
    String sessionId = session.getSessionId();
    verify(notebook).createNote("/_ZSession/md/" + sessionId, AuthenticationInfo.ANONYMOUS);
    assertSessionListEquals(List.of(session), service.listSessions());
    assertSessionListEquals(List.of(session), service.listSessions("md"));
    assertSessionEquals(session, service.getSessionInfo(sessionId));

    service.stopSession(sessionId);

    verify(notebook).removeNote(eq(session.getNoteId()),
        argThat(subject -> AuthenticationInfo.ANONYMOUS.getUser().equals(subject.getUser())),
        eq(sessionId));
    assertNull(service.getSessionInfo(sessionId));
  }

  @Test
  void returnedSessionInfoCannotMutateInternalIdentity() throws Exception {
    SessionInfo returned = service.createSession("md", owner);
    String sessionId = returned.getSessionId();
    String noteId = returned.getNoteId();

    returned.setSessionId("changed-session");
    returned.setNoteId("changed-note");
    returned.setInterpreter("changed-interpreter");
    returned.setState("STOPPED");

    SessionInfo current = service.getSessionInfo(sessionId, owner);
    assertEquals(sessionId, current.getSessionId());
    assertEquals(noteId, current.getNoteId());
    assertEquals("md", current.getInterpreter());
    assertNull(service.getSessionInfo("changed-session", owner));

    assertTrue(service.stopSession(sessionId, owner));
    verify(notebook).removeNote(eq(noteId),
        argThat(subject -> owner.getUser().equals(subject.getUser())), eq(sessionId));
  }

  @Test
  void ownerStopsExactInterpreterGroupAndRemovesNoteAsOwner() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    String sessionId = session.getSessionId();
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    bindExecutedGroup(session, group);

    AuthenticationInfo caller = new AuthenticationInfo(owner.getUser());
    assertTrue(service.stopSession(sessionId, caller));

    verify(group).close();
    ArgumentCaptor<AuthenticationInfo> subject = ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook).removeNote(eq(session.getNoteId()), subject.capture(), eq(sessionId));
    verify(notebook).clearRetainedSessionInterpreterGroup(session.getNoteId(), sessionId);
    assertEquals(owner.getUser(), subject.getValue().getUser());
    assertNull(service.getSessionInfo(sessionId, owner));
    assertFalse(service.stopSession(sessionId, owner));
  }

  @Test
  void configuredAdministratorCanManageAnotherUsersSession() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    AuthenticationInfo administrator =
        new AuthenticationInfo("administrator", Set.of("zeppelin-admin"), null);

    assertSessionListEquals(List.of(session), service.listSessions(null, administrator));
    assertSessionEquals(session,
        service.getSessionInfo(session.getSessionId(), administrator));
    assertTrue(service.stopSession(session.getSessionId(), administrator));

    ArgumentCaptor<AuthenticationInfo> subject = ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook).removeNote(eq(session.getNoteId()), subject.capture(),
        eq(session.getSessionId()));
    assertEquals(owner.getUser(), subject.getValue().getUser());
    assertNull(service.getSessionInfo(session.getSessionId(), administrator));
  }

  @Test
  void ownerCanRetryNoteRemovalWithoutAnInterpreter() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    String sessionId = session.getSessionId();
    doThrow(new IOException("Temporary notebook failure")).doNothing()
        .when(notebook).removeNote(eq(session.getNoteId()),
            argThat(subject -> owner.getUser().equals(subject.getUser())), eq(sessionId));

    assertThrows(IOException.class, () -> service.stopSession(sessionId, owner));
    verify(notebook, never()).clearRetainedSessionInterpreterGroup(
        session.getNoteId(), sessionId);
    SessionInfo cleanupPending = service.getSessionInfo(sessionId, owner);
    assertNotNull(cleanupPending);
    assertEquals(session.getSessionId(), cleanupPending.getSessionId());
    assertEquals(session.getNoteId(), cleanupPending.getNoteId());
    assertEquals(SessionManagerService.SessionState.STOPPED.name(), cleanupPending.getState());
    assertFalse(service.stopSession(sessionId, otherUser));
    assertTrue(service.stopSession(sessionId, owner));
    verify(notebook).clearRetainedSessionInterpreterGroup(session.getNoteId(), sessionId);
    assertNull(service.getSessionInfo(sessionId, owner));
  }

  @Test
  void noteRemovalRetryDoesNotCloseSameIdReplacement() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    String sessionId = session.getSessionId();
    ManagedInterpreterGroup originalGroup = mock(ManagedInterpreterGroup.class);
    ManagedInterpreterGroup replacementGroup = mock(ManagedInterpreterGroup.class);
    bindExecutedGroup(session, originalGroup);
    doThrow(new IOException("Temporary notebook failure")).doNothing()
        .when(notebook).removeNote(eq(session.getNoteId()),
            argThat(subject -> owner.getUser().equals(subject.getUser())), eq(sessionId));

    assertThrows(IOException.class, () -> service.stopSession(sessionId, owner));
    when(settings.getInterpreterGroupById("md", sessionId)).thenReturn(replacementGroup);
    assertTrue(service.stopSession(sessionId, owner));

    verify(settings, times(1)).getInterpreterGroupById("md", sessionId);
    verify(originalGroup, times(1)).close();
    verify(replacementGroup, never()).close();
    verify(notebook, times(2)).removeNote(eq(session.getNoteId()),
        argThat(subject -> owner.getUser().equals(subject.getUser())), eq(sessionId));
    assertNull(service.getSessionInfo(sessionId, owner));
  }

  @Test
  void closeRetryKeepsTheExactGroupHandle() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    String sessionId = session.getSessionId();
    ManagedInterpreterGroup originalGroup = mock(ManagedInterpreterGroup.class);
    ManagedInterpreterGroup replacementGroup = mock(ManagedInterpreterGroup.class);
    bindExecutedGroup(session, originalGroup);
    doThrow(new IllegalStateException("Partial close")).doNothing().when(originalGroup).close();

    assertThrows(IllegalStateException.class, () -> service.stopSession(sessionId, owner));
    when(settings.getInterpreterGroupById("md", sessionId)).thenReturn(replacementGroup);
    assertTrue(service.stopSession(sessionId, owner));

    verify(settings, times(1)).getInterpreterGroupById("md", sessionId);
    verify(originalGroup, times(2)).close();
    verify(replacementGroup, never()).close();
    verify(notebook).removeNote(eq(session.getNoteId()),
        argThat(subject -> owner.getUser().equals(subject.getUser())), eq(sessionId));
  }

  @Test
  void multipleCurrentExecutionGroupsFailClosed() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    ManagedInterpreterGroup firstGroup = mock(ManagedInterpreterGroup.class);
    ManagedInterpreterGroup secondGroup = mock(ManagedInterpreterGroup.class);
    InterpreterSetting firstSetting = mock(InterpreterSetting.class);
    InterpreterSetting secondSetting = mock(InterpreterSetting.class);
    when(firstSetting.getName()).thenReturn("first");
    when(secondSetting.getName()).thenReturn("second");
    when(firstGroup.getId()).thenReturn(session.getSessionId());
    when(secondGroup.getId()).thenReturn(session.getSessionId());
    when(firstGroup.getInterpreterSetting()).thenReturn(firstSetting);
    when(secondGroup.getInterpreterSetting()).thenReturn(secondSetting);
    when(settings.getInterpreterGroupById("first", session.getSessionId()))
        .thenReturn(firstGroup);
    when(settings.getInterpreterGroupById("second", session.getSessionId()))
        .thenReturn(secondGroup);

    Paragraph firstParagraph = mock(Paragraph.class);
    Paragraph secondParagraph = mock(Paragraph.class);
    Interpreter firstInterpreter = mock(Interpreter.class);
    Interpreter secondInterpreter = mock(Interpreter.class);
    when(firstParagraph.getUser()).thenReturn(owner.getUser());
    when(secondParagraph.getUser()).thenReturn(owner.getUser());
    when(firstParagraph.getInterpreter()).thenReturn(firstInterpreter);
    when(secondParagraph.getInterpreter()).thenReturn(secondInterpreter);
    when(firstInterpreter.getInterpreterGroup()).thenReturn(firstGroup);
    when(secondInterpreter.getInterpreterGroup()).thenReturn(secondGroup);
    Note note = mock(Note.class);
    when(note.getParagraphs()).thenReturn(List.of(firstParagraph, secondParagraph));
    when(notebook.processNote(eq(session.getNoteId()), any())).thenAnswer(invocation -> {
      org.apache.zeppelin.notebook.Notebook.NoteProcessor<?> processor =
          invocation.getArgument(1);
      return processor.process(note);
    });

    assertThrows(IllegalStateException.class,
        () -> service.stopSession(session.getSessionId(), owner));

    verify(firstGroup, never()).close();
    verify(secondGroup, never()).close();
    verify(notebook, never()).removeNote(eq(session.getNoteId()),
        any(AuthenticationInfo.class), eq(session.getSessionId()));
    assertThrows(IllegalStateException.class,
        () -> service.getSessionInfo(session.getSessionId(), owner));
  }

  @Test
  void expiredSessionNoteIsRemovedAsOwner() throws Exception {
    SessionInfo session = service.createSession("md", owner);
    String sessionId = session.getSessionId();
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    RemoteInterpreterProcess process = mock(RemoteInterpreterProcess.class);
    bindExecutedGroup(session, group);
    when(group.getRemoteInterpreterProcess()).thenReturn(process);
    when(process.isRunning()).thenReturn(true, false);

    assertEquals("RUNNING", service.getSessionInfo(sessionId, owner).getState());
    service.checkSessions();

    verify(group).close();
    ArgumentCaptor<AuthenticationInfo> subject = ArgumentCaptor.forClass(AuthenticationInfo.class);
    verify(notebook).removeNote(eq(session.getNoteId()), subject.capture(), eq(sessionId));
    assertEquals(owner.getUser(), subject.getValue().getUser());
    assertNull(service.getSessionInfo(sessionId, owner));
    assertFalse(service.stopSession(sessionId, owner));
  }

  private void bindExecutedGroup(SessionInfo session, ManagedInterpreterGroup group)
      throws IOException {
    Note note = mock(Note.class);
    Paragraph paragraph = mock(Paragraph.class);
    Interpreter interpreter = mock(Interpreter.class);
    InterpreterSetting setting = mock(InterpreterSetting.class);
    when(setting.getName()).thenReturn("md");
    when(group.getId()).thenReturn(session.getSessionId());
    when(group.getInterpreterSetting()).thenReturn(setting);
    when(settings.getInterpreterGroupById("md", session.getSessionId())).thenReturn(group);
    when(interpreter.getInterpreterGroup()).thenReturn(group);
    when(paragraph.getUser()).thenReturn(owner.getUser());
    when(paragraph.getInterpreter()).thenReturn(interpreter);
    when(note.getParagraphs()).thenReturn(List.of(paragraph));
    when(notebook.processNote(eq(session.getNoteId()), any())).thenAnswer(invocation -> {
      org.apache.zeppelin.notebook.Notebook.NoteProcessor<?> processor =
          invocation.getArgument(1);
      return processor.process(note);
    });
  }

  private void assertSessionListEquals(List<SessionInfo> expected, List<SessionInfo> actual) {
    assertEquals(expected.size(), actual.size());
    for (int index = 0; index < expected.size(); index++) {
      assertSessionEquals(expected.get(index), actual.get(index));
    }
  }

  private void assertSessionEquals(SessionInfo expected, SessionInfo actual) {
    assertEquals(expected.getSessionId(), actual.getSessionId());
    assertEquals(expected.getNoteId(), actual.getNoteId());
    assertEquals(expected.getInterpreter(), actual.getInterpreter());
    assertEquals(expected.getState(), actual.getState());
    assertEquals(expected.getWeburl(), actual.getWeburl());
    assertEquals(expected.getStartTime(), actual.getStartTime());
  }
}
