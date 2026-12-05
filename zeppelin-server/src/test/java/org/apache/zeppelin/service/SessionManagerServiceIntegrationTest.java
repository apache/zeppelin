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
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.scheduler.ExecutorFactory;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
    sessionParagraph.setInterpreter(ordinaryInterpreter);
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
  void qualifiedSelectorCleanupUsesResolvedInterpreterSetting() throws Exception {
    String ownerName = "owner";
    AuthenticationInfo owner = new AuthenticationInfo(ownerName);
    zConf.setProperty(
        ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL.getVarName(), "3600000");
    SessionManagerService sessionManager =
        new SessionManagerService(notebook, interpreterSettingManager, zConf);
    SessionInfo session = sessionManager.createSession("test.echo", owner);
    Note sessionNote = notebook.processNote(session.getNoteId(), note -> note);
    ExecutionContext sessionContext = sessionNote.getExecutionContext();
    sessionContext.setUser(ownerName);
    sessionContext.setInterpreterGroupId(session.getSessionId());

    Interpreter sessionInterpreter =
        interpreterFactory.getInterpreter("test.echo", sessionContext);
    ManagedInterpreterGroup sessionGroup =
        (ManagedInterpreterGroup) sessionInterpreter.getInterpreterGroup();
    RemoteInterpreterProcess sessionProcess = mock(RemoteInterpreterProcess.class);
    when(sessionProcess.isRunning()).thenReturn(true);
    setRemoteInterpreterProcess(sessionGroup, sessionProcess);

    assertEquals("test.echo", session.getInterpreter());
    assertEquals("RUNNING",
        sessionManager.getSessionInfo(session.getSessionId(), owner).getState());
    assertSame(sessionGroup, interpreterSettingManager.getInterpreterGroupById(
        "test", session.getSessionId()));

    assertTrue(sessionManager.stopSession(session.getSessionId(), owner));

    assertNull(interpreterSettingManager.getInterpreterGroupById(
        "test", session.getSessionId()));
    assertFalse(interpreterSettingManager.getInterpreterSettingByName("test")
        .getAllInterpreterGroups().contains(sessionGroup));
    assertFalse(notebook.containsNoteById(session.getNoteId()));
    assertNull(sessionManager.getSessionInfo(session.getSessionId(), owner));
    verify(sessionProcess).stop();
  }

  private static void setRemoteInterpreterProcess(
      ManagedInterpreterGroup group, RemoteInterpreterProcess process) throws Exception {
    Field field = ManagedInterpreterGroup.class.getDeclaredField("remoteInterpreterProcess");
    field.setAccessible(true);
    field.set(group, process);
  }
}
