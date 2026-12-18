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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.display.AngularObject;
import org.apache.zeppelin.display.AngularObjectRegistryListener;
import org.apache.zeppelin.interpreter.Interpreter;
import org.apache.zeppelin.interpreter.InterpreterFactory;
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
  private ManagedInterpreterGroup group;
  private InterpreterSetting setting;
  private AuthorizationService authorization;
  private Notebook notebook;
  private Paragraph paragraph;
  private Note currentNote;
  private ZeppelinConfiguration configuration;
  private RemoteAngularObjectRegistry registry;

  @BeforeEach
  void setUp() throws Exception {
    configuration = mock(ZeppelinConfiguration.class);
    when(configuration.isAnonymousAllowed()).thenReturn(false);
    authorization = new AuthorizationService(mock(NoteManager.class),
        configuration, mock(ConfigStorage.class));
    String owner = "binding-owner";
    authorization.createNoteAuth(NOTE, new AuthenticationInfo(owner));
    authorization.setOwners(NOTE, Collections.singleton(owner));
    authorization.setWriters(NOTE, Collections.singleton(WRITER));
    authorization.setReaders(NOTE, Collections.singleton(READER));
    authorization.setRunners(NOTE, Collections.singleton(owner));

    group = mock(ManagedInterpreterGroup.class);
    registry = new RemoteAngularObjectRegistry(GROUP, null, group);
    when(group.getId()).thenReturn(GROUP);
    when(group.getAngularObjectRegistry()).thenReturn(registry);
    when(group.getRemoteInterpreterProcess()).thenReturn(process);
    when(process.isRunning()).thenReturn(true);
    setting = mock(InterpreterSetting.class);
    when(group.getInterpreterSetting()).thenReturn(setting);
    when(setting.isUserAuthorized(any())).thenReturn(true);
    when(setting.getInterpreterGroup(WRITER, NOTE)).thenReturn(group);
    when(setting.runIfUserAuthorized(any(), eq(group), any())).thenAnswer(call -> {
      InterpreterSetting.AuthorizedInterpreterGroupOperation operation = call.getArgument(2);
      operation.run(group);
      return true;
    });
    when(note.getBindedInterpreterSettings(any())).thenReturn(Collections.singletonList(setting));
    when(note.getInterpreterSettingForParagraph(any())).thenReturn(setting);
    currentNote = note;

    paragraph = mock(Paragraph.class, RETURNS_DEEP_STUBS);
    when(note.getParagraph(PARAGRAPH)).thenReturn(paragraph);
    when(paragraph.getBindedInterpreter().getInterpreterGroup()).thenReturn(group);
    when(paragraph.getBindedInterpreterForUser(WRITER).getInterpreterGroup()).thenReturn(group);
    when(paragraph.getBindedInterpreterForUser(READER).getInterpreterGroup()).thenReturn(group);
    notebook = mock(Notebook.class);
    when(notebook.processNote(eq(NOTE), any())).thenAnswer(
        call -> call.getArgument(1, NoteProcessor.class).process(currentNote));
    when(notebook.processNoteExclusive(eq(NOTE), any())).thenAnswer(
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
    verify(connections, times(3)).broadcastToReadersExcept(eq(NOTE), any(), eq(socket));
  }

  @Test
  void browserMutationsPublishExactlyOnceWithoutRegistryListenerEcho() throws IOException {
    AngularObjectRegistryListener listener = mock(AngularObjectRegistryListener.class);
    registry = new RemoteAngularObjectRegistry(GROUP, listener, group);
    when(group.getAngularObjectRegistry()).thenReturn(registry);

    send(OP.ANGULAR_OBJECT_CLIENT_BIND, WRITER, PARAGRAPH, "initial");
    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, PARAGRAPH, "edited");
    send(OP.ANGULAR_OBJECT_CLIENT_UNBIND, WRITER, PARAGRAPH, null);

    verifyNoInteractions(listener);
    verify(connections, times(3)).broadcastToReadersExcept(eq(NOTE), any(), eq(socket));
  }

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {
      "ANGULAR_OBJECT_CLIENT_BIND", "ANGULAR_OBJECT_UPDATED", "ANGULAR_OBJECT_CLIENT_UNBIND"})
  void stoppedProcessCannotPartiallyMutateTheServerMirror(OP op) throws IOException {
    when(process.isRunning()).thenReturn(false);
    AngularObject existing = null;
    if (op != OP.ANGULAR_OBJECT_CLIENT_BIND) {
      existing = registry.add(NAME, "initial", NOTE, PARAGRAPH, false);
    }

    send(op, WRITER, PARAGRAPH, "edited");

    response(OP.ERROR_INFO);
    if (op == OP.ANGULAR_OBJECT_CLIENT_BIND) {
      assertNull(registry.get(NAME, NOTE, PARAGRAPH));
    } else {
      assertEquals(existing, registry.get(NAME, NOTE, PARAGRAPH));
      assertEquals("initial", existing.get());
    }
    verify(note, never()).addOrUpdateAngularObject(anyString(), any());
    verify(note, never()).deleteAngularObject(GROUP, NOTE, PARAGRAPH, NAME);
    verifyNoInteractions(connections);
  }

  @Test
  void successfulMutationDoesNotReopenTheNoteBeforePublication() throws IOException {
    when(notebook.processNote(eq(NOTE), any())).thenThrow(
        new AssertionError("publication must stay inside processNoteExclusive"));

    send(OP.ANGULAR_OBJECT_CLIENT_BIND, WRITER, PARAGRAPH, "initial");

    assertEquals("initial", registry.get(NAME, NOTE, PARAGRAPH).get());
    verify(note).addOrUpdateAngularObject(eq(GROUP), any());
    verify(connections).broadcastToReadersExcept(eq(NOTE), any(), eq(socket));
    verify(socket, never()).send(anyString());
  }

  @Test
  void publicationOrderMatchesMutationCommitOrder() throws Exception {
    AngularObject binding = registry.add(NAME, "initial", NOTE, PARAGRAPH, false);
    ReentrantLock lifecycle = new ReentrantLock(true);
    AtomicInteger lifecycleAttempts = new AtomicInteger();
    CountDownLatch secondLifecycleAttempt = new CountDownLatch(1);
    when(notebook.processNoteExclusive(eq(NOTE), any())).thenAnswer(call -> {
      if (lifecycleAttempts.incrementAndGet() == 2) {
        secondLifecycleAttempt.countDown();
      }
      lifecycle.lock();
      try {
        return call.getArgument(1, NoteProcessor.class).process(currentNote);
      } finally {
        lifecycle.unlock();
      }
    });

    CountDownLatch firstPublicationEntered = new CountDownLatch(1);
    CountDownLatch releaseFirstPublication = new CountDownLatch(1);
    CountDownLatch secondRemoteMutation = new CountDownLatch(1);
    List<String> publishedValues = Collections.synchronizedList(new ArrayList<>());
    doAnswer(call -> {
      Message message = call.getArgument(1);
      AngularObject angularObject = message.getType("angularObject");
      publishedValues.add(String.valueOf(angularObject.get()));
      if ("first".equals(angularObject.get())) {
        firstPublicationEntered.countDown();
        assertTrue(releaseFirstPublication.await(5, TimeUnit.SECONDS));
      }
      return null;
    }).when(connections).broadcastToReadersExcept(eq(NOTE), any(), eq(socket));
    doAnswer(call -> {
      if ("second".equals(call.getArgument(3))) {
        secondRemoteMutation.countDown();
      }
      return null;
    }).when(process).updateRemoteAngularObject(eq(NAME), eq(NOTE), eq(PARAGRAPH), any());

    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> first = executor.submit(
          () -> send(OP.ANGULAR_OBJECT_UPDATED, WRITER, PARAGRAPH, "first"));
      assertTrue(firstPublicationEntered.await(5, TimeUnit.SECONDS));
      Future<?> second = executor.submit(
          () -> send(OP.ANGULAR_OBJECT_UPDATED, WRITER, PARAGRAPH, "second"));

      assertTrue(secondLifecycleAttempt.await(5, TimeUnit.SECONDS));
      assertFalse(secondRemoteMutation.await(0, TimeUnit.MILLISECONDS));
      releaseFirstPublication.countDown();
      first.get(5, TimeUnit.SECONDS);
      second.get(5, TimeUnit.SECONDS);
    } finally {
      releaseFirstPublication.countDown();
      executor.shutdownNow();
    }

    assertEquals(Arrays.asList("first", "second"), publishedValues);
    assertEquals("second", binding.get());
  }

  @Test
  void concurrentRemoveAndReaddCannotBeOverwrittenByAStaleUpdate() throws IOException {
    AngularObject original = registry.add(NAME, "initial", NOTE, PARAGRAPH, false);
    doAnswer(call -> {
      registry.remove(NAME, NOTE, PARAGRAPH, false);
      registry.add(NAME, "replacement", NOTE, PARAGRAPH, false);
      return null;
    }).when(process).updateRemoteAngularObject(NAME, NOTE, PARAGRAPH, "edited");

    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, PARAGRAPH, "edited");

    response(OP.ERROR_INFO);
    AngularObject replacement = registry.get(NAME, NOTE, PARAGRAPH);
    assertTrue(replacement != original);
    assertEquals("replacement", replacement.get());
    verify(note, never()).addOrUpdateAngularObject(anyString(), any());
    verifyNoInteractions(connections);
  }

  @Test
  void publicationRunsAfterTheWriterLeaseIsReleased() throws Exception {
    doAnswer(call -> {
      authorization.setWriters(NOTE, Collections.singleton(READER));
      return null;
    }).when(connections).broadcastToReadersExcept(eq(NOTE), any(), eq(socket));
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<?> operation = executor.submit(
          () -> send(OP.ANGULAR_OBJECT_CLIENT_BIND, WRITER, PARAGRAPH, "initial"));
      operation.get(5, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }
    assertEquals(Collections.singleton(READER), authorization.getWriters(NOTE));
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

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {
      "ANGULAR_OBJECT_CLIENT_BIND", "ANGULAR_OBJECT_UPDATED", "ANGULAR_OBJECT_CLIENT_UNBIND"})
  void settingAuthorizationIsRecheckedAtTheMutationBoundary(OP op) throws IOException {
    when(setting.runIfUserAuthorized(any(), eq(group), any())).thenReturn(false);
    AngularObject binding = registry.add(NAME, "initial", NOTE, PARAGRAPH, false);

    send(op, WRITER, PARAGRAPH, "edited");

    Message response = response(OP.AUTH_INFO);
    assertEquals("Insufficient privileges", response.get("info"));
    assertEquals(binding, registry.get(NAME, NOTE, PARAGRAPH));
    assertEquals("initial", binding.get());
    verify(note, never()).addOrUpdateAngularObject(anyString(), any());
    verify(note, never()).deleteAngularObject(GROUP, NOTE, PARAGRAPH, NAME);
    verifyNoInteractions(connections, process);
  }

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {
      "ANGULAR_OBJECT_CLIENT_BIND", "ANGULAR_OBJECT_CLIENT_UNBIND"})
  void restrictedSettingIsDeniedBeforeInterpreterResolution(OP op) throws Exception {
    when(setting.isUserAuthorized(any())).thenReturn(false);
    AngularObject binding = registry.add(NAME, "initial", NOTE, PARAGRAPH, false);
    clearInvocations(paragraph);

    send(op, WRITER, PARAGRAPH, "edited");

    Message response = response(OP.AUTH_INFO);
    assertEquals("Insufficient privileges", response.get("info"));
    assertEquals(binding, registry.get(NAME, NOTE, PARAGRAPH));
    verify(paragraph, never()).getBindedInterpreter();
    verifyNoInteractions(connections, process);
  }

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {
      "ANGULAR_OBJECT_CLIENT_BIND", "ANGULAR_OBJECT_UPDATED", "ANGULAR_OBJECT_CLIENT_UNBIND"})
  void writerRevocationBeforeTheFinalBoundaryDeniesEveryMutation(OP op) throws IOException {
    AngularObject binding = registry.add(NAME, "initial", NOTE, PARAGRAPH, false);
    when(notebook.processNoteExclusive(eq(NOTE), any())).thenAnswer(call -> {
      authorization.setWriters(NOTE, Collections.singleton(READER));
      return call.getArgument(1, NoteProcessor.class).process(currentNote);
    });

    send(op, WRITER, PARAGRAPH, "edited");

    Message response = response(OP.AUTH_INFO);
    assertEquals("Insufficient privileges", response.get("info"));
    assertEquals(binding, registry.get(NAME, NOTE, PARAGRAPH));
    assertEquals("initial", binding.get());
    verify(note, never()).addOrUpdateAngularObject(anyString(), any());
    verify(note, never()).deleteAngularObject(GROUP, NOTE, PARAGRAPH, NAME);
    verifyNoInteractions(connections, process);
  }

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {
      "ANGULAR_OBJECT_CLIENT_BIND", "ANGULAR_OBJECT_UPDATED", "ANGULAR_OBJECT_CLIENT_UNBIND"})
  void removedNoteBeforeTheFinalBoundaryDeniesEveryMutation(OP op) throws IOException {
    AngularObject binding = registry.add(NAME, "initial", NOTE, PARAGRAPH, false);
    when(notebook.processNoteExclusive(eq(NOTE), any())).thenAnswer(
        call -> call.getArgument(1, NoteProcessor.class).process(null));

    send(op, WRITER, PARAGRAPH, "edited");

    Message response = response(OP.AUTH_INFO);
    assertEquals("Insufficient privileges", response.get("info"));
    assertEquals(binding, registry.get(NAME, NOTE, PARAGRAPH));
    assertEquals("initial", binding.get());
    verify(note, never()).addOrUpdateAngularObject(anyString(), any());
    verify(note, never()).deleteAngularObject(GROUP, NOTE, PARAGRAPH, NAME);
    verifyNoInteractions(connections, process);
  }

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {
      "ANGULAR_OBJECT_CLIENT_BIND", "ANGULAR_OBJECT_UPDATED", "ANGULAR_OBJECT_CLIENT_UNBIND"})
  void anonymousModePreservesExistingWriteSemantics(OP op) throws IOException {
    when(configuration.isAnonymousAllowed()).thenReturn(true);
    when(setting.getInterpreterGroup(READER, NOTE)).thenReturn(group);
    if (op != OP.ANGULAR_OBJECT_CLIENT_BIND) {
      registry.add(NAME, "initial", NOTE, PARAGRAPH, false);
    }

    send(op, READER, PARAGRAPH, "edited");

    verify(socket, never()).send(anyString());
    if (op == OP.ANGULAR_OBJECT_CLIENT_UNBIND) {
      assertNull(registry.get(NAME, NOTE, PARAGRAPH));
    } else {
      assertEquals("edited", registry.get(NAME, NOTE, PARAGRAPH).get());
    }
  }

  @Test
  void personalizedBindUsesTheAuthenticatedUsersParagraph() throws Exception {
    InterpreterFactory interpreterFactory = mock(InterpreterFactory.class);
    Interpreter callerInterpreter = mock(Interpreter.class);
    when(note.getInterpreterFactory()).thenReturn(interpreterFactory);
    when(note.getExecutionContext()).thenAnswer(call ->
        new org.apache.zeppelin.interpreter.ExecutionContext(null, NOTE, "test"));
    when(interpreterFactory.getInterpreter(eq("test"), any())).thenReturn(callerInterpreter);
    when(callerInterpreter.getInterpreterGroup()).thenReturn(group);
    Paragraph masterParagraph = new Paragraph(PARAGRAPH, note, null);
    masterParagraph.setText("%test explicit interpreter");
    when(note.isPersonalizedMode()).thenReturn(true);
    when(note.getParagraph(PARAGRAPH)).thenReturn(masterParagraph);

    send(OP.ANGULAR_OBJECT_CLIENT_BIND, WRITER, PARAGRAPH, "personalized");

    ArgumentCaptor<org.apache.zeppelin.interpreter.ExecutionContext> context =
        ArgumentCaptor.forClass(org.apache.zeppelin.interpreter.ExecutionContext.class);
    verify(interpreterFactory).getInterpreter(eq("test"), context.capture());
    assertEquals(WRITER, context.getValue().getUser());
    assertNull(context.getValue().getInterpreterGroupId());
    assertEquals("personalized", registry.get(NAME, NOTE, PARAGRAPH).get());
    verify(socket, never()).send(anyString());
  }

  @Test
  void bindAndUnbindUseTheAuthenticatedUsersInterpreterGroup() throws Exception {
    ManagedInterpreterGroup callerGroup = mock(ManagedInterpreterGroup.class);
    RemoteAngularObjectRegistry callerRegistry =
        new RemoteAngularObjectRegistry("caller-group", null, callerGroup);
    when(callerGroup.getId()).thenReturn("caller-group");
    when(callerGroup.getInterpreterSetting()).thenReturn(setting);
    when(callerGroup.getAngularObjectRegistry()).thenReturn(callerRegistry);
    when(callerGroup.getRemoteInterpreterProcess()).thenReturn(process);
    when(paragraph.getBindedInterpreterForUser(WRITER).getInterpreterGroup())
        .thenReturn(callerGroup);
    when(setting.runIfUserAuthorized(any(), eq(callerGroup), any())).thenAnswer(call -> {
      InterpreterSetting.AuthorizedInterpreterGroupOperation operation = call.getArgument(2);
      operation.run(callerGroup);
      return true;
    });
    clearInvocations(paragraph);

    send(OP.ANGULAR_OBJECT_CLIENT_BIND, WRITER, PARAGRAPH, "caller-value");

    assertEquals("caller-value", callerRegistry.get(NAME, NOTE, PARAGRAPH).get());
    assertNull(registry.get(NAME, NOTE, PARAGRAPH));
    verify(paragraph).getBindedInterpreterForUser(WRITER);
    verify(paragraph, never()).getBindedInterpreter();

    send(OP.ANGULAR_OBJECT_CLIENT_UNBIND, WRITER, PARAGRAPH, null);

    assertNull(callerRegistry.get(NAME, NOTE, PARAGRAPH));
    verify(paragraph, times(2)).getBindedInterpreterForUser(WRITER);
  }

  @Test
  void writerRevocationWaitsForAnAdmittedMutation() throws Exception {
    CountDownLatch mutationEntered = new CountDownLatch(1);
    CountDownLatch releaseMutation = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> mutation = executor.submit(() -> authorization.runIfWriter(
          NOTE, Collections.singleton(WRITER), () -> {
            mutationEntered.countDown();
            try {
              assertTrue(releaseMutation.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              throw new IOException(e);
            }
          }));
      assertTrue(mutationEntered.await(5, TimeUnit.SECONDS));
      Future<?> revocation = executor.submit(() -> {
        authorization.setWriters(NOTE, Collections.singleton(READER));
        return null;
      });

      assertThrows(TimeoutException.class, () -> revocation.get(100, TimeUnit.MILLISECONDS));
      releaseMutation.countDown();
      mutation.get(5, TimeUnit.SECONDS);
      revocation.get(5, TimeUnit.SECONDS);
    } finally {
      releaseMutation.countDown();
      executor.shutdownNow();
    }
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

    assertEquals(Collections.singletonList(restrictedSetting),
        restrictedNote.getBindedInterpreterSettings(Collections.singletonList(WRITER)));

    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, PARAGRAPH, "edited");

    Message response = response(OP.AUTH_INFO);
    assertEquals("Insufficient privileges", response.get("info"));
    assertEquals("initial", binding.get());
    assertTrue(restrictedNote.getAngularObjects(GROUP).isEmpty());
    verifyNoInteractions(connections, process);
  }

  @Test
  void writerCannotUpdateBindingsOutsideTheRequestedNote() throws IOException {
    AngularObject shared = registry.add(NAME, "global", null, null, false);
    AngularObject other = registry.add(NAME, "other note", "other-note", null, false);

    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, null, "edited");

    Message response = response(OP.AUTH_INFO);
    assertEquals("Insufficient privileges", response.get("info"));
    assertEquals("global", shared.get());
    assertEquals("other note", other.get());
    verify(note, never()).addOrUpdateAngularObject(anyString(), any());
    verifyNoInteractions(connections, process);
  }

  @Test
  void paragraphUpdateRejectsAGroupBoundToAnotherParagraphSetting() throws IOException {
    InterpreterSetting otherSetting = mock(InterpreterSetting.class);
    ManagedInterpreterGroup otherGroup = mock(ManagedInterpreterGroup.class);
    RemoteAngularObjectRegistry otherRegistry =
        new RemoteAngularObjectRegistry(GROUP, null, otherGroup);
    when(otherGroup.getId()).thenReturn(GROUP);
    when(otherGroup.getInterpreterSetting()).thenReturn(otherSetting);
    when(otherGroup.getAngularObjectRegistry()).thenReturn(otherRegistry);
    when(otherGroup.getRemoteInterpreterProcess()).thenReturn(process);
    when(otherSetting.getInterpreterGroup(WRITER, NOTE)).thenReturn(otherGroup);
    when(otherSetting.runIfUserAuthorized(any(), eq(otherGroup), any())).thenAnswer(call -> {
      InterpreterSetting.AuthorizedInterpreterGroupOperation operation = call.getArgument(2);
      operation.run(otherGroup);
      return true;
    });
    when(note.getBindedInterpreterSettings(any()))
        .thenReturn(Collections.singletonList(otherSetting));
    AngularObject binding = otherRegistry.add(NAME, "initial", NOTE, PARAGRAPH, false);

    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, PARAGRAPH, "edited");

    Message response = response(OP.AUTH_INFO);
    assertEquals("Insufficient privileges", response.get("info"));
    assertEquals("initial", binding.get());
    verify(note, never()).addOrUpdateAngularObject(anyString(), any());
    verifyNoInteractions(connections);
  }

  @Test
  void notebookFallbackRequiresTheRequestedParagraphsExactSetting() throws IOException {
    InterpreterSetting otherSetting = mock(InterpreterSetting.class);
    ManagedInterpreterGroup otherGroup = mock(ManagedInterpreterGroup.class);
    RemoteAngularObjectRegistry otherRegistry =
        new RemoteAngularObjectRegistry(GROUP, null, otherGroup);
    when(otherGroup.getId()).thenReturn(GROUP);
    when(otherGroup.getInterpreterSetting()).thenReturn(otherSetting);
    when(otherGroup.getAngularObjectRegistry()).thenReturn(otherRegistry);
    when(otherGroup.getRemoteInterpreterProcess()).thenReturn(process);
    when(otherSetting.getInterpreterGroup(WRITER, NOTE)).thenReturn(otherGroup);
    when(otherSetting.runIfUserAuthorized(any(), eq(otherGroup), any())).thenAnswer(call -> {
      InterpreterSetting.AuthorizedInterpreterGroupOperation operation = call.getArgument(2);
      operation.run(otherGroup);
      return true;
    });
    when(note.getBindedInterpreterSettings(any()))
        .thenReturn(Collections.singletonList(otherSetting));
    AngularObject binding = otherRegistry.add(NAME, "initial", NOTE, null, false);

    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, PARAGRAPH, "edited");

    Message response = response(OP.AUTH_INFO);
    assertEquals("Insufficient privileges", response.get("info"));
    assertEquals("initial", binding.get());
    verifyNoInteractions(connections);
  }

  @Test
  void notebookFallbackRejectsARemovedParagraph() throws IOException {
    when(note.getParagraph("removed-paragraph")).thenReturn(null);
    AngularObject binding = registry.add(NAME, "initial", NOTE, null, false);

    send(OP.ANGULAR_OBJECT_UPDATED, WRITER, "removed-paragraph", "edited");

    Message response = response(OP.AUTH_INFO);
    assertEquals("Insufficient privileges", response.get("info"));
    assertEquals("initial", binding.get());
    verifyNoInteractions(connections, process);
  }

  @Test
  void missingUnbindIsDeniedWithoutRemoteMutationOrPublication() throws IOException {
    send(OP.ANGULAR_OBJECT_CLIENT_UNBIND, WRITER, PARAGRAPH, null);

    Message response = response(OP.AUTH_INFO);
    assertEquals("Insufficient privileges", response.get("info"));
    verify(note, never()).deleteAngularObject(GROUP, NOTE, PARAGRAPH, NAME);
    verify(process, never()).callRemoteFunction(any());
    verifyNoInteractions(connections);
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
