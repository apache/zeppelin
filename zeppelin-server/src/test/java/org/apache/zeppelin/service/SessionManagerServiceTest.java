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
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.scheduler.ExecutorFactory;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SessionManagerServiceTest {

  @AfterEach
  void tearDown() {
    ExecutorFactory.singleton().shutdown("Session-Checker-Executor");
  }

  @Test
  void retiringGroupDoesNotStopSessionUntilRetirementCompletes() throws Exception {
    Notebook notebook = mock(Notebook.class);
    when(notebook.createNote(anyString(), eq(AuthenticationInfo.ANONYMOUS)))
        .thenReturn("session-note");
    InterpreterSettingManager settingManager = mock(InterpreterSettingManager.class);
    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    when(zConf.getInt(ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL))
        .thenReturn(Integer.MAX_VALUE);
    SessionManagerService service = new SessionManagerService(notebook, settingManager, zConf);
    SessionInfo session = service.createSession("python");
    session.setState(SessionManagerService.SessionState.RUNNING.name());

    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    when(settingManager.getInterpreterGroupById(session.getSessionId()))
        .thenReturn(group, group, null);
    when(group.getRemoteInterpreterProcess()).thenReturn(null);
    when(group.isRetired()).thenReturn(true);

    assertEquals(SessionManagerService.SessionState.RUNNING.name(),
        service.getSessionInfo(session.getSessionId()).getState());
    assertEquals(SessionManagerService.SessionState.RUNNING.name(),
        service.getSessionInfo(session.getSessionId()).getState());
    assertEquals(SessionManagerService.SessionState.STOPPED.name(),
        service.getSessionInfo(session.getSessionId()).getState());
  }
}
