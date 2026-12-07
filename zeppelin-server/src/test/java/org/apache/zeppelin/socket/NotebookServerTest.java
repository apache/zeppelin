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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

import com.google.gson.JsonParser;

import org.apache.commons.io.IOUtils;
import org.apache.thrift.TException;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.display.AngularObject;
import org.apache.zeppelin.display.AngularObjectBuilder;
import org.apache.zeppelin.eventbus.EventBus;
import org.apache.zeppelin.eventbus.NoteRemovedEvent;
import org.apache.zeppelin.eventbus.ZeppelinEventBus;
import org.apache.zeppelin.interpreter.InterpreterGroup;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.remote.RemoteAngularObjectRegistry;
import org.apache.zeppelin.interpreter.thrift.ParagraphInfo;
import org.apache.zeppelin.interpreter.thrift.ServiceException;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteInfo;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.notebook.Notebook.NoteProcessor;
import org.apache.zeppelin.notebook.repo.NotebookRepoWithVersionControl;
import org.apache.zeppelin.MiniZeppelinServer;
import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.common.Message.OP;
import org.apache.zeppelin.rest.AbstractTestRestApi;
import org.apache.zeppelin.scheduler.Job;
import org.apache.zeppelin.scheduler.Job.Status;
import org.apache.zeppelin.service.JobManagerService;
import org.apache.zeppelin.service.NotebookService;
import org.apache.zeppelin.service.ServiceContext;
import org.apache.zeppelin.storage.ConfigStorage;
import org.apache.zeppelin.ticket.TicketContainer;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


/** Basic REST API tests for notebookServer. */
class NotebookServerTest extends AbstractTestRestApi {
  private static final Logger LOGGER = LoggerFactory.getLogger(NotebookServerTest.class);
  private static Notebook notebook;
  private static NotebookServer notebookServer;
  private static NotebookService notebookService;
  private static AuthorizationService authorizationService;
  private AuthenticationInfo anonymous;

  private static MiniZeppelinServer zepServer;
  private static MiniZeppelinServer authenticatedZepServer;
  private static Notebook authenticatedNotebook;
  private static NotebookServer authenticatedNotebookServer;
  private static AuthorizationService authenticatedAuthorizationService;

  @BeforeAll
  public static void init() throws Exception {
    zepServer = new MiniZeppelinServer(NotebookServerTest.class.getSimpleName());
    zepServer.addInterpreter("md");
    zepServer.addInterpreter("angular");
    zepServer.addInterpreter("spark");
    zepServer.copyBinDir();
    zepServer.start();
    notebook = zepServer.getService(Notebook.class);
    authorizationService = zepServer.getService(AuthorizationService.class);
    notebookServer = zepServer.getService(NotebookServer.class);
    notebookService = zepServer.getService(NotebookService.class);

    authenticatedZepServer =
        new MiniZeppelinServer("NotebookServerRunnerPermissionTest");
    authenticatedZepServer.addConfigFile("shiro.ini",
        "[users]\nowner = password, owner\nwriter = password, writer\n"
            + "runner = password, runner\n");
    authenticatedZepServer.addInterpreter("md");
    authenticatedZepServer.copyBinDir();
    authenticatedZepServer.start(false, "NotebookServerRunnerPermissionTestLocator");
    authenticatedNotebook = authenticatedZepServer.getService(Notebook.class);
    authenticatedNotebookServer = authenticatedZepServer.getService(NotebookServer.class);
    authenticatedAuthorizationService =
        authenticatedZepServer.getService(AuthorizationService.class);
  }

  @AfterAll
  public static void destroy() throws Exception {
    authenticatedZepServer.destroy();
    zepServer.destroy();
  }

  @BeforeEach
  void setUp() {
    zConf = zepServer.getZeppelinConfiguration();
    anonymous = AuthenticationInfo.ANONYMOUS;
  }

  @Test
  void checkOrigin() throws UnknownHostException {
    String origin = "http://" + InetAddress.getLocalHost().getHostName() + ":8080";
    assertTrue(notebookServer.checkOrigin(origin),
      "Origin " + origin + " is not allowed. Please check your hostname.");
  }

  @Test
  void checkInvalidOrigin() {
    assertFalse(notebookServer.checkOrigin("http://evillocalhost:8080"));
  }

  @Test
  void testUnicastNoteJobInfo_whenJobManagerDisabled() throws IOException {
    boolean originalFlag = disableJobManagerAndBackupFlag();
    NotebookSocket conn = createWebSocket();
    ServiceContext context = new ServiceContext(anonymous, new HashSet<>());
    Message fromMessage = new Message(OP.LIST_NOTE_JOBS);

    try {
      notebookServer.unicastNoteJobInfo(conn, context, fromMessage);
      String expectedErrorMessage = "Job Manager is disabled in the current configuration.";
      Message expectedMessage = new Message(OP.JOB_MANAGER_DISABLED).put("errorMessage", expectedErrorMessage);
      verify(conn, times(1)).send(eq(notebookServer.serializeMessage(expectedMessage)));
    } finally {
      restoreJobManagerFlag(originalFlag);
    }
  }

  @Test
  void testBroadcastUpdateNoteJobInfo_whenJobManagerDisabled() {
    boolean originalFlag = disableJobManagerAndBackupFlag();
    Note mockNote = mock(Note.class, RETURNS_DEEP_STUBS);
    when(mockNote.getId()).thenReturn("testNoteId");

    try {
      assertDoesNotThrow(() -> {
        notebookServer.broadcastUpdateNoteJobInfo(mockNote, System.currentTimeMillis());
      }, "broadcastUpdateNoteJobInfo should not throw exception when job manager is disabled");
    } finally {
      restoreJobManagerFlag(originalFlag);
    }
  }

  @Test
  void testOnParagraphRemove_whenJobManagerDisabled() {
    boolean originalFlag = disableJobManagerAndBackupFlag();
    Paragraph mockParagraph = mock(Paragraph.class, RETURNS_DEEP_STUBS);
    when(mockParagraph.getNote().getId()).thenReturn("testNoteId");

    try {
      assertDoesNotThrow(() -> {
        notebookServer.onParagraphRemove(mockParagraph);
      }, "onParagraphRemove should not throw exception when job manager is disabled");
    } finally {
      restoreJobManagerFlag(originalFlag);
    }
  }

  @Test
  void testOnNoteRemove_whenJobManagerDisabled() {
    boolean originalFlag = disableJobManagerAndBackupFlag();
    Note mockNote = mock(Note.class, RETURNS_DEEP_STUBS);
    when(mockNote.getId()).thenReturn("testNoteId");

    try {
      assertDoesNotThrow(() -> {
        notebookServer.onNoteRemove(mockNote, anonymous);
      }, "onNoteRemove should not throw exception when job manager is disabled");
    } finally {
      restoreJobManagerFlag(originalFlag);
    }
  }

  @Test
  void testEventBusHandlesNoteRemovedEvent() throws IOException {
    ZeppelinConfiguration conf = ZeppelinConfiguration.load();
    conf.setProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_EVENTBUS_ENABLED.getVarName(), "true");

    EventBus eventBus = new ZeppelinEventBus();
    NotebookServer server = new NotebookServer();
    AuthorizationService mockAuthorizationService = mock(AuthorizationService.class);
    JobManagerService mockJobManagerService = mock(JobManagerService.class);
    Note note = new Note();

    when(mockAuthorizationService.getOwners(note.getId())).thenReturn(new HashSet<>());

    server.setZeppelinConfiguration(conf);
    server.setAuthorizationService(mockAuthorizationService);
    server.setJobManagerService(() -> mockJobManagerService);
    server.registerEventBus(eventBus, conf);

    eventBus.post(new NoteRemovedEvent(note, AuthenticationInfo.ANONYMOUS));

    verify(mockJobManagerService).getNoteJobInfoByUnixTime(Mockito.anyLong(), Mockito.any(), Mockito.any());
    verify(mockJobManagerService).removeNoteJobInfo(eq(note.getId()), Mockito.isNull(), Mockito.any());

    server.close();
  }

  @Test
  void testOnParagraphCreate_whenJobManagerDisabled() {
    boolean originalFlag = disableJobManagerAndBackupFlag();
    Paragraph mockParagraph = mock(Paragraph.class, RETURNS_DEEP_STUBS);
    when(mockParagraph.getNote().getId()).thenReturn("testNoteId");

    try {
      assertDoesNotThrow(() -> {
        notebookServer.onParagraphCreate(mockParagraph);
      }, "onParagraphCreate should not throw exception when job manager is disabled");
    } finally {
      restoreJobManagerFlag(originalFlag);
    }
  }

  @Test
  void testOnNoteCreate_whenJobManagerDisabled() {
    boolean originalFlag = disableJobManagerAndBackupFlag();
    Note mockNote = mock(Note.class, RETURNS_DEEP_STUBS);
    when(mockNote.getId()).thenReturn("testNoteId");

    try {
      assertDoesNotThrow(() -> {
        notebookServer.onNoteCreate(mockNote, anonymous);
      }, "onNoteCreate should not throw exception when job manager is disabled");
    } finally {
      restoreJobManagerFlag(originalFlag);
    }
  }

  @Test
  void testOnParagraphStatusChange_whenJobManagerDisabled() {
    boolean originalFlag = disableJobManagerAndBackupFlag();
    Paragraph mockParagraph = mock(Paragraph.class, RETURNS_DEEP_STUBS);
    when(mockParagraph.getNote().getId()).thenReturn("testNoteId");

    try {
      assertDoesNotThrow(() -> {
        notebookServer.onParagraphStatusChange(mockParagraph, Status.RUNNING);
      }, "onParagraphStatusChange should not throw exception when job manager is disabled");
    } finally {
      restoreJobManagerFlag(originalFlag);
    }
  }

  @Test
  void testCancelAllParagraphsNotDisabledForRunningNotes() {
    assertFalse(Message.isDisabledForRunningNotes(OP.CANCEL_ALL_PARAGRAPHS));
  }

  @Test
  void testCancelAllParagraphsWebSocket() throws IOException {
    NotebookSocket sock1 = createWebSocket();

    String noteName = "Note with millis " + System.currentTimeMillis();
    notebookServer.onMessage(sock1, new Message(OP.NEW_NOTE).put("name", noteName).toJson());
    NoteInfo createdNoteInfo = null;
    for (NoteInfo noteInfo : notebook.getNotesInfo()) {
      if (notebook.processNote(noteInfo.getId(), Note::getName).equals(noteName)) {
        createdNoteInfo = noteInfo;
        break;
      }
    }
    String noteId = createdNoteInfo.getId();

    notebookServer.onMessage(sock1, new Message(OP.GET_NOTE).put("id", noteId).toJson());

    Paragraph paragraph = notebook.processNote(noteId,
      note -> {
        Paragraph p = note.getParagraphs().get(0);
        p.setStatus(Status.RUNNING);
        // simulate a sequential run in progress
        note.setRunning(true);
        return p;
      });

    try {
      notebookServer.onMessage(sock1,
          new Message(OP.CANCEL_ALL_PARAGRAPHS).put("noteId", noteId).toJson());

      assertTrue(paragraph.isAborted());
    } finally {
      notebook.processNote(noteId,
        note -> {
          note.setRunning(false);
          return null;
        });
      notebook.removeNote(noteId, anonymous);
    }
  }

  @Test
  void testCollaborativeEditing() throws IOException {
    if (!zepServer.getZeppelinConfiguration().isZeppelinNotebookCollaborativeModeEnable()) {
      return;
    }
    NotebookSocket sock1 = createWebSocket();
    NotebookSocket sock2 = createWebSocket();

    String noteName = "Note with millis " + System.currentTimeMillis();
    notebookServer.onMessage(sock1, new Message(OP.NEW_NOTE).put("name", noteName).toJson());
    NoteInfo createdNoteInfo = null;
    for (NoteInfo noteInfo : notebook.getNotesInfo()) {
      if (notebook.processNote(noteInfo.getId(), Note::getName).equals(noteName)) {
        createdNoteInfo = noteInfo;
        break;
      }
    }

    Message message = new Message(OP.GET_NOTE).put("id", createdNoteInfo.getId());
    notebookServer.onMessage(sock1, message.toJson());
    notebookServer.onMessage(sock2, message.toJson());

    Paragraph paragraph = notebook.processNote(createdNoteInfo.getId(),
      createdNote -> {
        return createdNote.getParagraphs().get(0);
      });
    String paragraphId = paragraph.getId();

    String[] patches = new String[]{
        "@@ -0,0 +1,3 @@\n+ABC\n",            // ABC
        "@@ -1,3 +1,4 @@\n ABC\n+%0A\n",      // press Enter
        "@@ -1,4 +1,7 @@\n ABC%0A\n+abc\n",   // abc
        "@@ -1,7 +1,45 @@\n ABC\n-%0Aabc\n+ ssss%0Aabc ssss\n" // add text in two string
    };

    int sock1SendCount = 0;
    int sock2SendCount = 0;
    reset(sock1);
    reset(sock2);
    patchParagraph(sock1, paragraphId, patches[0]);
    assertEquals("ABC", paragraph.getText());
    verify(sock1, times(sock1SendCount)).send(anyString());
    verify(sock2, times(++sock2SendCount)).send(anyString());

    patchParagraph(sock2, paragraphId, patches[1]);
    assertEquals("ABC\n", paragraph.getText());
    verify(sock1, times(++sock1SendCount)).send(anyString());
    verify(sock2, times(sock2SendCount)).send(anyString());

    patchParagraph(sock1, paragraphId, patches[2]);
    assertEquals("ABC\nabc", paragraph.getText());
    verify(sock1, times(sock1SendCount)).send(anyString());
    verify(sock2, times(++sock2SendCount)).send(anyString());

    patchParagraph(sock2, paragraphId, patches[3]);
    assertEquals("ABC ssss\nabc ssss", paragraph.getText());
    verify(sock1, times(++sock1SendCount)).send(anyString());
    verify(sock2, times(sock2SendCount)).send(anyString());

    notebook.removeNote(createdNoteInfo.getId(), anonymous);
  }

  private void patchParagraph(NotebookSocket noteSocket, String paragraphId, String patch) {
    Message message = new Message(OP.PATCH_PARAGRAPH);
    message.put("patch", patch);
    message.put("id", paragraphId);
    notebookServer.onMessage(noteSocket, message.toJson());
  }

  @Test
  void testMakeSureNoAngularObjectBroadcastToWebsocketWhoFireTheEvent()
          throws IOException, InterruptedException {
    String note1Id = null;
    try {
      // create a notebook
      note1Id = notebook.createNote("note1", anonymous);

      // get reference to interpreterGroup
      InterpreterGroup interpreterGroup = null;
      List<InterpreterSetting> settings = notebook.getInterpreterSettingManager().get();
      for (InterpreterSetting setting : settings) {
        if (setting.getName().equals("md")) {
          interpreterGroup = setting.getOrCreateInterpreterGroup("anonymous", note1Id);
          break;
        }
      }

      notebook.processNote(note1Id,
        note1 -> {
          // start interpreter process
          Paragraph p1 = note1.addNewParagraph(AuthenticationInfo.ANONYMOUS);
          p1.setText("%md start remote interpreter process");
          p1.setAuthenticationInfo(anonymous);
          note1.run(p1.getId());
          return null;
        });

      Status status = notebook.processNote(note1Id, note1-> note1.getParagraph(0).getStatus());
      // wait for paragraph finished
      while (true) {
        if (status == Job.Status.FINISHED) {
          break;
        }
        Thread.sleep(100);
        status = notebook.processNote(note1Id, note1-> note1.getParagraph(0).getStatus());
      }
      // sleep for 1 second to make sure job running thread finish to fire event. See ZEPPELIN-3277
      Thread.sleep(1000);

      // add angularObject
      interpreterGroup.getAngularObjectRegistry().add("object1", "value1", note1Id, null);

      // create two sockets and open it
      NotebookSocket sock1 = createWebSocket();
      NotebookSocket sock2 = createWebSocket();

      assertEquals(sock1, sock1);
      assertNotEquals(sock1, sock2);

      notebookServer.onOpen(sock1);
      notebookServer.onOpen(sock2);
      verify(sock1, times(0)).send(anyString()); // getNote, getAngularObject
      // open the same notebook from sockets
      notebookServer.onMessage(sock1, new Message(OP.GET_NOTE).put("id", note1Id).toJson());
      notebookServer.onMessage(sock2, new Message(OP.GET_NOTE).put("id", note1Id).toJson());

      reset(sock1);
      reset(sock2);

      // update object from sock1
      notebookServer.onMessage(sock1,
              new Message(OP.ANGULAR_OBJECT_UPDATED)
                      .put("noteId", note1Id)
                      .put("name", "object1")
                      .put("value", "value1")
                      .put("interpreterGroupId", interpreterGroup.getId()).toJson());


      // expect object is broadcasted except for where the update is created
      verify(sock1, times(0)).send(anyString());
      verify(sock2, times(1)).send(anyString());
    } finally {
      if (note1Id != null) {
        notebook.removeNote(note1Id, anonymous);
      }
    }
  }

  @Test
  void testAngularObjectSaveToNote()
      throws IOException, InterruptedException {
    // create a notebook
    String note1Id = null;
    try {
      note1Id = notebook.createNote("note1", "angular", anonymous);

      // get reference to interpreterGroup
      InterpreterGroup interpreterGroup = null;
      List<InterpreterSetting> settings = notebook.processNote(note1Id, note1-> note1.getBindedInterpreterSettings(new ArrayList<>()));
      for (InterpreterSetting setting : settings) {
        if (setting.getName().equals("angular")) {
          interpreterGroup = setting.getOrCreateInterpreterGroup("anonymous", note1Id);
          break;
        }
      }

      String p1Id = notebook.processNote(note1Id,
        note1 -> {
          // start interpreter process
          Paragraph p1 = note1.addNewParagraph(AuthenticationInfo.ANONYMOUS);
          p1.setText("%angular <h2>Bind here : {{COMMAND_TYPE}}</h2>");
          p1.setAuthenticationInfo(anonymous);
          note1.run(p1.getId());
          return p1.getId();
        });

      // wait for paragraph finished
      Status status = notebook.processNote(note1Id, note1-> note1.getParagraph(p1Id).getStatus());
      while (true) {
        if (status == Job.Status.FINISHED) {
          break;
        }
        Thread.sleep(100);
        status = notebook.processNote(note1Id, note1-> note1.getParagraph(p1Id).getStatus());
      }
      // sleep for 1 second to make sure job running thread finish to fire event. See ZEPPELIN-3277
      Thread.sleep(1000);

      // create two sockets and open it
      NotebookSocket sock1 = createWebSocket();

      notebookServer.onOpen(sock1);
      verify(sock1, times(0)).send(anyString()); // getNote, getAngularObject
      // open the same notebook from sockets
      notebookServer.onMessage(sock1, new Message(OP.GET_NOTE).put("id", note1Id).toJson());

      reset(sock1);

      // bind object from sock1
      notebookServer.onMessage(sock1,
              new Message(OP.ANGULAR_OBJECT_CLIENT_BIND)
                      .put("noteId", note1Id)
                      .put("paragraphId", p1Id)
                      .put("name", "COMMAND_TYPE")
                      .put("value", "COMMAND_TYPE_VALUE")
                      .put("interpreterGroupId", interpreterGroup.getId()).toJson());
      List<AngularObject> list = notebook.processNote(note1Id, note1-> note1.getAngularObjects("angular-shared_process"));
      assertEquals(1, list.size());
      assertEquals(note1Id, list.get(0).getNoteId());
      assertEquals(p1Id, list.get(0).getParagraphId());
      assertEquals("COMMAND_TYPE", list.get(0).getName());
      assertEquals("COMMAND_TYPE_VALUE", list.get(0).get());
      // Check if the interpreterGroup AngularObjectRegistry is updated
      Map<String, Map<String, AngularObject>> mapRegistry = interpreterGroup.getAngularObjectRegistry().getRegistry();
      AngularObject ao = mapRegistry.get(note1Id + "_" + p1Id).get("COMMAND_TYPE");
      assertEquals("COMMAND_TYPE", ao.getName());
      assertEquals("COMMAND_TYPE_VALUE", ao.get());

      // update bind object from sock1
      notebookServer.onMessage(sock1,
              new Message(OP.ANGULAR_OBJECT_UPDATED)
                      .put("noteId", note1Id)
                      .put("paragraphId", p1Id)
                      .put("name", "COMMAND_TYPE")
                      .put("value", "COMMAND_TYPE_VALUE_UPDATE")
                      .put("interpreterGroupId", interpreterGroup.getId()).toJson());
      list = notebook.processNote(note1Id, note1-> note1.getAngularObjects("angular-shared_process"));
      assertEquals(1, list.size());
      assertEquals(note1Id, list.get(0).getNoteId());
      assertEquals(p1Id, list.get(0).getParagraphId());
      assertEquals("COMMAND_TYPE", list.get(0).getName());
      assertEquals("COMMAND_TYPE_VALUE_UPDATE", list.get(0).get());
      // Check if the interpreterGroup AngularObjectRegistry is updated
      mapRegistry = interpreterGroup.getAngularObjectRegistry().getRegistry();
      AngularObject ao1 = mapRegistry.get(note1Id + "_" + p1Id).get("COMMAND_TYPE");
      assertEquals("COMMAND_TYPE", ao1.getName());
      assertEquals("COMMAND_TYPE_VALUE_UPDATE", ao1.get());

      // unbind object from sock1
      notebookServer.onMessage(sock1,
              new Message(OP.ANGULAR_OBJECT_CLIENT_UNBIND)
                      .put("noteId", note1Id)
                      .put("paragraphId", p1Id)
                      .put("name", "COMMAND_TYPE")
                      .put("value", "COMMAND_TYPE_VALUE")
                      .put("interpreterGroupId", interpreterGroup.getId()).toJson());
      list = notebook.processNote(note1Id, note1-> note1.getAngularObjects("angular-shared_process"));
      assertEquals(0, list.size());
      // Check if the interpreterGroup AngularObjectRegistry is delete
      mapRegistry = interpreterGroup.getAngularObjectRegistry().getRegistry();
      AngularObject ao2 = mapRegistry.get(note1Id + "_" + p1Id).get("COMMAND_TYPE");
      assertNull(ao2);
    } finally {
      if (note1Id != null) {
        notebook.removeNote(note1Id, anonymous);
      }
    }
  }

  @Test
  void testLoadAngularObjectFromNote() throws IOException, InterruptedException {
    // create a notebook
    String note1Id = null;
    try {
      note1Id = notebook.createNote("note1", anonymous);

      // get reference to interpreterGroup
      InterpreterGroup interpreterGroup = null;
      List<InterpreterSetting> settings = notebook.getInterpreterSettingManager().get();
      for (InterpreterSetting setting : settings) {
        if (setting.getName().equals("angular")) {
          interpreterGroup = setting.getOrCreateInterpreterGroup("anonymous", note1Id);
          break;
        }
      }
      String p1Id = notebook.processNote(note1Id,
        note1 -> {
          // start interpreter process
          Paragraph p1 = note1.addNewParagraph(AuthenticationInfo.ANONYMOUS);
          p1.setText("%angular <h2>Bind here : {{COMMAND_TYPE}}</h2>");
          p1.setAuthenticationInfo(anonymous);
          note1.run(p1.getId());
          return p1.getId();
        });


      // wait for paragraph finished
      await().atMost(Duration.ofMinutes(5)).pollInterval(Duration.ofMillis(100))
          .until(checkParagraphStatus(note1Id, p1Id, Status.FINISHED));
      // sleep for 1 second to make sure job running thread finish to fire event. See ZEPPELIN-3277
      Thread.sleep(1000);

      // set note AngularObject
      AngularObject ao = new AngularObject("COMMAND_TYPE", "COMMAND_TYPE_VALUE", note1Id, p1Id, null);
      notebook.processNote(note1Id,
        note1 -> {
          note1.addOrUpdateAngularObject("angular-shared_process", ao);
          return null;
        });


      // create sockets and open it
      NotebookSocket sock1 = createWebSocket();
      notebookServer.onOpen(sock1);

      // Check the AngularObjectRegistry of the interpreterGroup before executing GET_NOTE
      Map<String, Map<String, AngularObject>> mapRegistry1 = interpreterGroup.getAngularObjectRegistry().getRegistry();
      assertEquals(0, mapRegistry1.size());

      // open the notebook from sockets, AngularObjectRegistry that triggers the update of the interpreterGroup
      notebookServer.onMessage(sock1, new Message(OP.GET_NOTE).put("id", note1Id).toJson());
      Thread.sleep(1000);

      // After executing GET_NOTE, check the AngularObjectRegistry of the interpreterGroup
      Map<String, Map<String, AngularObject>> mapRegistry2 = interpreterGroup.getAngularObjectRegistry().getRegistry();
      assertEquals(2, mapRegistry1.size());
      AngularObject ao1 = mapRegistry2.get(note1Id + "_" + p1Id).get("COMMAND_TYPE");
      assertEquals("COMMAND_TYPE", ao1.getName());
      assertEquals("COMMAND_TYPE_VALUE", ao1.get());
    } finally {
      if (note1Id != null) {
        notebook.removeNote(note1Id, anonymous);
      }
    }
  }

  private Callable<Boolean> checkParagraphStatus(String noteId, String paragraphId, Status status) {
    return () -> {
      return status
          .equals(notebook.processNote(noteId, note -> note.getParagraph(paragraphId).getStatus()));
    };

  }

  @Test
  void testImportNotebook() throws IOException {
    String msg = "{\"op\":\"IMPORT_NOTE\",\"data\":" +
        "{\"note\":{\"paragraphs\": [{\"text\": \"Test " +
        "paragraphs import\"," + "\"progressUpdateIntervalMs\":500," +
        "\"config\":{},\"settings\":{}}]," +
        "\"name\": \"Test Zeppelin notebook import\",\"config\": " +
        "{}}}}";
    Message messageReceived = notebookServer.deserializeMessage(msg);
    String noteId = null;
    ServiceContext context = new ServiceContext(AuthenticationInfo.ANONYMOUS, new HashSet<>());
    try {
      try {
        noteId = notebookServer.importNote(null, context, messageReceived);
      } catch (NullPointerException e) {
        //broadcastNoteList(); failed nothing to worry.
        LOGGER.error("Exception in NotebookServerTest while testImportNotebook, failed nothing to " +
                "worry ", e);
      }

      notebook.processNote(noteId,
        note -> {
          assertNotNull(note);
          assertEquals("Test Zeppelin notebook import", note.getName());
          assertEquals("Test paragraphs import", note.getParagraphs().get(0)
            .getText());
          return null;
        });

    } finally {
      if (noteId != null) {
        notebook.removeNote(noteId, anonymous);
      }
    }
  }

  @Test
  void testImportJupyterNote() throws IOException {
    String jupyterNoteJson = IOUtils.toString(getClass().getResourceAsStream("/Lecture-4.ipynb"), StandardCharsets.UTF_8);
    String msg = "{\"op\":\"IMPORT_NOTE\",\"data\":" +
            "{\"note\": " + jupyterNoteJson + "}}";
    Message messageReceived = notebookServer.deserializeMessage(msg);
    String noteId = null;
    ServiceContext context = new ServiceContext(AuthenticationInfo.ANONYMOUS, new HashSet<>());
    try {
      try {
        noteId = notebookServer.importNote(null, context, messageReceived);
      } catch (NullPointerException e) {
        //broadcastNoteList(); failed nothing to worry.
        LOGGER.error("Exception in NotebookServerTest while testImportJupyterNote, failed nothing to " +
                "worry ", e);
      }

      notebook.processNote(noteId,
        note -> {
          assertNotNull(note);
          assertTrue(note.getName().startsWith("Note converted from Jupyter_"), note.getName());
          assertEquals("md", note.getParagraphs().get(0).getIntpText());
          assertEquals("\n# matplotlib - 2D and 3D plotting in Python",
            note.getParagraphs().get(0).getScriptText());
          return null;
        });



    } finally {
      if (noteId != null) {
        notebook.removeNote(noteId, anonymous);
      }
    }
  }

  @Test
  void bindAngularObjectToRemoteForParagraphs() throws Exception {
    //Given
    final String varName = "name";
    final String value = "DuyHai DOAN";
    final Message messageReceived = new Message(OP.ANGULAR_OBJECT_CLIENT_BIND)
            .put("noteId", "noteId")
            .put("name", varName)
            .put("value", value)
            .put("paragraphId", "paragraphId");

    try {
      final Notebook notebook = mock(Notebook.class);
      notebookServer.setNotebook(() -> notebook);
      notebookServer.setNotebookService(() -> notebookService);
      final Note note = mock(Note.class, RETURNS_DEEP_STUBS);

      when(notebook.processNote(eq("noteId"), Mockito.any())).then(e -> e.getArgument(1, NoteProcessor.class).process(note));
      final Paragraph paragraph = mock(Paragraph.class, RETURNS_DEEP_STUBS);
      when(note.getParagraph("paragraphId")).thenReturn(paragraph);

      final RemoteAngularObjectRegistry mdRegistry = mock(RemoteAngularObjectRegistry.class);
      final InterpreterGroup mdGroup = new InterpreterGroup("mdGroup");
      mdGroup.setAngularObjectRegistry(mdRegistry);

      when(paragraph.getBindedInterpreter().getInterpreterGroup()).thenReturn(mdGroup);

      final AngularObject<String> ao1 = AngularObjectBuilder.build(varName, value, "noteId",
              "paragraphId");

      when(mdRegistry.addAndNotifyRemoteProcess(varName, value, "noteId", "paragraphId"))
              .thenReturn(ao1);

      NotebookSocket conn = mock(NotebookSocket.class);
      NotebookSocket otherConn = mock(NotebookSocket.class);

      final String mdMsg1 = notebookServer.serializeMessage(new Message(OP.ANGULAR_OBJECT_UPDATE)
              .put("angularObject", ao1)
              .put("interpreterGroupId", "mdGroup")
              .put("noteId", "noteId")
              .put("paragraphId", "paragraphId"));

      Set<NotebookSocket> sockets = new HashSet<>();
      sockets.add(otherConn);
      sockets.add(conn);
      notebookServer.getConnectionManager().noteSocketMap.put("noteId", sockets);

      // When
      notebookServer.angularObjectClientBind(conn, messageReceived);

      // Then
      verify(mdRegistry, never()).addAndNotifyRemoteProcess(varName, value, "noteId", null);

      verify(otherConn).send(mdMsg1);
    } finally {
      // reset these so that it won't affect other tests
      notebookServer.setNotebook(() -> NotebookServerTest.notebook);
      notebookServer.setNotebookService(() -> NotebookServerTest.notebookService);
    }
  }

  @Test
  void unbindAngularObjectFromRemoteForParagraphs() throws Exception {
    //Given
    final String varName = "name";
    final String value = "val";
    final Message messageReceived = new Message(OP.ANGULAR_OBJECT_CLIENT_UNBIND)
            .put("noteId", "noteId")
            .put("name", varName)
            .put("paragraphId", "paragraphId");

    try {
      final Notebook notebook = mock(Notebook.class);
      notebookServer.setNotebook(() -> notebook);
      notebookServer.setNotebookService(() -> notebookService);
      final Note note = mock(Note.class, RETURNS_DEEP_STUBS);
      when(notebook.processNote(eq("noteId"), Mockito.any())).then(e -> e.getArgument(1, NoteProcessor.class).process(note));
      final Paragraph paragraph = mock(Paragraph.class, RETURNS_DEEP_STUBS);
      when(note.getParagraph("paragraphId")).thenReturn(paragraph);

      final RemoteAngularObjectRegistry mdRegistry = mock(RemoteAngularObjectRegistry.class);
      final InterpreterGroup mdGroup = new InterpreterGroup("mdGroup");
      mdGroup.setAngularObjectRegistry(mdRegistry);

      when(paragraph.getBindedInterpreter().getInterpreterGroup()).thenReturn(mdGroup);

      final AngularObject<String> ao1 = AngularObjectBuilder.build(varName, value, "noteId",
              "paragraphId");
      when(mdRegistry.removeAndNotifyRemoteProcess(varName, "noteId", "paragraphId")).thenReturn(ao1);
      NotebookSocket conn = mock(NotebookSocket.class);
      NotebookSocket otherConn = mock(NotebookSocket.class);

      final String mdMsg1 = notebookServer.serializeMessage(new Message(OP.ANGULAR_OBJECT_REMOVE)
              .put("angularObject", ao1)
              .put("interpreterGroupId", "mdGroup")
              .put("noteId", "noteId")
              .put("paragraphId", "paragraphId"));

      Set<NotebookSocket> sockets = new HashSet<>();
      sockets.add(otherConn);
      sockets.add(conn);
      notebookServer.getConnectionManager().noteSocketMap.put("noteId", sockets);

      // When
      notebookServer.angularObjectClientUnbind(conn, messageReceived);

      // Then
      verify(mdRegistry, never()).removeAndNotifyRemoteProcess(varName, "noteId", null);

      verify(otherConn).send(mdMsg1);
    } finally {
      // reset these so that it won't affect other tests
      notebookServer.setNotebook(() -> NotebookServerTest.notebook);
      notebookServer.setNotebookService(() -> NotebookServerTest.notebookService);
    }
  }

  @Test
  void interpreterRemovalPreservesGroupAndRoutesAllScopes() throws Exception {
    final String noteId = "angular-removal-note";
    final String otherNoteId = "angular-removal-other-note";
    final String groupId = "angular-setting:session";
    final Notebook mockedNotebook = mock(Notebook.class, RETURNS_DEEP_STUBS);
    when(mockedNotebook.getInterpreterSettingManager().getSettingIds())
        .thenReturn(Collections.singletonList("angular-setting"));
    final NoteInfo noteInfo = mock(NoteInfo.class);
    final NoteInfo otherNoteInfo = mock(NoteInfo.class);
    when(noteInfo.getId()).thenReturn(noteId);
    when(otherNoteInfo.getId()).thenReturn(otherNoteId);
    when(mockedNotebook.getNotesInfo()).thenReturn(Arrays.asList(noteInfo, otherNoteInfo));
    final NotebookSocket conn = mock(NotebookSocket.class);
    final NotebookSocket otherConn = mock(NotebookSocket.class);
    notebookServer.getConnectionManager().noteSocketMap.put(noteId, Collections.singleton(conn));
    notebookServer.getConnectionManager().noteSocketMap.put(otherNoteId, Collections.singleton(otherConn));

    try {
      notebookServer.setNotebook(() -> mockedNotebook);
      for (String paragraphId : Arrays.asList("paragraph", null)) {
        AngularObject<String> object = AngularObjectBuilder.build("value", "old", noteId, paragraphId);

        notebookServer.onRemoveAngularObject(groupId, object);

        Message expected = new Message(OP.ANGULAR_OBJECT_REMOVE)
            .put("name", "value")
            .put("interpreterGroupId", groupId)
            .put("noteId", noteId)
            .put("paragraphId", paragraphId);
        verify(conn).send(notebookServer.serializeMessage(expected));
      }
      verify(otherConn, never()).send(anyString());
      reset(conn);

      AngularObject<String> globalObject = AngularObjectBuilder.build("value", "old", null, null);
      notebookServer.onRemoveAngularObject(groupId, globalObject);

      Message expectedGlobal = new Message(OP.ANGULAR_OBJECT_REMOVE)
          .put("name", "value")
          .put("interpreterGroupId", groupId)
          .put("noteId", null)
          .put("paragraphId", null);
      verify(conn).send(notebookServer.serializeMessage(expectedGlobal));
      verify(otherConn).send(notebookServer.serializeMessage(expectedGlobal));
    } finally {
      notebookServer.setNotebook(() -> NotebookServerTest.notebook);
      notebookServer.getConnectionManager().noteSocketMap.remove(noteId);
      notebookServer.getConnectionManager().noteSocketMap.remove(otherNoteId);
    }
  }

  @Test
  void testCreateNoteWithDefaultInterpreterId() throws IOException {
    // create two sockets and open it
    NotebookSocket sock1 = createWebSocket();
    NotebookSocket sock2 = createWebSocket();

    assertEquals(sock1, sock1);
    assertNotEquals(sock1, sock2);

    notebookServer.onOpen(sock1);
    notebookServer.onOpen(sock2);

    String noteName = "Note with millis " + System.currentTimeMillis();
    String defaultInterpreterId = "";
    List<InterpreterSetting> settings = notebook.getInterpreterSettingManager().get();
    if (settings.size() > 1) {
      defaultInterpreterId = settings.get(0).getId();
    }
    // create note from sock1
    notebookServer.onMessage(sock1,
        new Message(OP.NEW_NOTE)
        .put("name", noteName)
        .put("defaultInterpreterId", defaultInterpreterId).toJson());

    int sendCount = 2;
    if (zepServer.getZeppelinConfiguration().isZeppelinNotebookCollaborativeModeEnable()) {
      sendCount++;
    }
    // expect the events are broadcasted properly
    verify(sock1, times(sendCount)).send(anyString());

    String createdNoteId = null;
    for (NoteInfo noteInfo : notebook.getNotesInfo()) {
      ;
      if (notebook.processNote(noteInfo.getId(), Note::getName).equals(noteName)) {
        createdNoteId = noteInfo.getId();
        break;
      }
    }

    if (settings.size() > 1) {
      assertEquals(notebook.getInterpreterSettingManager().getDefaultInterpreterSetting(
        createdNoteId).getId(), defaultInterpreterId);
    }
    notebook.removeNote(createdNoteId, anonymous);
  }

  @Test
  void testConvertNoteRequiresReaderPermission() throws IOException {
    String owner = "convert-note-owner";
    String reader = "convert-note-reader";
    String requester = "convert-note-requester";
    String sentinel = "private-convert-note-content";
    AuthenticationInfo ownerAuth = new AuthenticationInfo(owner);
    String noteId = null;

    TicketContainer.instance.removeTicket(owner);
    TicketContainer.instance.removeTicket(reader);
    TicketContainer.instance.removeTicket(requester);
    try {
      noteId = notebook.createNote(
          "/private-convert-note-" + System.currentTimeMillis(), ownerAuth);
      notebook.processNote(noteId,
          note -> {
            Paragraph paragraph = note.addNewParagraph(ownerAuth);
            paragraph.setText("%md " + sentinel);
            notebook.saveNote(note, ownerAuth);
            return null;
          });

      ZeppelinConfiguration authenticatedConfiguration = mock(ZeppelinConfiguration.class);
      when(authenticatedConfiguration.isAnonymousAllowed()).thenReturn(false);
      when(authenticatedConfiguration.isUsernameForceLowerCase()).thenReturn(false);
      AuthorizationService authenticatedAuthorizationService = new AuthorizationService(
          notebook.getNoteManager(), authenticatedConfiguration, mock(ConfigStorage.class));
      Set<String> ownerOnly = new HashSet<>(Arrays.asList(owner));
      authenticatedAuthorizationService.setOwners(noteId, ownerOnly);
      authenticatedAuthorizationService.setReaders(
          noteId, new HashSet<>(Arrays.asList(reader)));
      authenticatedAuthorizationService.setWriters(noteId, ownerOnly);
      authenticatedAuthorizationService.setRunners(noteId, ownerOnly);
      notebookServer.setAuthorizationService(authenticatedAuthorizationService);

      NotebookSocket requesterSocket = createWebSocket();
      when(requesterSocket.getUser()).thenReturn(requester);
      TicketContainer.Entry requesterTicket =
          TicketContainer.instance.getTicketEntry(requester, new HashSet<>());
      Message requesterMessage = new Message(OP.CONVERT_NOTE_NBFORMAT)
          .put("noteId", noteId)
          .put("noteName", "private-note");
      requesterMessage.principal = requester;
      requesterMessage.ticket = requesterTicket.getTicket();

      notebookServer.onMessage(requesterSocket, requesterMessage.toJson());

      ArgumentCaptor<String> deniedResponse = ArgumentCaptor.forClass(String.class);
      verify(requesterSocket, times(1)).send(deniedResponse.capture());
      Message deniedMessage = notebookServer.deserializeMessage(deniedResponse.getValue());
      assertEquals(OP.AUTH_INFO, deniedMessage.op);
      assertTrue(deniedMessage.get("info").toString()
          .contains("Insufficient privileges to convert note"));
      assertNull(deniedMessage.get("nbformat"));

      NotebookSocket readerSocket = createWebSocket();
      when(readerSocket.getUser()).thenReturn(reader);
      TicketContainer.Entry readerTicket =
          TicketContainer.instance.getTicketEntry(reader, new HashSet<>());
      Message readerMessage = new Message(OP.CONVERT_NOTE_NBFORMAT)
          .put("noteId", noteId)
          .put("noteName", "private-note");
      readerMessage.principal = reader;
      readerMessage.ticket = readerTicket.getTicket();

      notebookServer.onMessage(readerSocket, readerMessage.toJson());

      ArgumentCaptor<String> convertedResponse = ArgumentCaptor.forClass(String.class);
      verify(readerSocket, times(1)).send(convertedResponse.capture());
      Message convertedMessage = notebookServer.deserializeMessage(convertedResponse.getValue());
      assertEquals(OP.CONVERTED_NOTE_NBFORMAT, convertedMessage.op);
      assertEquals("private-note", convertedMessage.get("noteName"));
      assertTrue(convertedMessage.get("nbformat").toString().contains(sentinel));
    } finally {
      notebookServer.setAuthorizationService(authorizationService);
      if (noteId != null) {
        notebook.removeNote(noteId, ownerAuth);
      }
      TicketContainer.instance.removeTicket(owner);
      TicketContainer.instance.removeTicket(reader);
      TicketContainer.instance.removeTicket(requester);
    }
  }

  @Test
  void testRuntimeInfos() throws IOException {
    // mock note
    String msg = "{\"op\":\"IMPORT_NOTE\",\"data\":" +
        "{\"note\":{\"paragraphs\": [{\"text\": \"Test " +
        "paragraphs import\"," + "\"progressUpdateIntervalMs\":500," +
        "\"config\":{},\"settings\":{}}]," +
        "\"name\": \"Test RuntimeInfos\",\"config\": " +
        "{}}}}";
    Message messageReceived = notebookServer.deserializeMessage(msg);
    String noteId = null;
    ServiceContext context = new ServiceContext(AuthenticationInfo.ANONYMOUS, new HashSet<>());
    try {
      noteId = notebookServer.importNote(null, context, messageReceived);
    } catch (NullPointerException e) {
      //broadcastNoteList(); failed nothing to worry.
      LOGGER.error("Exception in NotebookServerTest while testImportNotebook, failed nothing to " +
          "worry ", e);
    } catch (IOException e) {
      e.printStackTrace();
    }
    // update RuntimeInfos
    Map<String, String> infos = new java.util.HashMap<>();
    String paragraphId = notebook.processNote(noteId,
      note -> {
        assertNotNull(note);
        assertNotNull(note.getParagraph(0));
        infos.put("jobUrl", "jobUrl_value");
        infos.put("jobLabel", "jobLabel_value");
        infos.put("label", "SPARK JOB");
        infos.put("tooltip", "View in Spark web UI");
        infos.put("noteId", note.getId());
        infos.put("paraId", note.getParagraph(0).getId());
        return note.getParagraph(0).getId();
      });

    notebookServer.onParaInfosReceived(noteId, paragraphId, "spark", infos);
    notebook.processNote(noteId,
      note -> {
        Paragraph paragraph = note.getParagraph(paragraphId);
        // check RuntimeInfos
        assertTrue(paragraph.getRuntimeInfos().containsKey("jobUrl"));
        List<Object> list = paragraph.getRuntimeInfos().get("jobUrl").getValue();
        assertEquals(1, list.size());
        Map<String, String> map = (Map<String, String>) list.get(0);
        assertEquals(2, map.size());
        assertEquals(map.get("jobUrl"), "jobUrl_value");
        assertEquals(map.get("jobLabel"), "jobLabel_value");
        return null;
      });
  }

  @Test
  void testCloneNoteClonesTheRequestedSourceNote() throws IOException {
    String sourceNoteId = null;
    String associatedNoteId = null;
    String clonedNoteId = null;

    try {
      sourceNoteId = notebook.createNote("/clone_source", anonymous);
      notebook.processNote(sourceNoteId,
        note -> {
          Paragraph paragraph = note.addNewParagraph(anonymous);
          paragraph.setText("%md source note");
          paragraph.setAuthenticationInfo(anonymous);
          notebook.saveNote(note, anonymous);
          return null;
        });
      associatedNoteId = notebook.createNote("/clone_associated", anonymous);

      NotebookSocket sock = createWebSocket();
      // the socket is looking at another note, which used to decide what CLONE_NOTE copied
      notebookServer.onMessage(sock, new Message(OP.GET_NOTE).put("id", associatedNoteId).toJson());

      String clonedNotePath = "/clone_target_" + System.currentTimeMillis();
      notebookServer.onMessage(sock, new Message(OP.CLONE_NOTE)
          .put("id", sourceNoteId)
          .put("name", clonedNotePath)
          .toJson());

      clonedNoteId = notebook.getNoteIdByPath(clonedNotePath);
      assertNotNull(clonedNoteId, "the requested source note should have been cloned");
      List<String> clonedTexts = notebook.processNote(clonedNoteId,
        note -> note.getParagraphs().stream().map(Paragraph::getText).collect(Collectors.toList()));
      assertEquals(Collections.singletonList("%md source note"), clonedTexts,
          "CLONE_NOTE should copy the note in the request, not the one the socket is looking at");
    } finally {
      for (String noteId : new String[] {clonedNoteId, associatedNoteId, sourceNoteId}) {
        if (noteId != null) {
          notebook.removeNote(noteId, anonymous);
        }
      }
    }
  }

  @Test
  void testCloneNoteAppliesTheWriteRuleOfTheRestEndpoint() throws IOException {
    String sourceNoteId = null;
    String associatedNoteId = null;
    String clonedNoteId = null;

    try {
      sourceNoteId = notebook.createNote("/clone_protected_source", anonymous);
      authorizationService.setOwners(sourceNoteId, new HashSet<>(Arrays.asList("someone_else")));
      authorizationService.setWriters(sourceNoteId, new HashSet<>(Arrays.asList("someone_else")));
      associatedNoteId = notebook.createNote("/clone_protected_associated", anonymous);

      NotebookSocket sock = createWebSocket();
      notebookServer.onMessage(sock, new Message(OP.GET_NOTE).put("id", associatedNoteId).toJson());

      String clonedNotePath = "/clone_protected_target_" + System.currentTimeMillis();
      notebookServer.onMessage(sock, new Message(OP.CLONE_NOTE)
          .put("id", sourceNoteId)
          .put("name", clonedNotePath)
          .toJson());

      // this server has no conf/shiro.ini, so hasWritePermission grants write access to everybody
      // and the REST clone endpoint accepts this note. The WebSocket path has to accept it too
      clonedNoteId = notebook.getNoteIdByPath(clonedNotePath);
      assertNotNull(clonedNoteId,
          "an explicit ACL must not block the clone while Zeppelin runs in anonymous mode");
    } finally {
      if (sourceNoteId != null) {
        authorizationService.setOwners(sourceNoteId, new HashSet<>());
        authorizationService.setWriters(sourceNoteId, new HashSet<>());
      }
      for (String noteId : new String[] {clonedNoteId, associatedNoteId, sourceNoteId}) {
        if (noteId != null) {
          notebook.removeNote(noteId, anonymous);
        }
      }
    }
  }

  @Test
  void runnerDoesNotCreateParagraphWhenRunningLastParagraph() throws Exception {
    TicketContainer.Entry runnerTicket =
        TicketContainer.instance.getTicketEntry("runner", Collections.singleton("runner"));
    AuthenticationInfo owner = new AuthenticationInfo("owner");
    String noteId = authenticatedNotebook.createNote("/runner-no-create", owner);
    try {
      authenticatedAuthorizationService.setOwners(noteId, Collections.singleton("owner"));
      authenticatedAuthorizationService.setWriters(noteId, Collections.singleton("writer"));
      authenticatedAuthorizationService.setRunners(noteId, Collections.singleton("runner"));
      String paragraphId = authenticatedNotebook.processNote(noteId,
        note -> {
          Paragraph paragraph = note.addNewParagraph(owner);
          paragraph.setText("%md stored");
          paragraph.setConfig(Collections.singletonMap("colWidth", 6));
          paragraph.setAuthenticationInfo(owner);
          authenticatedNotebook.saveNote(note, owner);
          return paragraph.getId();
        });
      NotebookSocket socket = createWebSocket();
      authenticatedNotebookServer.onMessage(socket,
          authenticatedMessage(OP.GET_NOTE, runnerTicket).put("id", noteId).toJson());

      authenticatedNotebookServer.onMessage(socket,
          authenticatedMessage(OP.RUN_PARAGRAPH, runnerTicket)
              .put("id", paragraphId)
              .put("paragraph", "%md injected")
              .put("title", "Injected title")
              .put("params", Collections.emptyMap())
              .put("config", Collections.singletonMap("colWidth", 12))
              .toJson());

      await().atMost(Duration.ofMinutes(1)).pollInterval(Duration.ofMillis(100))
          .until(() -> Status.FINISHED.equals(authenticatedNotebook.processNote(noteId,
              note -> note.getParagraph(paragraphId).getStatus())));
      authenticatedNotebook.processNote(noteId,
        note -> {
          assertEquals(1, note.getParagraphCount());
          assertEquals("%md stored", note.getParagraph(paragraphId).getText());
          assertNull(note.getParagraph(paragraphId).getTitle());
          assertEquals(6, note.getParagraph(paragraphId).getConfig().get("colWidth"));
          return null;
        });
    } finally {
      authenticatedNotebook.removeNote(noteId, owner);
      TicketContainer.instance.removeTicket("runner");
    }
  }

  @Test
  void personalizedRunnerUsesCurrentStoredContentAndRuntimeParams() throws Exception {
    TicketContainer.Entry runnerTicket =
        TicketContainer.instance.getTicketEntry("runner", Collections.singleton("runner"));
    AuthenticationInfo owner = new AuthenticationInfo("owner");
    String noteId = authenticatedNotebook.createNote("/personalized-runner-content", owner);
    try {
      authenticatedAuthorizationService.setOwners(noteId, Collections.singleton("owner"));
      authenticatedAuthorizationService.setWriters(noteId, Collections.singleton("writer"));
      authenticatedAuthorizationService.setRunners(noteId, Collections.singleton("runner"));
      String paragraphId = authenticatedNotebook.processNote(noteId,
        note -> {
          note.setPersonalizedMode(true);
          Paragraph master = note.addNewParagraph(owner);
          master.setText("%md stored");
          master.setTitle("Stored title");
          master.setConfig(Collections.singletonMap("colWidth", 6));
          master.setAuthenticationInfo(owner);
          Paragraph stalePersonal = master.getUserParagraph("runner");
          stalePersonal.setText("%md stale");
          stalePersonal.setTitle("Stale title");
          stalePersonal.setConfig(Collections.singletonMap("colWidth", 3));
          authenticatedNotebook.saveNote(note, owner);
          return master.getId();
        });
      NotebookSocket socket = createWebSocket();
      authenticatedNotebookServer.onMessage(socket,
          authenticatedMessage(OP.GET_NOTE, runnerTicket).put("id", noteId).toJson());

      Map<String, Object> runtimeParams = Collections.singletonMap("name", "runner value");
      authenticatedNotebookServer.onMessage(socket,
          authenticatedMessage(OP.RUN_PARAGRAPH, runnerTicket)
              .put("id", paragraphId)
              .put("paragraph", "%md injected")
              .put("title", "Injected title")
              .put("params", runtimeParams)
              .put("config", Collections.singletonMap("colWidth", 12))
              .toJson());

      await().atMost(Duration.ofMinutes(1)).pollInterval(Duration.ofMillis(100))
          .until(() -> Status.FINISHED.equals(authenticatedNotebook.processNote(noteId,
              note -> note.getParagraph(paragraphId).getUserParagraphMap()
                  .get("runner").getStatus())));
      authenticatedNotebook.processNote(noteId,
        note -> {
          assertEquals(1, note.getParagraphCount());
          Paragraph master = note.getParagraph(paragraphId);
          assertEquals("%md stored", master.getText());
          assertEquals("Stored title", master.getTitle());
          assertEquals(6, master.getConfig().get("colWidth"));
          Paragraph personal = master.getUserParagraphMap().get("runner");
          assertNotNull(personal);
          assertEquals("%md stored", personal.getText());
          assertEquals("Stored title", personal.getTitle());
          assertEquals(6, personal.getConfig().get("colWidth"));
          assertEquals(runtimeParams, personal.settings.getParams());
          return null;
        });
    } finally {
      authenticatedNotebook.removeNote(noteId, owner);
      TicketContainer.instance.removeTicket("runner");
    }
  }

  @Test
  void testGetParagraphList() throws IOException {
    String noteId = null;

    try {
      noteId = notebook.createNote("note1", anonymous);
      notebook.processNote(noteId,
        note -> {
          Paragraph p1 = note.addNewParagraph(anonymous);
          p1.setText("%md start remote interpreter process");
          p1.setAuthenticationInfo(anonymous);
          notebook.saveNote(note, anonymous);
          return null;
        });

      String user1Id = "user1", user2Id = "user2";

      // test user1 can get anonymous's note
      List<ParagraphInfo> paragraphList0 = null;
      try {
        paragraphList0 = notebookServer.getParagraphList(user1Id, noteId);
      } catch (ServiceException e) {
        e.printStackTrace();
      } catch (TException e) {
        e.printStackTrace();
      }
      assertNotNull(paragraphList0, user1Id + " can get anonymous's note");

      // test user1 cannot get user2's note
      authorizationService.setOwners(noteId, new HashSet<>(Arrays.asList(user2Id)));
      authorizationService.setReaders(noteId, new HashSet<>(Arrays.asList(user2Id)));
      authorizationService.setRunners(noteId, new HashSet<>(Arrays.asList(user2Id)));
      authorizationService.setWriters(noteId, new HashSet<>(Arrays.asList(user2Id)));
      List<ParagraphInfo> paragraphList1 = null;
      try {
        paragraphList1 = notebookServer.getParagraphList(user1Id, noteId);
      } catch (ServiceException e) {
        e.printStackTrace();
      } catch (TException e) {
        e.printStackTrace();
      }
      assertNull(paragraphList1, user1Id + " cannot get " + user2Id + "'s note");

      // test user1 can get user2's shared note
      authorizationService.setOwners(noteId, new HashSet<>(Arrays.asList(user2Id)));
      authorizationService.setReaders(noteId, new HashSet<>(Arrays.asList(user1Id, user2Id)));
      authorizationService.setRunners(noteId, new HashSet<>(Arrays.asList(user2Id)));
      authorizationService.setWriters(noteId, new HashSet<>(Arrays.asList(user2Id)));
      List<ParagraphInfo> paragraphList2 = null;
      try {
        paragraphList2 = notebookServer.getParagraphList(user1Id, noteId);
      } catch (ServiceException e) {
        e.printStackTrace();
      } catch (TException e) {
        e.printStackTrace();
      }
      assertNotNull(paragraphList2, user1Id + " can get " + user2Id + "'s shared note");
    } finally {
      if (null != noteId) {
        notebook.removeNote(noteId, anonymous);
      }
    }
  }

  @Test
  void getInterpreterBindingsRequiresReaderPermission() throws IOException {
    AuthenticationInfo owner = new AuthenticationInfo("binding-owner");
    String noteId = notebook.createNote("private-binding-read", owner);
    try {
      setNotePermissions(noteId, "binding-owner", "binding-owner");
      NotebookSocket socket = createWebSocket();
      Message message = new Message(OP.GET_INTERPRETER_BINDINGS).put("noteId", noteId);

      notebookServer.getInterpreterBindings(socket, serviceContext("binding-attacker"), message);

      ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
      verify(socket).send(response.capture());
      Message responseMessage = notebookServer.deserializeMessage(response.getValue());
      assertEquals(OP.AUTH_INFO, responseMessage.op);

      reset(socket);
      setNotePermissions(noteId, "binding-owner", "binding-reader");
      notebookServer.getInterpreterBindings(socket, serviceContext("binding-reader"), message);

      verify(socket).send(response.capture());
      responseMessage = notebookServer.deserializeMessage(response.getValue());
      assertEquals(OP.INTERPRETER_BINDINGS, responseMessage.op);
      assertEquals(noteId, responseMessage.data.get("noteId"));
    } finally {
      notebook.removeNote(noteId, owner);
    }
  }

  @Test
  void saveInterpreterBindingsRequiresWriterPermission() throws IOException {
    AuthenticationInfo owner = new AuthenticationInfo("binding-owner");
    String noteId = notebook.createNote("private-binding-write", owner);
    try {
      setNotePermissions(noteId, "binding-owner", "binding-reader");
      String initialGroup = notebook.processNote(noteId, Note::getDefaultInterpreterGroup);
      String replacementGroup = initialGroup.equals("md") ? "spark" : "md";
      Message message = new Message(OP.SAVE_INTERPRETER_BINDINGS)
          .put("noteId", noteId)
          .put("selectedSettingIds", Arrays.asList(replacementGroup));
      NotebookSocket socket = createWebSocket();

      notebookServer.saveInterpreterBindings(socket, serviceContext("binding-reader"), message);

      assertEquals(initialGroup,
          notebook.processNote(noteId, Note::getDefaultInterpreterGroup));
      ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
      verify(socket).send(response.capture());
      Message responseMessage = notebookServer.deserializeMessage(response.getValue());
      assertEquals(OP.AUTH_INFO, responseMessage.op);

      reset(socket);
      authorizationService.setWriters(noteId,
          new HashSet<>(Arrays.asList("binding-owner", "binding-writer")));
      notebookServer.saveInterpreterBindings(socket, serviceContext("binding-writer"), message);

      assertEquals(replacementGroup,
          notebook.processNote(noteId, Note::getDefaultInterpreterGroup));
      verify(socket).send(response.capture());
      responseMessage = notebookServer.deserializeMessage(response.getValue());
      assertEquals(OP.INTERPRETER_BINDINGS, responseMessage.op);
      assertEquals(noteId, responseMessage.data.get("noteId"));
    } finally {
      notebook.removeNote(noteId, owner);
    }
  }

  private void setNotePermissions(String noteId, String owner, String reader) throws IOException {
    authorizationService.setOwners(noteId, new HashSet<>(Arrays.asList(owner)));
    authorizationService.setReaders(noteId, new HashSet<>(Arrays.asList(owner, reader)));
    authorizationService.setRunners(noteId, new HashSet<>(Arrays.asList(owner)));
    authorizationService.setWriters(noteId, new HashSet<>(Arrays.asList(owner)));
  }

  private ServiceContext serviceContext(String user) {
    return new ServiceContext(new AuthenticationInfo(user),
        new HashSet<>(Arrays.asList(user)));
  }

  @Test
  void testNoteRevision() throws IOException {
    String noteId = null;

    try {
      noteId = notebook.createNote("note1", anonymous);
      notebook.processNote(noteId,
        note -> {
          assertEquals(0, note.getParagraphCount());
          NotebookRepoWithVersionControl.Revision firstRevision = notebook.checkpointNote(note.getId(), note.getPath(), "first commit", AuthenticationInfo.ANONYMOUS);
          List<NotebookRepoWithVersionControl.Revision> revisionList = notebook.listRevisionHistory(note.getId(), note.getPath(), AuthenticationInfo.ANONYMOUS);
          assertEquals(1, revisionList.size());
          assertEquals(firstRevision.id, revisionList.get(0).id);
          assertEquals("first commit", revisionList.get(0).message);

          // add one new paragraph and commit it
          note.addNewParagraph(AuthenticationInfo.ANONYMOUS);
          notebook.saveNote(note, AuthenticationInfo.ANONYMOUS);
          assertEquals(1, note.getParagraphCount());
          NotebookRepoWithVersionControl.Revision secondRevision = notebook.checkpointNote(note.getId(), note.getPath(), "second commit", AuthenticationInfo.ANONYMOUS);

          revisionList = notebook.listRevisionHistory(note.getId(), note.getPath(), AuthenticationInfo.ANONYMOUS);
          assertEquals(2, revisionList.size());
          assertEquals(secondRevision.id, revisionList.get(0).id);
          assertEquals("second commit", revisionList.get(0).message);
          assertEquals(firstRevision.id, revisionList.get(1).id);
          assertEquals("first commit", revisionList.get(1).message);

          // checkout the first commit
          note = notebook.getNoteByRevision(note.getId(), note.getPath(), firstRevision.id, AuthenticationInfo.ANONYMOUS);
          assertEquals(0, note.getParagraphCount());
          return null;
        });

    } finally {
      if (null != noteId) {
        notebook.removeNote(noteId, anonymous);
      }
    }
  }

  @Test
  void listRevisionHistoryIncludesNoteId() throws IOException {
    String noteId = notebook.createNote("revision-list-note-id", anonymous);

    try {
      NotebookSocket socket = createWebSocket();
      Message request = new Message(OP.LIST_REVISION_HISTORY)
          .put("noteId", noteId);

      notebookServer.onMessage(socket, request.toJson());

      ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
      verify(socket).send(response.capture());

      Message responseMessage = notebookServer.deserializeMessage(response.getValue());
      assertEquals(OP.LIST_REVISION_HISTORY, responseMessage.op);
      assertEquals(noteId, responseMessage.data.get("noteId"));
    } finally {
      notebook.removeNote(noteId, anonymous);
    }
  }

  @Test
  void checkpointNoteIncludesNoteId() throws IOException {
    String noteId = notebook.createNote("checkpoint-note-id", anonymous);

    try {
      NotebookSocket socket = createWebSocket();
      Message request = new Message(OP.CHECKPOINT_NOTE)
          .put("noteId", noteId)
          .put("commitMessage", "checkpoint");

      notebookServer.onMessage(socket, request.toJson());

      ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
      verify(socket).send(response.capture());

      Message responseMessage = notebookServer.deserializeMessage(response.getValue());
      assertEquals(OP.LIST_REVISION_HISTORY, responseMessage.op);
      assertEquals(noteId, responseMessage.data.get("noteId"));
    } finally {
      notebook.removeNote(noteId, anonymous);
    }
  }

  @Test
  void setNoteRevisionIncludesNoteId() throws IOException {
    String noteId = notebook.createNote("set-revision-note-id", anonymous);

    try {
      NotebookRepoWithVersionControl.Revision revision =
          notebook.processNote(noteId,
              note -> notebook.checkpointNote(
                  note.getId(),
                  note.getPath(),
                  "revision",
                  anonymous));

      NotebookSocket socket = createWebSocket();
      Message request = new Message(OP.SET_NOTE_REVISION)
          .put("noteId", noteId)
          .put("revisionId", revision.id);

      notebookServer.onMessage(socket, request.toJson());

      ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
      verify(socket).send(response.capture());

      Message responseMessage = notebookServer.deserializeMessage(response.getValue());
      assertEquals(OP.SET_NOTE_REVISION, responseMessage.op);
      assertEquals(noteId, responseMessage.data.get("noteId"));
    } finally {
      notebook.removeNote(noteId, anonymous);
    }
  }

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {"GET_NOTE", "RELOAD_NOTE"})
  void noteReadReplyCarriesTheRequestMsgId(OP op) throws IOException {
    String noteId = notebook.createNote("read-reply-msg-id", anonymous);
    try {
      NotebookSocket socket = createWebSocket();

      notebookServer.onMessage(socket,
          new Message(op).withMsgId("read-1").put("id", noteId).toJson());

      Message reply = onlySent(socket, OP.NOTE);
      assertEquals("read-1", reply.msgId);
    } finally {
      notebook.removeNote(noteId, anonymous);
    }
  }

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {"GET_NOTE", "RELOAD_NOTE"})
  void noteReadWithoutMsgIdKeepsTheReplyUncorrelated(OP op) throws IOException {
    String noteId = notebook.createNote("read-reply-without-msg-id", anonymous);
    try {
      NotebookSocket socket = createWebSocket();

      notebookServer.onMessage(socket, new Message(op).put("id", noteId).toJson());

      String reply = onlySentPayload(socket, OP.NOTE);
      assertNull(notebookServer.deserializeMessage(reply).msgId);
      assertFalse(JsonParser.parseString(reply).getAsJsonObject().has("msgId"));
    } finally {
      notebook.removeNote(noteId, anonymous);
    }
  }

  @ParameterizedTest
  @EnumSource(value = OP.class, names = {"GET_NOTE", "RELOAD_NOTE"})
  void noteReadFailuresCarryTheRequestMsgId(OP op) throws IOException {
    NotebookSocket socket = createWebSocket();

    notebookServer.onMessage(socket,
        new Message(op).withMsgId("read-missing").put("id", "missing-note").toJson());

    assertEquals("read-missing", onlySent(socket, OP.ERROR_INFO).msgId);

    String noteId = notebook.createNote("read-forbidden-msg-id", anonymous);
    try {
      setNotePermissions(noteId, "read-owner", "read-owner");
      reset(socket);

      notebookServer.onMessage(socket,
          new Message(op).withMsgId("read-forbidden").put("id", noteId).toJson());

      assertEquals("read-forbidden", onlySent(socket, OP.AUTH_INFO).msgId);
      assertTrue(sentOps(socket).stream().noneMatch(sentOp -> sentOp == OP.NOTE));
    } finally {
      notebook.removeNote(noteId, anonymous);
    }
  }

  @Test
  void noteRevisionReplyAndFailuresCarryTheRequestMsgId() throws IOException {
    String noteId = notebook.createNote("revision-reply-msg-id", anonymous);
    try {
      NotebookRepoWithVersionControl.Revision revision =
          notebook.processNote(noteId,
              note -> notebook.checkpointNote(note.getId(), note.getPath(), "revision", anonymous));
      NotebookSocket socket = createWebSocket();

      notebookServer.onMessage(socket, new Message(OP.NOTE_REVISION).withMsgId("revision-1")
          .put("noteId", noteId).put("revisionId", revision.id).toJson());

      Message reply = onlySent(socket, OP.NOTE_REVISION);
      assertEquals("revision-1", reply.msgId);
      assertEquals(revision.id, reply.data.get("revisionId"));

      reset(socket);
      notebookServer.onMessage(socket, new Message(OP.NOTE_REVISION).withMsgId("revision-missing")
          .put("noteId", "missing-note").put("revisionId", revision.id).toJson());

      assertEquals("revision-missing", onlySent(socket, OP.ERROR_INFO).msgId);

      setNotePermissions(noteId, "revision-owner", "revision-owner");
      reset(socket);
      notebookServer.onMessage(socket, new Message(OP.NOTE_REVISION).withMsgId("revision-forbidden")
          .put("noteId", noteId).put("revisionId", revision.id).toJson());

      assertEquals("revision-forbidden", onlySent(socket, OP.AUTH_INFO).msgId);
    } finally {
      notebook.removeNote(noteId, anonymous);
    }
  }

  @Test
  void readRequestExceptionsReachTheSenderWithTheRequestMsgId() throws IOException {
    NotebookSocket socket = createWebSocket();
    // A non-string id fails the cast in the handler before any service callback exists, so the
    // error comes from the top-level exception handler of onMessage.
    notebookServer.onMessage(socket,
        new Message(OP.GET_NOTE).withMsgId("read-throws").put("id", 42).toJson());

    assertEquals("read-throws", onlySent(socket, OP.ERROR_INFO).msgId);

    reset(socket);
    notebookServer.onMessage(socket,
        new Message(OP.RELOAD_NOTE).withMsgId("reload-throws").put("id", 42).toJson());

    assertEquals("reload-throws", onlySent(socket, OP.ERROR_INFO).msgId);

    reset(socket);
    notebookServer.onMessage(socket, new Message(OP.NOTE_REVISION).withMsgId("revision-throws")
        .put("noteId", 42).put("revisionId", "some-revision").toJson());

    assertEquals("revision-throws", onlySent(socket, OP.ERROR_INFO).msgId);
  }

  @Test
  void unrelatedFailuresAndNoteBroadcastsStayUncorrelated() throws IOException {
    NotebookSocket socket = createWebSocket();
    notebookServer.onMessage(socket,
        new Message(OP.PARAGRAPH_CLEAR_ALL_OUTPUT)
            .withMsgId("clear-missing").put("id", "missing-note").toJson());

    assertNull(onlySent(socket, OP.ERROR_INFO).msgId);

    reset(socket);
    notebookServer.onMessage(socket,
        new Message(OP.PARAGRAPH_CLEAR_ALL_OUTPUT)
            .withMsgId("clear-throws").put("id", 42).toJson());

    assertNull(onlySent(socket, OP.ERROR_INFO).msgId);

    String noteId = notebook.createNote("read-broadcast-msg-id", anonymous);
    try {
      NotebookSocket reader = createWebSocket();
      NotebookSocket writer = createWebSocket();
      notebookServer.onMessage(reader,
          new Message(OP.GET_NOTE).withMsgId("reader-read").put("id", noteId).toJson());
      notebookServer.onMessage(writer,
          new Message(OP.GET_NOTE).withMsgId("writer-read").put("id", noteId).toJson());
      reset(reader, writer);

      notebookServer.onMessage(writer, new Message(OP.PARAGRAPH_CLEAR_ALL_OUTPUT)
          .withMsgId("writer-clear").put("id", noteId).toJson());

      assertNull(onlySent(reader, OP.NOTE).msgId);
      assertNull(onlySent(writer, OP.NOTE).msgId);
    } finally {
      notebook.removeNote(noteId, anonymous);
    }
  }

  private List<String> sentPayloads(NotebookSocket socket) throws IOException {
    ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    verify(socket, Mockito.atLeast(0)).send(sent.capture());
    return sent.getAllValues();
  }

  private List<OP> sentOps(NotebookSocket socket) throws IOException {
    return sentPayloads(socket).stream()
        .map(payload -> notebookServer.deserializeMessage(payload).op)
        .collect(Collectors.toList());
  }

  private String onlySentPayload(NotebookSocket socket, OP op) throws IOException {
    List<String> matches = sentPayloads(socket).stream()
        .filter(payload -> notebookServer.deserializeMessage(payload).op == op)
        .collect(Collectors.toList());
    assertEquals(1, matches.size(), "expected exactly one " + op + " but sent " + sentOps(socket));
    return matches.get(0);
  }

  private Message onlySent(NotebookSocket socket, OP op) throws IOException {
    return notebookServer.deserializeMessage(onlySentPayload(socket, op));
  }

  private NotebookSocket createWebSocket() {
    NotebookSocket sock = mock(NotebookSocket.class);
    return sock;
  }

  private Message authenticatedMessage(OP op, TicketContainer.Entry ticketEntry) {
    Message message = new Message(op);
    message.principal = ticketEntry.getPrincipal();
    message.ticket = ticketEntry.getTicket();
    message.roles = String.join(",", ticketEntry.getRoles());
    return message;
  }

  private boolean disableJobManagerAndBackupFlag() {
    ZeppelinConfiguration zConf = zepServer.getZeppelinConfiguration();
    boolean originalFlag = zConf.isJobManagerEnabled();
    zConf.setProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_JOBMANAGER_ENABLE.getVarName(), "false");
    return originalFlag;
  }

  private void restoreJobManagerFlag(boolean originalFlag) {
    ZeppelinConfiguration zConf = zepServer.getZeppelinConfiguration();
    zConf.setProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_JOBMANAGER_ENABLE.getVarName(),
        String.valueOf(originalFlag));
  }
}
