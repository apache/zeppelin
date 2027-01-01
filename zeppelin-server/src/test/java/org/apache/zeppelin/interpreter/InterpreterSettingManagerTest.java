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


package org.apache.zeppelin.interpreter;

import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.dep.Dependency;
import org.apache.zeppelin.display.AngularObjectRegistryListener;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcessListener;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.eclipse.aether.RepositoryException;
import org.eclipse.aether.repository.RemoteRepository;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;


class InterpreterSettingManagerTest extends AbstractInterpreterTest {

  private String note1Id;
  private String note2Id;
  private String note3Id;
  @Override
  @BeforeEach
  public void setUp() throws Exception {
    super.setUp();

    note1Id = notebook.createNote("/note_1", AuthenticationInfo.ANONYMOUS);
    note2Id = notebook.createNote("/note_2", AuthenticationInfo.ANONYMOUS);
    note3Id = notebook.createNote("/note_3", AuthenticationInfo.ANONYMOUS);
  }

  @Test
  void removingNoteDoesNotCloseReplacementForAnOldParagraph() throws IOException {
    InterpreterSetting setting = interpreterSettingManager.getByName("test");
    Interpreter original = setting.getDefaultInterpreter("anonymous", note1Id);
    notebook.processNote(note1Id, note -> {
      note.addNewParagraph(AuthenticationInfo.ANONYMOUS).setInterpreter(original);
      note.addNewParagraph(AuthenticationInfo.ANONYMOUS).setInterpreter(original);
      return null;
    });

    // A restart detached the group while the deleted note still refers to it.
    setting.closeInterpreters("anonymous", note1Id);
    Interpreter replacement = setting.getDefaultInterpreter("anonymous", note2Id);
    assertNotSame(original.getInterpreterGroup(), replacement.getInterpreterGroup());
    assertEquals(original.getInterpreterGroup().getId(), replacement.getInterpreterGroup().getId());

    notebook.removeNote(note1Id, AuthenticationInfo.ANONYMOUS);

    assertSame(replacement.getInterpreterGroup(), setting.getInterpreterGroup("anonymous", note2Id));
    assertSame(replacement, setting.getDefaultInterpreter("anonymous", note2Id));
  }

  private Paragraph runTestParagraph(String noteId) throws IOException {
    AuthenticationInfo user = AuthenticationInfo.ANONYMOUS;
    return notebook.processNote(noteId, note -> {
      Paragraph p = note.addNewParagraph(user);
      p.setText("%test hello");
      p.setAuthenticationInfo(user);
      assertTrue(note.run(p.getId(), true));
      return p;
    });
  }

  private ManagedInterpreterGroup restartAndComplete(InterpreterSetting setting)
      throws IOException, InterpreterException {
    Paragraph paragraph = runTestParagraph(note1Id);
    InterpreterGroup original = paragraph.getInterpreter().getInterpreterGroup();
    String user = AuthenticationInfo.ANONYMOUS.getUser();
    interpreterSettingManager.restart(setting.getId(), user, note1Id);

    String buffer = "%test he";
    paragraph.completion(buffer, buffer.length());
    ManagedInterpreterGroup current = setting.getInterpreterGroup(user, note1Id);
    assertNotNull(current);
    assertNotSame(original, current);
    assertSame(original, paragraph.getInterpreter().getInterpreterGroup());
    assertNotNull(current.getInterpreterProcess());
    assertTrue(current.getInterpreterProcess().isRunning());
    return current;
  }

  @ParameterizedTest
  @ValueSource(strings = {InterpreterOption.ISOLATED, InterpreterOption.SCOPED})
  void removingLastNoteStopsProcessStartedByCompletionAfterRestart(String perNote)
      throws IOException, InterpreterException {
    InterpreterSetting setting = interpreterSettingManager.getByName("test");
    setting.getOption().setPerNote(perNote);
    ManagedInterpreterGroup current = restartAndComplete(setting);
    RemoteInterpreterProcess process = current.getInterpreterProcess();

    notebook.removeNote(note1Id, AuthenticationInfo.ANONYMOUS);

    assertNull(setting.getInterpreterGroup(current.getId()));
    assertFalse(process.isRunning());
  }

  @Test
  void removingScopedNoteAfterRestartKeepsOtherSessionAndProcess()
      throws IOException, InterpreterException {
    InterpreterSetting setting = interpreterSettingManager.getByName("test");
    setting.getOption().setPerNote(InterpreterOption.SCOPED);
    ManagedInterpreterGroup current = restartAndComplete(setting);
    RemoteInterpreterProcess process = current.getInterpreterProcess();
    Interpreter second = runTestParagraph(note2Id).getInterpreter();
    assertSame(current, second.getInterpreterGroup());
    assertNotNull(current.get(note1Id));
    assertEquals(2, current.getSessionNum());

    notebook.removeNote(note1Id, AuthenticationInfo.ANONYMOUS);

    assertEquals(1, current.getSessionNum());
    assertNull(current.get(note1Id));
    assertSame(current, setting.getInterpreterGroup(current.getId()));
    assertSame(second, runTestParagraph(note2Id).getInterpreter());
    assertSame(process, current.getInterpreterProcess());
    assertTrue(process.isRunning());
  }

  @Test
  void removingIsolatedNoteClosesItsUserSessionsButKeepsOtherNotes() throws IOException {
    InterpreterSetting setting = interpreterSettingManager.getByName("test");
    setting.getOption().setPerNote(InterpreterOption.ISOLATED);
    setting.getOption().setPerUser(InterpreterOption.SCOPED);
    Interpreter first = setting.getDefaultInterpreter("anonymous", note1Id);
    setting.getDefaultInterpreter("another-user", note1Id);
    Interpreter second = setting.getDefaultInterpreter("anonymous", note2Id);
    notebook.processNote(note1Id, note -> {
      note.addNewParagraph(AuthenticationInfo.ANONYMOUS).setInterpreter(first);
      return null;
    });
    assertEquals(2, first.getInterpreterGroup().getSessionNum());

    notebook.removeNote(note1Id, AuthenticationInfo.ANONYMOUS);

    assertNull(setting.getInterpreterGroup(first.getInterpreterGroup().getId()));
    assertSame(second, setting.getDefaultInterpreter("anonymous", note2Id));
  }

  @Test
  void removingNoteClosesOnlyItsScopedSession() throws IOException {
    InterpreterSetting setting = interpreterSettingManager.getByName("test");
    setting.getOption().setPerNote("scoped");
    Interpreter first = setting.getDefaultInterpreter("anonymous", note1Id);
    Interpreter second = setting.getDefaultInterpreter("anonymous", note2Id);
    notebook.processNote(note1Id, note -> {
      note.addNewParagraph(AuthenticationInfo.ANONYMOUS).setInterpreter(first);
      note.addNewParagraph(AuthenticationInfo.ANONYMOUS).setInterpreter(first);
      return null;
    });

    notebook.removeNote(note1Id, AuthenticationInfo.ANONYMOUS);

    assertEquals(1, second.getInterpreterGroup().getSessionNum());
    assertSame(second, setting.getDefaultInterpreter("anonymous", note2Id));
  }

  @Test
  void testInitInterpreterSettingManager() throws IOException, RepositoryException {
    assertEquals(6, interpreterSettingManager.get().size());
    InterpreterSetting interpreterSetting = interpreterSettingManager.getByName("test");
    assertEquals("test", interpreterSetting.getName());
    assertEquals("test", interpreterSetting.getGroup());
    assertEquals(8, interpreterSetting.getInterpreterInfos().size());
    // 3 other builtin properties:
    //   * zeppelin.interpreter.output.limit
    //   * zeppelin.interpreter.localRepo
    //   * zeppelin.interpreter.max.poolsize
    assertEquals(6, interpreterSetting.getJavaProperties().size());
    assertEquals("value_1", interpreterSetting.getJavaProperties().getProperty("property_1"));
    assertEquals("new_value_2", interpreterSetting.getJavaProperties().getProperty("property_2"));
    assertEquals("value_3", interpreterSetting.getJavaProperties().getProperty("property_3"));
    assertEquals("shared", interpreterSetting.getOption().perNote);
    assertEquals("shared", interpreterSetting.getOption().perUser);
    assertEquals(0, interpreterSetting.getDependencies().size());
    assertNotNull(interpreterSetting.getAngularObjectRegistryListener());
    assertNotNull(interpreterSetting.getRemoteInterpreterProcessListener());
    assertNotNull(interpreterSetting.getDependencyResolver());
    assertNotNull(interpreterSetting.getInterpreterSettingManager());

    List<RemoteRepository> repositories = interpreterSettingManager.getRepositories();
    assertEquals(2, repositories.size());
    // After loading from file, central repository is replaced and moved to the end
    assertEquals("local", repositories.get(0).getId());
    assertEquals("central", repositories.get(1).getId());

    // Load it again
    InterpreterSettingManager interpreterSettingManager2 = new InterpreterSettingManager(zConf,
        mock(AngularObjectRegistryListener.class), mock(RemoteInterpreterProcessListener.class),
        storage, pluginManager);
    assertEquals(6, interpreterSettingManager2.get().size());
    interpreterSetting = interpreterSettingManager2.getByName("test");
    assertEquals("test", interpreterSetting.getName());
    assertEquals("test", interpreterSetting.getGroup());
    assertEquals(8, interpreterSetting.getInterpreterInfos().size());
    assertEquals(6, interpreterSetting.getJavaProperties().size());
    assertEquals("value_1", interpreterSetting.getJavaProperties().getProperty("property_1"));
    assertEquals("new_value_2", interpreterSetting.getJavaProperties().getProperty("property_2"));
    assertEquals("value_3", interpreterSetting.getJavaProperties().getProperty("property_3"));
    assertEquals("shared", interpreterSetting.getOption().perNote);
    assertEquals("shared", interpreterSetting.getOption().perUser);
    assertEquals(0, interpreterSetting.getDependencies().size());

    repositories = interpreterSettingManager2.getRepositories();
    assertEquals(2, repositories.size());
    // After loading from file, central repository is replaced and moved to the end
    assertEquals("local", repositories.get(0).getId());
    assertEquals("central", repositories.get(1).getId());

  }

  @Test
  void testCreateUpdateRemoveSetting() throws IOException, InterpreterException {
    // create new interpreter setting
    InterpreterOption option = new InterpreterOption();
    option.setPerNote("scoped");
    option.setPerUser("scoped");
    Map<String, InterpreterProperty> properties = new HashMap<>();
    properties.put("property_4", new InterpreterProperty("property_4","value_4"));

    try {
      interpreterSettingManager.createNewSetting("test2", "test", new ArrayList<Dependency>(), option, properties);
      fail("Should fail due to interpreter already existed");
    } catch (IOException e) {
      assertTrue(e.getMessage().contains("already existed"));
    }

    interpreterSettingManager.createNewSetting("test3", "test", new ArrayList<Dependency>(), option, properties);
    assertEquals(7, interpreterSettingManager.get().size());
    InterpreterSetting interpreterSetting = interpreterSettingManager.getByName("test3");
    assertEquals("test3", interpreterSetting.getName());
    assertEquals("test", interpreterSetting.getGroup());
    // 3 other builtin properties:
    //   * zeppelin.interpeter.output.limit
    //   * zeppelin.interpreter.localRepo
    //   * zeppelin.interpreter.max.poolsize
    assertEquals(4, interpreterSetting.getJavaProperties().size());
    assertEquals("value_4", interpreterSetting.getJavaProperties().getProperty("property_4"));
    assertEquals("scoped", interpreterSetting.getOption().perNote);
    assertEquals("scoped", interpreterSetting.getOption().perUser);
    assertEquals(0, interpreterSetting.getDependencies().size());
    assertNotNull(interpreterSetting.getAngularObjectRegistryListener());
    assertNotNull(interpreterSetting.getRemoteInterpreterProcessListener());
    assertNotNull(interpreterSetting.getDependencyResolver());
    assertNotNull(interpreterSetting.getInterpreterSettingManager());

    // load it again, it should be saved in interpreter-setting.json. So we can restore it properly
    InterpreterSettingManager interpreterSettingManager2 = new InterpreterSettingManager(zConf,
        mock(AngularObjectRegistryListener.class), mock(RemoteInterpreterProcessListener.class),
        storage, pluginManager);
    assertEquals(7, interpreterSettingManager2.get().size());
    interpreterSetting = interpreterSettingManager2.getByName("test3");
    assertEquals("test3", interpreterSetting.getName());
    assertEquals("test", interpreterSetting.getGroup());
    assertEquals(4, interpreterSetting.getJavaProperties().size());
    assertEquals("value_4", interpreterSetting.getJavaProperties().getProperty("property_4"));
    assertEquals("scoped", interpreterSetting.getOption().perNote);
    assertEquals("scoped", interpreterSetting.getOption().perUser);
    assertEquals(0, interpreterSetting.getDependencies().size());

    // update interpreter setting
    InterpreterOption newOption = new InterpreterOption();
    newOption.setPerNote("scoped");
    newOption.setPerUser("isolated");
    Map<String, InterpreterProperty> newProperties = new HashMap<>(properties);
    newProperties.put("property_4", new InterpreterProperty("property_4", "new_value_4"));
    List<Dependency> newDependencies = new ArrayList<>();
    newDependencies.add(new Dependency("com.databricks:spark-avro_2.11:3.1.0"));
    interpreterSettingManager.setPropertyAndRestart(interpreterSetting.getId(), newOption, newProperties, newDependencies);
    interpreterSetting = interpreterSettingManager.get(interpreterSetting.getId());
    assertEquals("test3", interpreterSetting.getName());
    assertEquals("test", interpreterSetting.getGroup());
    assertEquals(4, interpreterSetting.getJavaProperties().size());
    assertEquals("new_value_4", interpreterSetting.getJavaProperties().getProperty("property_4"));
    assertEquals("scoped", interpreterSetting.getOption().perNote);
    assertEquals("isolated", interpreterSetting.getOption().perUser);
    assertEquals(1, interpreterSetting.getDependencies().size());
    assertNotNull(interpreterSetting.getAngularObjectRegistryListener());
    assertNotNull(interpreterSetting.getRemoteInterpreterProcessListener());
    assertNotNull(interpreterSetting.getDependencyResolver());
    assertNotNull(interpreterSetting.getInterpreterSettingManager());

    // restart in note page
    // create 3 sessions as it is scoped mode
    interpreterSetting.getOption().setPerUser("scoped");
    interpreterSetting.getDefaultInterpreter("user1", note1Id);
    interpreterSetting.getDefaultInterpreter("user2", note2Id);
    interpreterSetting.getDefaultInterpreter("user3", note3Id);
    InterpreterGroup interpreterGroup = interpreterSetting.getInterpreterGroup("user1", note1Id);
    assertEquals(3, interpreterGroup.getSessionNum());
    // only close user1's session
    interpreterSettingManager.restart(interpreterSetting.getId(), "user1", note1Id);
    assertEquals(2, interpreterGroup.getSessionNum());

    // remove interpreter setting
    interpreterSettingManager.remove(interpreterSetting.getId());
    assertEquals(6, interpreterSettingManager.get().size());

    // load it again
    InterpreterSettingManager interpreterSettingManager3 = new InterpreterSettingManager(zConf,
        mock(AngularObjectRegistryListener.class), mock(RemoteInterpreterProcessListener.class),
        storage, pluginManager);
    assertEquals(6, interpreterSettingManager3.get().size());

  }

  @Test
  void testGetEditor() {
    // get editor setting from interpreter-setting.json
    Map<String, Object> editor = interpreterSettingManager.getEditorSetting("%test.echo", note1Id);
    assertEquals("java", editor.get("language"));

    editor = interpreterSettingManager.getEditorSetting("%mock1", note1Id);
    assertEquals("python", editor.get("language"));
  }

  @Test
  void testGetEditorFallbackLogging() {
    Logger logger = Logger.getLogger(InterpreterSettingManager.class);
    TestAppender appender = new TestAppender();
    logger.addAppender(appender);

    try {
      Map<String, Object> editor =
          interpreterSettingManager.getEditorSetting("%test.nonexistent", note1Id);

      assertEquals("text", editor.get("language"));
      assertEquals(false, editor.get("editOnDblClick"));

      LoggingEvent warning = appender.getWarnEvent();
      assertNotNull(warning);
      assertNotNull(warning.getRenderedMessage());
      assertTrue(warning.getRenderedMessage().contains("test"));
      assertTrue(warning.getRenderedMessage().contains("nonexistent"));
      assertNotNull(warning.getThrowableInformation());
      assertNotNull(warning.getThrowableInformation().getThrowable());
    } finally {
      logger.removeAppender(appender);
    }
  }

  @Test
  void testRestartShared() throws InterpreterException {
    InterpreterSetting interpreterSetting = interpreterSettingManager.getByName("test");
    interpreterSetting.getOption().setPerUser("shared");
    interpreterSetting.getOption().setPerNote("shared");

    interpreterSetting.getOrCreateSession("user1", note1Id);
    interpreterSetting.getOrCreateInterpreterGroup("user2", note2Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());

    interpreterSettingManager.restart(interpreterSetting.getId(), "user1", note1Id);
    assertEquals(0, interpreterSetting.getAllInterpreterGroups().size());
  }

  @Test
  void testGetInterpreterProcessStatuses() throws InterpreterException {
    // no interpreter group has been created yet
    assertTrue(interpreterSettingManager.getInterpreterProcessStatuses().isEmpty());

    InterpreterSetting interpreterSetting = interpreterSettingManager.getByName("test");
    interpreterSetting.getOption().setPerUser("shared");
    interpreterSetting.getOption().setPerNote("shared");
    interpreterSetting.getOrCreateSession("user1", note1Id);

    List<InterpreterProcessStatus> statuses =
        interpreterSettingManager.getInterpreterProcessStatuses();
    assertEquals(1, statuses.size());
    InterpreterProcessStatus status = statuses.get(0);
    assertEquals("test", status.getSettingName());
    assertEquals(1, status.getNumSessions());
    // process starts lazily on first interpret, so it is not started at this point
    assertFalse(status.isStarted());
    assertFalse(status.isLaunching());
    assertNull(status.getHost());
    assertEquals(-1, status.getPort());
  }

  @Test
  void testRestartPerUserIsolated() throws InterpreterException {
    InterpreterSetting interpreterSetting = interpreterSettingManager.getByName("test");
    interpreterSetting.getOption().setPerUser("isolated");
    interpreterSetting.getOption().setPerNote("shared");

    interpreterSetting.getOrCreateSession("user1", note1Id);
    interpreterSetting.getOrCreateSession("user2", note2Id);
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().size());

    interpreterSettingManager.restart(interpreterSetting.getId(), "user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
  }

  @Test
  void testRestartPerNoteIsolated() throws InterpreterException {
    InterpreterSetting interpreterSetting = interpreterSettingManager.getByName("test");
    interpreterSetting.getOption().setPerUser("shared");
    interpreterSetting.getOption().setPerNote("isolated");

    interpreterSetting.getOrCreateSession("user1", note1Id);
    interpreterSetting.getOrCreateSession("user2", note2Id);
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().size());

    interpreterSettingManager.restart(interpreterSetting.getId(), "user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
  }

  @Test
  void testRestartPerUserScoped() throws InterpreterException {
    InterpreterSetting interpreterSetting = interpreterSettingManager.getByName("test");
    interpreterSetting.getOption().setPerUser("scoped");
    interpreterSetting.getOption().setPerNote("shared");

    interpreterSetting.getOrCreateSession("user1", note1Id);
    interpreterSetting.getOrCreateSession("user2", note2Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    interpreterSettingManager.restart(interpreterSetting.getId(), "user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());
  }

  @Test
  void testRestartPerNoteScoped() throws InterpreterException {
    InterpreterSetting interpreterSetting = interpreterSettingManager.getByName("test");
    interpreterSetting.getOption().setPerUser("shared");
    interpreterSetting.getOption().setPerNote("scoped");

    interpreterSetting.getOrCreateSession("user1", note1Id);
    interpreterSetting.getOrCreateSession("user2", note2Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    interpreterSettingManager.restart(interpreterSetting.getId(), "user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());
  }

  @Test
  void testInterpreterInclude() throws Exception {
    try {
      System.setProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_INTERPRETER_INCLUDES.getVarName(), "mock1");
      setUp();

      assertEquals(1, interpreterSettingManager.get().size());
      assertEquals("mock1", interpreterSettingManager.get().get(0).getGroup());
    } finally {
      System.clearProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_INTERPRETER_INCLUDES.getVarName());
    }
  }

  @Test
  void testInterpreterExclude() throws Exception {
    try {
      System.setProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_INTERPRETER_EXCLUDES.getVarName(),
              "test,config_test,mock_resource_pool");
      setUp();

      assertEquals(2, interpreterSettingManager.get().size());
      assertNotNull(interpreterSettingManager.getByName("mock1"));
      assertNotNull(interpreterSettingManager.getByName("mock2"));
    } finally {
      System.clearProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_INTERPRETER_EXCLUDES.getVarName());
    }
  }

  @Test
  void testInterpreterIncludeExcludeTogether() throws Exception {
    try {
      System.setProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_INTERPRETER_INCLUDES.getVarName(),
              "test,");
      System.setProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_INTERPRETER_EXCLUDES.getVarName(),
              "config_test,mock_resource_pool");

      try {
        setUp();
        fail("Should not able to create InterpreterSettingManager");
      } catch (Exception e) {
        e.printStackTrace();
        assertEquals("zeppelin.interpreter.include and zeppelin.interpreter.exclude can not be specified together, only one can be set.",
                e.getMessage());
      }
    } finally {
      System.clearProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_INTERPRETER_INCLUDES.getVarName());
      System.clearProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_INTERPRETER_EXCLUDES.getVarName());
    }
  }

  private static class TestAppender extends AppenderSkeleton {
    private final List<LoggingEvent> events = new ArrayList<>();

    @Override
    protected void append(LoggingEvent event) {
      events.add(event);
    }

    LoggingEvent getWarnEvent() {
      return events.stream()
          .filter(event -> Level.WARN.equals(event.getLevel()))
          .findFirst()
          .orElse(null);
    }

    @Override
    public void close() {
    }

    @Override
    public boolean requiresLayout() {
      return false;
    }
  }
}
