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

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Set;
import org.apache.zeppelin.interpreter.ExecutionContext;
import org.apache.zeppelin.interpreter.InterpreterException;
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

  private final Notebook notebook = mock(Notebook.class);
  private final Note note = mock(Note.class);
  private final AuthenticationService authentication = mock(AuthenticationService.class);
  private final AuthorizationService authorization = mock(AuthorizationService.class);
  private final InterpreterSettingManager manager = mock(InterpreterSettingManager.class);
  private final InterpreterSetting setting = new InterpreterSetting();
  private final InterpreterRestApi api =
      new InterpreterRestApi(notebook, authentication, authorization, null, manager, null);

  @BeforeEach
  void setUp() throws Exception {
    setting.setId(SETTING_ID);
    setting.setOption(new InterpreterOption(InterpreterOption.SCOPED, InterpreterOption.SHARED));
    when(authentication.getPrincipal()).thenReturn(USER);
    when(authentication.getAssociatedRoles()).thenReturn(Set.of());
    when(manager.get(SETTING_ID)).thenReturn(setting);
    when(manager.restartForNote(eq(setting), any(ExecutionContext.class))).thenReturn(true);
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
  void invalidJsonIsRejectedBeforeAuthorization() {
    assertEquals(400, api.restartSetting("{", SETTING_ID).getStatus());
    verifyNoInteractions(authentication, authorization, notebook, manager);
  }

  @Test
  void noteIdIsRequiredForLegacyRestartUrl() {
    assertEquals(400, api.restartSetting(null, SETTING_ID).getStatus());
    assertEquals(400, api.restartSetting("{}", SETTING_ID).getStatus());
    assertEquals(400, api.restartSetting("{\"noteId\":\"  \"}", SETTING_ID).getStatus());
    verifyNoInteractions(authentication, authorization, notebook, manager);
  }

  @ParameterizedTest
  @ValueSource(strings = {InterpreterOption.SCOPED, InterpreterOption.ISOLATED})
  void authenticatedNotebookUserCanRestartOwnPerUserTarget(String perUser) throws Exception {
    setting.setOption(new InterpreterOption(perUser, InterpreterOption.SHARED));

    Response response = restartForNoteResponse();
    assertEquals(200, response.getStatus());
    assertSettingResponse(response);
    verifyNoteRestart();
  }

  @Test
  void authenticatedNotebookUserCanRestartPerNoteScopedTarget() throws Exception {
    setting.setOption(new InterpreterOption(InterpreterOption.SHARED, InterpreterOption.SCOPED));

    Response response = restartForNoteResponse();
    assertEquals(200, response.getStatus());
    assertSettingResponse(response);
    verifyNoteRestart();
  }

  @Test
  void noteRunPermissionIsRequiredBeforeSettingLookup() {
    when(authorization.hasRunPermission(Set.of(USER), NOTE_ID)).thenReturn(false);

    assertEquals(403, restartForNote());
    verifyNoInteractions(notebook, manager);
  }

  @Test
  void missingSettingReturnsNotFoundWithoutLoadingNote() throws Exception {
    when(manager.get(SETTING_ID)).thenReturn(null);

    assertEquals(404, restartForNote());
    verifyNoInteractions(notebook);
    verify(manager, never()).restartForNote(any(), any());
  }

  @Test
  void missingNoteReturnsNotFoundWithoutRestart() throws Exception {
    when(notebook.processNote(eq(NOTE_ID), any())).thenAnswer(invocation ->
        invocation.<Notebook.NoteProcessor<Response>>getArgument(1).process(null));

    assertEquals(404, restartForNote());
    verify(manager, never()).restartForNote(any(), any());
  }

  @Test
  void settingMustBeBoundToNote() throws Exception {
    when(note.getBindedInterpreterSettings(any())).thenReturn(List.of());

    assertEquals(403, restartForNote());
    verify(manager, never()).restartForNote(any(), any());
  }

  @Test
  void callerMustBeAuthorizedToUseSetting() throws Exception {
    InterpreterOption restricted = new InterpreterOption() {
      @Override
      public List<String> getOwners() {
        return List.of("operators");
      }
    };
    restricted.setPerUser(InterpreterOption.SCOPED);
    restricted.setPerNote(InterpreterOption.SHARED);
    restricted.setUserPermission(true);
    setting.setOption(restricted);

    assertEquals(403, restartForNote());
    verify(manager, never()).restartForNote(any(), any());
  }

  @Test
  void sharedTargetIsRejectedWithoutClosingAnything() throws Exception {
    when(manager.restartForNote(eq(setting), any(ExecutionContext.class))).thenReturn(false);

    assertEquals(403, restartForNote());
    verify(manager).restartForNote(eq(setting), any(ExecutionContext.class));
    verify(manager, never()).close(any(String.class));
  }

  @Test
  void restartFailureReturnsServerError() throws Exception {
    when(manager.restartForNote(eq(setting), any(ExecutionContext.class)))
        .thenThrow(new InterpreterException("restart failed"));

    assertEquals(500, restartForNote());
  }

  @Test
  void globalRestartUsesSeparateEndpointWithoutApplicationRolePolicy() {
    Response response = api.restartSettingGlobally(SETTING_ID);
    assertEquals(200, response.getStatus());
    assertSettingResponse(response);
    verify(manager, never()).close(any(String.class));
    verifyNoInteractions(notebook, authorization);
  }

  @Test
  void missingGlobalSettingReturnsNotFoundWithoutClose() {
    when(manager.get(SETTING_ID)).thenReturn(null);

    assertEquals(404, api.restartSettingGlobally(SETTING_ID).getStatus());
    verify(manager, never()).close(any(String.class));
  }

  private int restartForNote() {
    return restartForNoteResponse().getStatus();
  }

  private Response restartForNoteResponse() {
    JsonObject request = new JsonObject();
    request.addProperty("noteId", NOTE_ID);
    return api.restartSetting(request.toString(), SETTING_ID);
  }

  private void assertSettingResponse(Response response) {
    JsonObject json = new Gson().fromJson((String) response.getEntity(), JsonObject.class);
    assertEquals("OK", json.get("status").getAsString());
    assertEquals(SETTING_ID, json.getAsJsonObject("body").get("id").getAsString());
  }

  private void verifyNoteRestart() throws Exception {
    ArgumentCaptor<ExecutionContext> context = ArgumentCaptor.forClass(ExecutionContext.class);
    verify(manager).restartForNote(eq(setting), context.capture());
    assertEquals(NOTE_ID, context.getValue().getNoteId());
    assertEquals(USER, context.getValue().getUser());
  }
}
