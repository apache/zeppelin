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

package org.apache.zeppelin.socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.Collections;

import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.display.AngularObject;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.interpreter.remote.RemoteAngularObjectRegistry;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteManager;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Notebook.NoteProcessor;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.service.NotebookService;
import org.apache.zeppelin.service.ServiceContext;
import org.apache.zeppelin.storage.ConfigStorage;
import org.apache.zeppelin.ticket.TicketContainer;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

class NotebookServerAngularObjectTest {
  private static final String NOTE = "note";
  private static final String PARAGRAPH = "paragraph";
  private static final String GROUP = "group";
  private static final String WRITER = "binding-writer";
  private static final String READER = "binding-reader";
  private static final String NAME = "formValue";

  private final NotebookServer server = new NotebookServer();
  private final ConnectionManager connections = mock(ConnectionManager.class);
  private final NotebookSocket socket = mock(NotebookSocket.class);
  private final Note note = mock(Note.class);
  private final RemoteInterpreterProcess process = mock(RemoteInterpreterProcess.class);
  private Note currentNote;
  private ZeppelinConfiguration configuration;
  private RemoteAngularObjectRegistry registry;

  @BeforeEach
  void setUp() throws Exception {
    configuration = mock(ZeppelinConfiguration.class);
    when(configuration.isAnonymousAllowed()).thenReturn(false);
    AuthorizationService authorization = new AuthorizationService(mock(NoteManager.class),
        configuration, mock(ConfigStorage.class));
    String owner = "binding-owner";
    authorization.createNoteAuth(NOTE, new AuthenticationInfo(owner));
    authorization.setOwners(NOTE, Collections.singleton(owner));
    authorization.setWriters(NOTE, Collections.singleton(WRITER));
    authorization.setReaders(NOTE, Collections.singleton(READER));
    authorization.setRunners(NOTE, Collections.singleton(owner));

    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    registry = new RemoteAngularObjectRegistry(GROUP, null, group);
    when(group.getId()).thenReturn(GROUP);
    when(group.getAngularObjectRegistry()).thenReturn(registry);
    when(group.getRemoteInterpreterProcess()).thenReturn(process);
    InterpreterSetting setting = mock(InterpreterSetting.class);
    when(setting.getInterpreterGroup(WRITER, NOTE)).thenReturn(group);
    when(note.getBindedInterpreterSettings(any())).thenReturn(Collections.singletonList(setting));
    currentNote = note;

    Paragraph paragraph = mock(Paragraph.class, RETURNS_DEEP_STUBS);
    when(note.getParagraph(PARAGRAPH)).thenReturn(paragraph);
    when(paragraph.getBindedInterpreter().getInterpreterGroup()).thenReturn(group);
    Notebook notebook = mock(Notebook.class);
    when(notebook.processNote(eq(NOTE), any())).thenAnswer(
        call -> call.getArgument(1, NoteProcessor.class).process(currentNote));
    NotebookService service = new NotebookService(notebook, authorization, configuration, null);
    server.setNotebook(() -> notebook);
    server.setNotebookService(() -> service);
    server.setZeppelinConfiguration(configuration);
    server.setAuthorizationService(authorization);
    server.setConnectionManager(connections);
  }

  @AfterEach
  void removeTickets() {
    TicketContainer.instance.removeTicket(WRITER);
    TicketContainer.instance.removeTicket(READER);
  }

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {
      "ANGULAR_OBJECT_CLIENT_BIND", "ANGULAR_OBJECT_UPDATED", "ANGULAR_OBJECT_CLIENT_UNBIND"})
  void readerCannotMutateBindings(OP op) throws IOException {
    AngularObject binding = registry.add(NAME, "initial", NOTE, PARAGRAPH, false);

    send(op, READER, PARAGRAPH, "edited");

    Message response = response(OP.AUTH_INFO);
    assertEquals("Insufficient privileges", response.get("info"));
    assertEquals(binding, registry.get(NAME, NOTE, PARAGRAPH));
    assertEquals("initial", binding.get());
    verify(note, never()).addOrUpdateAngularObject(anyString(), any());
    verify(note, never()).deleteAngularObject(GROUP, NOTE, PARAGRAPH, NAME);
    verifyNoInteractions(connections, process);
  }

  @Test
  void writerCanBindUpdateAndUnbindParagraphValue() throws IOException {
    send(OP.ANGULAR_OBJECT_CLIENT_BIND, WRITER, PARAGRAPH, "initial");
    AngularObject binding = registry.get(NAME, NOTE, PARAGRAPH);
    assertEquals("initial", binding.get());

    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, PARAGRAPH, "edited");
    assertEquals("edited", binding.get());
    verify(note, times(2)).addOrUpdateAngularObject(GROUP, binding);
    verify(process).updateRemoteAngularObject(NAME, NOTE, PARAGRAPH, "edited");

    send(OP.ANGULAR_OBJECT_CLIENT_UNBIND, WRITER, PARAGRAPH, null);
    assertNull(registry.get(NAME, NOTE, PARAGRAPH));
    verify(note).deleteAngularObject(GROUP, NOTE, PARAGRAPH, NAME);
    verify(socket, never()).send(anyString());
  }

  @Test
  void writerCanUpdateNotebookValue() throws IOException {
    AngularObject binding = registry.add(NAME, "initial", NOTE, null, false);

    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, null, "edited");

    assertEquals("edited", binding.get());
    verify(note).addOrUpdateAngularObject(GROUP, binding);
    verify(process).updateRemoteAngularObject(NAME, NOTE, null, "edited");
    verify(socket, never()).send(anyString());
  }

  @Test
  void paragraphUpdateFallsBackToNotebookValue() throws IOException {
    AngularObject binding = registry.add(NAME, "initial", NOTE, null, false);

    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, PARAGRAPH, "edited");

    assertEquals("edited", binding.get());
    verify(note).addOrUpdateAngularObject(GROUP, binding);
    verify(process).updateRemoteAngularObject(NAME, NOTE, null, "edited");
    verify(socket, never()).send(anyString());
  }

  @Test
  void writerCannotUpdateThroughUnauthorizedDefaultInterpreter() throws IOException {
    ManagedInterpreterGroup restrictedGroup = mock(ManagedInterpreterGroup.class);
    RemoteAngularObjectRegistry restrictedRegistry =
        new RemoteAngularObjectRegistry(GROUP, null, restrictedGroup);
    when(restrictedGroup.getId()).thenReturn(GROUP);
    when(restrictedGroup.getAngularObjectRegistry()).thenReturn(restrictedRegistry);
    when(restrictedGroup.getRemoteInterpreterProcess()).thenReturn(process);

    InterpreterSetting restrictedSetting = mock(InterpreterSetting.class);
    when(restrictedSetting.getGroup()).thenReturn("restricted");
    when(restrictedSetting.isUserAuthorized(any())).thenReturn(false);
    when(restrictedSetting.getInterpreterGroup(WRITER, NOTE)).thenReturn(restrictedGroup);
    InterpreterSettingManager settingManager = mock(InterpreterSettingManager.class);
    when(settingManager.getByName("restricted")).thenReturn(restrictedSetting);
    when(settingManager.get()).thenReturn(Collections.singletonList(restrictedSetting));

    Note restrictedNote = new Note("/restricted", "restricted", null, settingManager, null, null,
        Collections.emptyList(), configuration, null);
    restrictedNote.setId(NOTE);
    currentNote = restrictedNote;
    AngularObject binding = restrictedRegistry.add(NAME, "initial", NOTE, PARAGRAPH, false);

    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, PARAGRAPH, "edited");

    response(OP.ERROR_INFO);
    assertEquals("initial", binding.get());
    assertTrue(restrictedNote.getAngularObjects(GROUP).isEmpty());
    verifyNoInteractions(connections, process);
  }

  @Test
  void writerCannotUpdateBindingsOutsideTheRequestedNote() throws IOException {
    AngularObject shared = registry.add(NAME, "global", null, null, false);
    AngularObject other = registry.add(NAME, "other note", "other-note", null, false);

    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, null, "edited");

    response(OP.ERROR_INFO);
    assertEquals("global", shared.get());
    assertEquals("other note", other.get());
    verify(note, never()).addOrUpdateAngularObject(anyString(), any());
    verifyNoInteractions(connections, process);
  }

  @Test
  void permissionWrappersDispatchToLegacyOverrides() throws Exception {
    LegacyOverrideNotebookServer compatibilityServer = new LegacyOverrideNotebookServer();
    NotebookService service = mock(NotebookService.class);
    when(service.checkAngularObjectWritePermission(eq(NOTE), any(), any())).thenReturn(true);
    compatibilityServer.setNotebookService(() -> service);
    Message message = new Message(OP.ANGULAR_OBJECT_CLIENT_BIND).put("noteId", NOTE);
    ServiceContext context = mock(ServiceContext.class);

    compatibilityServer.angularObjectClientBind(socket, context, message);
    compatibilityServer.angularObjectClientUnbind(socket, context, message);

    assertTrue(compatibilityServer.bindCalled);
    assertTrue(compatibilityServer.unbindCalled);
  }

  private void send(OP op, String user, String paragraphId, Object value) {
    Message message = new Message(op).put("noteId", NOTE).put("paragraphId", paragraphId)
        .put("interpreterGroupId", GROUP).put("name", NAME).put("value", value);
    message.principal = user;
    message.ticket = TicketContainer.instance.getTicketEntry(user, Collections.emptySet()).getTicket();
    when(socket.getUser()).thenReturn(user);
    server.onMessage(socket, message.toJson());
  }

  private Message response(OP op) throws IOException {
    ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
    verify(socket).send(response.capture());
    Message message = server.deserializeMessage(response.getValue());
    assertEquals(op, message.op);
    return message;
  }

  private static final class LegacyOverrideNotebookServer extends NotebookServer {
    private boolean bindCalled;
    private boolean unbindCalled;

    @Override
    protected void angularObjectClientBind(NotebookSocket conn, Message fromMessage) {
      bindCalled = true;
    }

    @Override
    protected void angularObjectClientUnbind(NotebookSocket conn, Message fromMessage) {
      unbindCalled = true;
    }
  }
}
