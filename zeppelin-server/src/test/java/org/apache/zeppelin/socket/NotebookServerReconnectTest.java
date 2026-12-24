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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.SendHandler;
import jakarta.websocket.Session;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.Interpreter;
import org.apache.zeppelin.interpreter.InterpreterFactory;
import org.apache.zeppelin.interpreter.InterpreterNotFoundException;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.scheduler.AbstractScheduler;
import org.apache.zeppelin.scheduler.Job;
import org.apache.zeppelin.user.Credentials;
import org.apache.zeppelin.service.NotebookService;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class NotebookServerReconnectTest {
  private final NotebookServer server = new NotebookServer();
  private final NotebookSocket socket = mock(NotebookSocket.class);
  private final ConnectionManager connections = mock(ConnectionManager.class);
  private final AuthorizationService permissions = mock(AuthorizationService.class);
  private Note note;

  @BeforeEach
  void setUp() throws Exception {
    ZeppelinConfiguration conf = mock(ZeppelinConfiguration.class);
    when(conf.isAnonymousAllowed()).thenReturn(true);
    Notebook notebook = mock(Notebook.class);
    when(notebook.getConf()).thenReturn(conf);
    when(conf.getString(ZeppelinConfiguration.ConfVars.ZEPPELIN_NOTEBOOK_HOMESCREEN)).thenReturn("n");
    when(notebook.processNote(eq("n"), any())).thenAnswer(call ->
        call.<Notebook.NoteProcessor<?>>getArgument(1).process(note));
    note = spy(new Note("/queued", "md", mock(InterpreterFactory.class), mock(InterpreterSettingManager.class),
        null, null, List.of(), conf, null));
    doReturn(List.of()).when(note).getBindedInterpreterSettings(any());
    note.setId("n");
    NotebookService service = new NotebookService(notebook, permissions, conf, null);
    server.setZeppelinConfiguration(conf);
    server.setNotebook(() -> notebook);
    server.setNotebookService(() -> service);
    server.setConnectionManager(connections);
    server.setAuthorizationService(permissions);
  }

  private TestScheduler stubInterpreter() throws Exception {
    TestScheduler scheduler = new TestScheduler();
    Interpreter interpreter = mock(Interpreter.class);
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    InterpreterSetting setting = mock(InterpreterSetting.class);
    when(note.getInterpreterFactory().getInterpreter(eq("md"), any())).thenReturn(interpreter);
    when(interpreter.getScheduler()).thenReturn(scheduler);
    when(interpreter.getInterpreterGroup()).thenReturn(group);
    when(interpreter.getFormType()).thenReturn(Interpreter.FormType.NONE);
    when(interpreter.interpret(any(String.class), any()))
        .thenReturn(new InterpreterResult(InterpreterResult.Code.SUCCESS));
    when(group.getInterpreterSetting()).thenReturn(setting);
    when(setting.getStatus()).thenReturn(InterpreterSetting.Status.READY);
    when(setting.isUserAuthorized(any())).thenReturn(true);
    note.setCredentials(new Credentials());
    return scheduler;
  }

  private static final class TestScheduler extends AbstractScheduler {
    TestScheduler() {
      super("reconnect");
    }

    @Override
    public void runJobInScheduler(Job<?> job) {
      runJob(job);
    }

    @Override
    public void stop(int timeout, TimeUnit unit) {
      stop();
    }

    void runNext() {
      runJobInScheduler(queue.remove());
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void replayedRunAppendsOnlyIfTheParagraphWasLastWhenRequested(boolean deleteFirst)
      throws Exception {
    when(permissions.isRunner(eq("n"), anySet())).thenReturn(true);
    when(permissions.isWriter(eq("n"), anySet())).thenReturn(true);
    TestScheduler scheduler = stubInterpreter();
    Paragraph run = spy(new Paragraph("run", note, null));
    note.getParagraphs().add(run);
    note.getParagraphs().add(new Paragraph("remove", note, null));

    String runRequest = new Message(OP.RUN_PARAGRAPH).withMsgId("run-request")
        .put("noteId", "n").put("id", "run").put("paragraph", "%md hello").toJson();
    String deleteRequest = new Message(OP.PARAGRAPH_REMOVE).put("noteId", "n")
        .put("id", "remove").toJson();
    server.onMessage(socket, deleteFirst ? deleteRequest : runRequest);
    server.onMessage(socket, deleteFirst ? runRequest : deleteRequest);

    verify(run).submit(eq(null), eq("%md hello"), any());
    assertEquals(List.of(run), note.getParagraphs());
    assertEquals(Job.Status.PENDING, run.getStatus());
    scheduler.runNext();
    assertEquals(Job.Status.FINISHED, run.getStatus());

    ArgumentCaptor<Message> events = ArgumentCaptor.forClass(Message.class);
    verify(connections, times(deleteFirst ? 2 : 1)).broadcast(eq("n"), events.capture());
    assertEquals(OP.PARAGRAPH_REMOVED, events.getAllValues().get(0).op);
    assertEquals("remove", events.getAllValues().get(0).get("id"));
    if (deleteFirst) {
      assertEquals(2, note.getParagraphCount());
      Message added = events.getAllValues().get(1);
      assertEquals(OP.PARAGRAPH_ADDED, added.op);
      assertEquals("run-request", added.msgId);
      assertEquals(note.getParagraph(1), added.get("paragraph"));
    } else {
      assertEquals(List.of(run), note.getParagraphs());
    }
  }

  @Test
  void queuedCommitsKeepTheirTargetAndOrderAcrossNoteChanges() {
    when(connections.getAssociatedNoteId(socket)).thenReturn("other");
    when(permissions.isWriter(eq("n"), anySet())).thenReturn(true);
    Paragraph paragraph = new Paragraph("p", note, null);
    note.getParagraphs().add(paragraph);

    for (String text : List.of("first", "second")) {
      server.onMessage(socket, new Message(OP.COMMIT_PARAGRAPH).put("noteId", "n")
          .put("id", "p").put("paragraph", text)
          .put("config", Map.of()).put("params", Map.of()).toJson());
      assertEquals(text, paragraph.getText());
    }
  }

  @Test
  void confirmationReadsTheRequestedNoteEvenAfterTheSocketJoinsAnotherNote() throws Exception {
    when(connections.getAssociatedNoteId(socket)).thenReturn("other");
    when(permissions.isReader(eq("n"), anySet())).thenReturn(true);
    Paragraph paragraph = new Paragraph("p", note, null);
    paragraph.setText("saved draft");
    note.getParagraphs().add(paragraph);

    server.onMessage(socket, new Message(OP.GET_PARAGRAPH).withMsgId("confirm")
        .put("noteId", "n").put("id", "p").put("textOnly", true).toJson());

    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket).send(sent.capture());
    Message reply = server.deserializeMessage(sent.getValue());
    assertEquals(OP.GET_PARAGRAPH, reply.op);
    assertEquals("confirm", reply.msgId);
    assertEquals("saved draft", reply.get("text"));
  }

  @Test
  void missingParagraphTerminatesConfirmationWithoutAnEditorUpdate() throws Exception {
    when(permissions.isReader(eq("n"), anySet())).thenReturn(true);
    server.onMessage(socket, new Message(OP.GET_PARAGRAPH).withMsgId("confirm")
        .put("noteId", "n").put("id", "missing").put("textOnly", true).toJson());

    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket).send(sent.capture());
    Message reply = server.deserializeMessage(sent.getValue());
    assertEquals(OP.GET_PARAGRAPH, reply.op);
    assertEquals("confirm", reply.msgId);
    assertEquals(null, reply.get("text"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void preStartFailureRepliesToTheOriginatingSocket(boolean stopped) throws Exception {
    when(connections.getAssociatedNoteId(socket)).thenReturn("other");
    when(permissions.isRunner(eq("n"), anySet())).thenReturn(true);
    when(permissions.isWriter(eq("n"), anySet())).thenReturn(true);
    TestScheduler scheduler = stubInterpreter();
    when(note.getInterpreterFactory().getInterpreter(eq("missing"), any()))
        .thenThrow(new InterpreterNotFoundException("missing"));
    Paragraph paragraph = new Paragraph("p", note, null);
    note.getParagraphs().add(paragraph);

    if (!stopped) {
      server.onMessage(socket, new Message(OP.RUN_PARAGRAPH).withMsgId("first")
          .put("noteId", "n").put("id", "p").put("paragraph", "%md active").toJson());
    }
    server.onMessage(socket, new Message(OP.RUN_PARAGRAPH).withMsgId("failed")
        .put("noteId", "n").put("id", "p").put("paragraph", stopped ? "%md queued" : "%missing")
        .toJson());

    verify(socket, never()).send(any(String.class));
    if (stopped) {
      scheduler.stop();
    } else {
      scheduler.runNext();
    }
    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket).send(sent.capture());
    Message status = server.deserializeMessage(sent.getValue());
    assertEquals(OP.PARAGRAPH_STATUS, status.op);
    assertEquals("failed", status.msgId);
    assertEquals(stopped ? "ABORT" : "ERROR", status.get("status"));
  }

  @Test
  void queuedRunWithoutWritePermissionSubmitsStoredText() throws Exception {
    when(permissions.isRunner(eq("n"), anySet())).thenReturn(true);
    stubInterpreter();
    Paragraph stored = new Paragraph("p", note, null);
    stored.setText("%md stored");
    Paragraph paragraph = spy(stored);
    note.getParagraphs().add(paragraph);

    server.onMessage(socket, new Message(OP.RUN_PARAGRAPH).withMsgId("runner")
        .put("noteId", "n").put("id", "p").put("paragraph", "%md edited").toJson());

    verify(paragraph).submit(eq(null), eq("%md stored"), any());
    verify(paragraph, never()).setText(any());
    verify(socket, never()).send(any(String.class));
  }

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {"GET_NOTE", "RELOAD_NOTE", "GET_HOME_NOTE"})
  void terminalUpdateCannotOvertakePendingNoteSnapshot(OP op) throws Exception {
    Notebook notebook = server.getNotebook();
    when(notebook.processNote(eq("n"), eq(op == OP.RELOAD_NOTE), any())).thenAnswer(call ->
        call.<Notebook.NoteProcessor<?>>getArgument(2).process(note));
    when(permissions.isReader(eq("n"), anySet())).thenReturn(true);
    Session session = mock(Session.class);
    RemoteEndpoint.Async remote = mock(RemoteEndpoint.Async.class);
    when(session.getAsyncRemote()).thenReturn(remote);
    NotebookSocket client = new NotebookSocket(session, Map.of());
    List<String> frames = new CopyOnWriteArrayList<>();
    doAnswer(call -> frames.add(call.getArgument(0))).when(remote)
        .sendText(any(String.class), any(SendHandler.class));

    NotebookServer reader = spy(server);
    Thread completion = new Thread(() -> {
      try {
        client.send("FINISHED");
      } catch (IOException e) {
        throw new AssertionError(e);
      }
    });
    doAnswer(call -> {
      // The snapshot has captured PENDING. Finish the job before the read can enqueue its reply.
      completion.start();
      Awaitility.await().until(() ->
          completion.getState() == Thread.State.BLOCKED || !completion.isAlive());
      return "PENDING";
    }).when(reader).serializeMessage(argThat(m -> m.op == OP.NOTE));

    reader.onMessage(client, new Message(op).put("id", "n").toJson());
    completion.join(5000);
    assertEquals(List.of("PENDING", "FINISHED"), frames);
  }

  @Test
  void copyWithoutNoteIdPopulatesTheInsertedParagraph() throws Exception {
    when(connections.getAssociatedNoteId(socket)).thenReturn("n");
    when(permissions.isWriter(eq("n"), anySet())).thenReturn(true);
    Paragraph original = new Paragraph("source", note, null);
    original.setText("%md original");
    note.getParagraphs().add(original);

    server.onMessage(socket, new Message(OP.COPY_PARAGRAPH).put("index", 1)
        .put("paragraph", "%md edited").put("title", "Copy")
        .put("config", Map.of()).put("params", Map.of()).toJson());

    assertEquals(2, note.getParagraphs().size());
    assertEquals("%md original", original.getText());
    assertEquals("%md edited", note.getParagraph(1).getText());
    assertEquals("Copy", note.getParagraph(1).getTitle());
    verify(socket, never()).send(any(String.class));
  }

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {"INSERT_PARAGRAPH", "COPY_PARAGRAPH"})
  void insertChecksTheRunningStateOfTheAssociatedNote(OP op) {
    when(connections.getAssociatedNoteId(socket)).thenReturn("n");
    when(permissions.isWriter(eq("n"), anySet())).thenReturn(true);
    doReturn(true).when(note).isRunning();

    server.onMessage(socket, new Message(op).put("index", 0).put("noteId", "other").toJson());

    verify(note).isRunning();
    verify(permissions, never()).isWriter(any(), anySet());
    assertEquals(0, note.getParagraphs().size());
  }

  @Test
  void deniedCopyStopsAfterTheInsertPermissionCheck() throws Exception {
    when(connections.getAssociatedNoteId(socket)).thenReturn("n");

    server.onMessage(socket, new Message(OP.COPY_PARAGRAPH).put("index", 0)
        .put("paragraph", "%md denied").toJson());

    assertEquals(0, note.getParagraphs().size());
    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket).send(sent.capture());
    assertEquals(OP.AUTH_INFO, server.deserializeMessage(sent.getValue()).op);
  }

  @Test
  void legacyDeleteUsesTheAssociatedNote() {
    when(connections.getAssociatedNoteId(socket)).thenReturn("n");
    when(permissions.isWriter(eq("n"), anySet())).thenReturn(true);
    note.getParagraphs().add(new Paragraph("p", note, null));

    server.onMessage(socket, new Message(OP.PARAGRAPH_REMOVE).put("id", "p").toJson());

    assertEquals(List.of(), note.getParagraphs());
  }

  @Test
  void missingTargetReportsAnErrorInsteadOfSilentlyDroppingTheRun() throws Exception {
    server.onMessage(socket, new Message(OP.RUN_PARAGRAPH).put("id", "p").toJson());

    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket, times(2)).send(sent.capture());
    Message status = server.deserializeMessage(sent.getAllValues().get(0));
    assertEquals(OP.PARAGRAPH_STATUS, status.op);
    assertEquals("ERROR", status.get("status"));
    assertEquals(OP.ERROR_INFO, server.deserializeMessage(sent.getValue()).op);
  }

  @Test
  void rejectedRunReportsFailureAndClearsPendingOnTheRequestingSocket() throws Exception {
    server.onMessage(socket, new Message(OP.RUN_PARAGRAPH).withMsgId("request")
        .put("noteId", "n").put("id", "p").toJson());

    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket, times(2)).send(sent.capture());
    assertEquals(OP.AUTH_INFO, server.deserializeMessage(sent.getAllValues().get(0)).op);
    Message status = server.deserializeMessage(sent.getValue());
    assertEquals(OP.PARAGRAPH_STATUS, status.op);
    assertEquals("request", status.msgId);
    assertEquals("n", status.get("noteId"));
    assertEquals("p", status.get("id"));
    assertEquals("ERROR", status.get("status"));
  }
}
