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
package org.apache.zeppelin.rest;

import com.google.gson.JsonObject;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Set;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.ExecutionContext;
import org.apache.zeppelin.interpreter.InterpreterOption;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.service.AuthenticationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class InterpreterRestartAuthorizationTest {
  private static final String NOTE_ID = "test-note";
  private static final String SETTING_ID = "test-setting";
  private static final String USER = "analyst";

  private final ZeppelinConfiguration conf = mock(ZeppelinConfiguration.class);
  private final Notebook notebook = mock(Notebook.class);
  private final Note note = mock(Note.class);
  private final AuthenticationService authentication = mock(AuthenticationService.class);
  private final AuthorizationService authorization = mock(AuthorizationService.class);
  private final InterpreterSettingManager manager = mock(InterpreterSettingManager.class);
  private final InterpreterOption option =
      new InterpreterOption(InterpreterOption.SHARED, InterpreterOption.SHARED);
  private final TestSetting setting = new TestSetting();
  private final InterpreterRestApi api =
      new InterpreterRestApi(conf, notebook, authentication, authorization, null, manager, null);

  @BeforeEach
  void setUp() throws Exception {
    setting.setId(SETTING_ID);
    setting.setOption(option);
    when(authentication.isAuthenticated()).thenReturn(true);
    when(authentication.getPrincipal()).thenReturn(USER);
    when(authentication.getAssociatedRoles()).thenReturn(Set.of());
    when(manager.get(SETTING_ID)).thenReturn(setting);
    when(notebook.processNote(eq(NOTE_ID), any())).thenAnswer(invocation ->
        invocation.<Notebook.NoteProcessor<Response>>getArgument(1).process(note));
    when(note.getExecutionContext()).thenAnswer(invocation -> {
      ExecutionContext context = new ExecutionContext();
      context.setNoteId(NOTE_ID);
      return context;
    });
    when(note.getBindedInterpreterSettings(any())).thenReturn(List.of(setting));
    when(authorization.hasRunPermission(any(), eq(NOTE_ID))).thenReturn(true);
  }

  @Test
  void globalRestartRequiresAdminRole() {
    when(authentication.getPrincipal()).thenReturn("admin");
    assertEquals(403, api.restartSetting(null, SETTING_ID).getStatus());
    verifyNoInteractions(manager);
  }

  @Test
  void globalRestartRequiresAuthentication() {
    when(conf.isAnonymousAllowed()).thenReturn(true);
    when(authentication.isAuthenticated()).thenReturn(false);
    assertEquals(403, api.restartSetting(null, SETTING_ID).getStatus());
    verifyNoInteractions(manager);
  }

  @Test
  void adminCanRestartSettingGlobally() {
    when(authentication.hasRole("admin")).thenReturn(true);
    assertEquals(200, api.restartSetting(null, SETTING_ID).getStatus());
    assertTrue(setting.closed);
    verifyNoInteractions(notebook);
  }

  @Test
  void noteRunPermissionIsRequired() {
    when(authorization.hasRunPermission(Set.of(USER), NOTE_ID)).thenReturn(false);
    assertEquals(403, restartForNote());
    verifyNoInteractions(notebook, manager);
  }

  @Test
  void noteMustExist() throws Exception {
    when(notebook.processNote(eq(NOTE_ID), any())).thenAnswer(invocation ->
        invocation.<Notebook.NoteProcessor<Response>>getArgument(1).process(null));
    assertEquals(404, restartForNote());
    verify(manager, never()).restart(any(InterpreterSetting.class), any(ExecutionContext.class));
  }

  @Test
  void settingMustBeBoundToNote() throws Exception {
    option.setPerNote(InterpreterOption.SCOPED);
    when(note.getBindedInterpreterSettings(any())).thenReturn(List.of());
    assertEquals(403, restartForNote());
    verify(manager, never()).restart(any(InterpreterSetting.class), any(ExecutionContext.class));
  }

  @Test
  void callerMustBeAuthorizedToUseSetting() throws Exception {
    InterpreterOption restricted = new InterpreterOption() {
      @Override
      public List<String> getOwners() {
        return List.of("operators");
      }
    };
    restricted.setPerNote(InterpreterOption.SCOPED);
    restricted.setUserPermission(true);
    setting.setOption(restricted);

    assertEquals(403, restartForNote());
    verify(manager, never()).restart(any(InterpreterSetting.class), any(ExecutionContext.class));
  }

  @Test
  void sharedAcrossNotesRequiresAdmin() throws Exception {
    assertEquals(403, restartForNote());
    verify(manager, never()).restart(any(InterpreterSetting.class), any(ExecutionContext.class));

    when(authentication.hasRole("admin")).thenReturn(true);
    assertEquals(200, restartForNote());
    verifyNoteRestart();
  }

  @Test
  void existingProcessRequiresAdminEvenWithPerNoteOptions() throws Exception {
    option.setPerNote(InterpreterOption.ISOLATED);
    option.setExistingProcess(true);
    assertEquals(403, restartForNote());
    verify(manager, never()).restart(any(InterpreterSetting.class), any(ExecutionContext.class));
  }

  @ParameterizedTest
  @ValueSource(strings = {InterpreterOption.SCOPED, InterpreterOption.ISOLATED})
  void notebookUserCanRestartNoteSession(String perNote) throws Exception {
    option.setPerNote(perNote);
    assertEquals(200, restartForNote());
    verifyNoteRestart();
  }

  @Test
  void notebookUserCanRestartIsolatedNote() throws Exception {
    ExecutionContext context = new ExecutionContext();
    context.setNoteId(NOTE_ID);
    context.setInIsolatedMode(true);
    when(note.getExecutionContext()).thenReturn(context);

    assertEquals(200, restartForNote());
    verify(manager).restart(setting, context);
    assertTrue(context.isInIsolatedMode());
  }

  private int restartForNote() {
    JsonObject request = new JsonObject();
    request.addProperty("noteId", NOTE_ID);
    return api.restartSetting(request.toString(), SETTING_ID).getStatus();
  }

  private void verifyNoteRestart() throws Exception {
    ArgumentCaptor<ExecutionContext> context = ArgumentCaptor.forClass(ExecutionContext.class);
    verify(manager).restart(eq(setting), context.capture());
    assertEquals(NOTE_ID, context.getValue().getNoteId());
    assertEquals(USER, context.getValue().getUser());
  }

  private static class TestSetting extends InterpreterSetting {
    private transient boolean closed;

    @Override
    public void close() {
      closed = true;
    }
  }
}
