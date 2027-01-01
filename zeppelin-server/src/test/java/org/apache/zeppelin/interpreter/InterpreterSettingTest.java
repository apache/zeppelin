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

import com.google.common.collect.Lists;
import org.apache.zeppelin.dep.Dependency;
import org.apache.zeppelin.dep.DependencyResolver;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterRunningProcess;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InterpreterSettingTest extends AbstractInterpreterTest{

  private static final Logger LOGGER = LoggerFactory.getLogger(InterpreterSettingTest.class);

  private InterpreterSettingManager interpreterSettingManager;
  private String note1Id;
  private String note2Id;


  @Override
  @BeforeEach
  public void setUp() throws Exception {
    super.setUp();
    interpreterSettingManager = mock(InterpreterSettingManager.class);
    when(interpreterSettingManager.getNotebook()).thenReturn(notebook);

    note1Id = notebook.createNote("/note_1", AuthenticationInfo.ANONYMOUS);
    note2Id = notebook.createNote("/note_2", AuthenticationInfo.ANONYMOUS);
  }

  @Test
  void testCreateInterpreters() {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.SHARED);
    InterpreterInfo interpreterInfo1 = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<String, Object>(), new HashMap<String, Object>());
    InterpreterInfo interpreterInfo2 = new InterpreterInfo(DoubleEchoInterpreter.class.getName(),
        "double_echo", false, new HashMap<String, Object>(),
        new HashMap<String, Object>());
    List<InterpreterInfo> interpreterInfos = new ArrayList<>();
    interpreterInfos.add(interpreterInfo1);
    interpreterInfos.add(interpreterInfo2);

    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(interpreterInfos)
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();

    // create default interpreter for user1 and note1
    assertEquals(EchoInterpreter.class.getName(), interpreterSetting.getDefaultInterpreter("user1", note1Id).getClassName());

    // create interpreter echo for user1 and note1
    assertEquals(EchoInterpreter.class.getName(), interpreterSetting.getInterpreter("user1", note1Id, "echo").getClassName());
    assertEquals(interpreterSetting.getDefaultInterpreter("user1", note1Id), interpreterSetting.getInterpreter("user1", note1Id, "echo"));

    // create interpreter double_echo for user1 and note1
    assertEquals(DoubleEchoInterpreter.class.getName(), interpreterSetting.getInterpreter("user1", note1Id, "double_echo").getClassName());

    // create non-existed interpreter
    assertNull(interpreterSetting.getInterpreter("user1", note1Id, "invalid_echo"));
  }

  @Test
  void testSharedMode() {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.SHARED);
    InterpreterInfo interpreterInfo1 = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<String, Object>(), new HashMap<String, Object>());
    InterpreterInfo interpreterInfo2 = new InterpreterInfo(DoubleEchoInterpreter.class.getName(),
        "double_echo", false, new HashMap<String, Object>(), new HashMap<String, Object>());
    List<InterpreterInfo> interpreterInfos = new ArrayList<>();
    interpreterInfos.add(interpreterInfo1);
    interpreterInfos.add(interpreterInfo2);
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(interpreterInfos)
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();

    // create default interpreter for user1 and note1
    Interpreter interpreter = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals("test-shared_process", interpreter.getInterpreterGroup().getId());

    // create default interpreter for user2 and note1
    interpreterSetting.getDefaultInterpreter("user2", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());

    // create default interpreter user1 and note2
    interpreterSetting.getDefaultInterpreter("user1", note2Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());

    // only 1 session is created, this session is shared across users and notes
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    interpreterSetting.closeInterpreters("user1", note1Id);
    assertEquals(0, interpreterSetting.getAllInterpreterGroups().size());
  }

  @Test
  void closeInterpretersDoesNotHoldTheSettingLockWhileWaitingForTheGroup() throws Exception {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.SHARED);
    InterpreterInfo interpreterInfo = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<>(), new HashMap<>());
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(List.of(interpreterInfo))
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();
    ManagedInterpreterGroup interpreterGroup = (ManagedInterpreterGroup) interpreterSetting
        .getDefaultInterpreter("user1", note1Id).getInterpreterGroup();

    CountDownLatch groupLocked = new CountDownLatch(1);
    CountDownLatch removeGroup = new CountDownLatch(1);
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread remover = new Thread(() -> {
      synchronized (interpreterGroup) {
        groupLocked.countDown();
        try {
          assertTrue(removeGroup.await(5, TimeUnit.SECONDS));
          interpreterSetting.removeInterpreterGroup(interpreterGroup.getId());
        } catch (Throwable t) {
          failure.compareAndSet(null, t);
        }
      }
    }, "interpreter-group-remover");
    remover.setDaemon(true);
    remover.start();
    assertTrue(groupLocked.await(5, TimeUnit.SECONDS));

    Thread closer = new Thread(() -> {
      try {
        interpreterSetting.closeInterpreters("user1", note1Id);
      } catch (Throwable t) {
        failure.compareAndSet(null, t);
      }
    }, "interpreter-group-closer");
    closer.setDaemon(true);
    closer.start();

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (closer.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertEquals(Thread.State.BLOCKED, closer.getState());
    removeGroup.countDown();
    remover.join(TimeUnit.SECONDS.toMillis(5));
    closer.join(TimeUnit.SECONDS.toMillis(5));

    assertFalse(remover.isAlive());
    assertFalse(closer.isAlive());
    assertNull(failure.get());
  }

  @Test
  void closingFinalSessionCannotReopenTheRetiredGroup() throws Exception {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.SHARED);
    InterpreterInfo interpreterInfo = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<>(), new HashMap<>());
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(List.of(interpreterInfo))
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();
    Interpreter original = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    ManagedInterpreterGroup oldGroup = (ManagedInterpreterGroup) original.getInterpreterGroup();
    List<Interpreter> session = oldGroup.getOrCreateSession("user1", "shared_session");
    Interpreter blockingInterpreter = spy(original);
    CountDownLatch closeEntered = new CountDownLatch(1);
    CountDownLatch releaseClose = new CountDownLatch(1);
    doAnswer(call -> {
      closeEntered.countDown();
      assertTrue(releaseClose.await(5, TimeUnit.SECONDS));
      return null;
    }).when(blockingInterpreter).close();
    session.set(session.indexOf(original), blockingInterpreter);

    AtomicReference<Throwable> closeFailure = new AtomicReference<>();
    Thread closer = new Thread(() -> {
      try {
        interpreterSetting.closeInterpreters("user1", note1Id);
      } catch (Throwable t) {
        closeFailure.set(t);
      }
    }, "final-session-closer");
    closer.setDaemon(true);
    closer.start();
    assertTrue(closeEntered.await(5, TimeUnit.SECONDS));

    AtomicReference<Interpreter> reopened = new AtomicReference<>();
    Thread opener = new Thread(() -> {
      try {
        reopened.set(interpreterSetting.getDefaultInterpreter("user1", note1Id));
      } catch (Throwable t) {
        closeFailure.compareAndSet(null, t);
      }
    }, "replacement-group-opener");
    opener.setDaemon(true);
    opener.start();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (opener.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertEquals(Thread.State.WAITING, opener.getState());
    assertNull(reopened.get());

    releaseClose.countDown();
    closer.join(TimeUnit.SECONDS.toMillis(5));
    opener.join(TimeUnit.SECONDS.toMillis(5));
    assertFalse(closer.isAlive());
    assertFalse(opener.isAlive());
    assertNull(closeFailure.get());
    ManagedInterpreterGroup newGroup =
        (ManagedInterpreterGroup) reopened.get().getInterpreterGroup();
    assertNotSame(oldGroup, newGroup);
    assertSame(newGroup, interpreterSetting.getInterpreterGroup("user1", note1Id));
  }

  @Test
  void closeWaitsForAnAdmittedGroupOperation() throws Exception {
    InterpreterSetting interpreterSetting = createSharedEchoSetting();
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) interpreterSetting
        .getDefaultInterpreter("user1", note1Id).getInterpreterGroup();
    CountDownLatch operationEntered = new CountDownLatch(1);
    CountDownLatch releaseOperation = new CountDownLatch(1);
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread operation = new Thread(() -> {
      try {
        assertTrue(interpreterSetting.runIfUserAuthorized(
            List.of("user1"), group, currentGroup -> {
              operationEntered.countDown();
              try {
                assertTrue(releaseOperation.await(5, TimeUnit.SECONDS));
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
              }
            }));
      } catch (Throwable t) {
        failure.compareAndSet(null, t);
      }
    }, "authorized-group-operation");
    operation.setDaemon(true);
    operation.start();
    assertTrue(operationEntered.await(5, TimeUnit.SECONDS));

    Thread closer = new Thread(() -> {
      try {
        interpreterSetting.closeInterpreters("user1", note1Id);
      } catch (Throwable t) {
        failure.compareAndSet(null, t);
      }
    }, "admitted-operation-closer");
    closer.setDaemon(true);
    closer.start();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (closer.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertEquals(Thread.State.BLOCKED, closer.getState());
    assertSame(group, interpreterSetting.getInterpreterGroup("user1", note1Id));

    releaseOperation.countDown();
    operation.join(TimeUnit.SECONDS.toMillis(5));
    closer.join(TimeUnit.SECONDS.toMillis(5));
    assertFalse(operation.isAlive());
    assertFalse(closer.isAlive());
    assertNull(failure.get());
  }

  @Test
  void scopedSessionCannotReopenUntilItsPreviousCloseFinishes() throws Exception {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.SCOPED);
    InterpreterInfo interpreterInfo = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<>(), new HashMap<>());
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(List.of(interpreterInfo))
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();
    Interpreter original = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    interpreterSetting.getDefaultInterpreter("user2", note1Id);
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) original.getInterpreterGroup();
    List<Interpreter> user1Session = group.getOrCreateSession("user1", "user1");
    Interpreter blockingInterpreter = spy(original);
    CountDownLatch closeEntered = new CountDownLatch(1);
    CountDownLatch releaseClose = new CountDownLatch(1);
    doAnswer(call -> {
      closeEntered.countDown();
      assertTrue(releaseClose.await(5, TimeUnit.SECONDS));
      return null;
    }).when(blockingInterpreter).close();
    user1Session.set(user1Session.indexOf(original), blockingInterpreter);

    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread closer = new Thread(() -> {
      try {
        interpreterSetting.closeInterpreters("user1", note1Id);
      } catch (Throwable t) {
        failure.compareAndSet(null, t);
      }
    }, "scoped-session-closer");
    closer.setDaemon(true);
    closer.start();
    assertTrue(closeEntered.await(5, TimeUnit.SECONDS));

    AtomicReference<Interpreter> reopened = new AtomicReference<>();
    Thread opener = new Thread(() -> {
      try {
        reopened.set(interpreterSetting.getDefaultInterpreter("user1", note1Id));
      } catch (Throwable t) {
        failure.compareAndSet(null, t);
      }
    }, "scoped-session-opener");
    opener.setDaemon(true);
    opener.start();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (opener.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertEquals(Thread.State.WAITING, opener.getState());
    assertNull(reopened.get());

    releaseClose.countDown();
    closer.join(TimeUnit.SECONDS.toMillis(5));
    opener.join(TimeUnit.SECONDS.toMillis(5));
    assertFalse(closer.isAlive());
    assertFalse(opener.isAlive());
    assertNull(failure.get());
    assertNotNull(reopened.get());
    assertSame(group, reopened.get().getInterpreterGroup());
  }

  @Test
  void finalRetirementDrainsOtherClosingSessions() throws Exception {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.SCOPED);
    InterpreterInfo interpreterInfo = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<>(), new HashMap<>());
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(List.of(interpreterInfo))
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();
    Interpreter user1 = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    Interpreter user2 = interpreterSetting.getDefaultInterpreter("user2", note1Id);
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) user1.getInterpreterGroup();
    List<Interpreter> user1Session = group.getOrCreateSession("user1", "user1");
    List<Interpreter> user2Session = group.getOrCreateSession("user2", "user2");
    CountDownLatch user1CloseEntered = new CountDownLatch(1);
    CountDownLatch user2CloseEntered = new CountDownLatch(1);
    CountDownLatch releaseUser1 = new CountDownLatch(1);
    CountDownLatch releaseUser2 = new CountDownLatch(1);
    Interpreter blockingUser1 = spy(user1);
    Interpreter blockingUser2 = spy(user2);
    doAnswer(call -> {
      user1CloseEntered.countDown();
      assertTrue(releaseUser1.await(5, TimeUnit.SECONDS));
      return null;
    }).when(blockingUser1).close();
    doAnswer(call -> {
      user2CloseEntered.countDown();
      assertTrue(releaseUser2.await(5, TimeUnit.SECONDS));
      return null;
    }).when(blockingUser2).close();
    user1Session.set(user1Session.indexOf(user1), blockingUser1);
    user2Session.set(user2Session.indexOf(user2), blockingUser2);

    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread firstCloser = closeSession(
        interpreterSetting, "user1", "first-scoped-session-closer", failure);
    assertTrue(user1CloseEntered.await(5, TimeUnit.SECONDS));
    Thread finalCloser = closeSession(
        interpreterSetting, "user2", "final-scoped-session-closer", failure);
    assertTrue(user2CloseEntered.await(5, TimeUnit.SECONDS));

    releaseUser2.countDown();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (finalCloser.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertEquals(Thread.State.WAITING, finalCloser.getState());
    assertSame(group, interpreterSetting.getInterpreterGroup("user1", note1Id));

    releaseUser1.countDown();
    firstCloser.join(TimeUnit.SECONDS.toMillis(5));
    finalCloser.join(TimeUnit.SECONDS.toMillis(5));
    assertFalse(firstCloser.isAlive());
    assertFalse(finalCloser.isAlive());
    assertNull(failure.get());
    assertNull(interpreterSetting.getInterpreterGroup("user1", note1Id));
  }

  @Test
  void fullSettingCloseKeepsTheOldGroupMappedUntilRetirementCompletes() throws Exception {
    InterpreterSetting interpreterSetting = createSharedEchoSetting();
    Interpreter original = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    ManagedInterpreterGroup oldGroup = (ManagedInterpreterGroup) original.getInterpreterGroup();
    List<Interpreter> session = oldGroup.getOrCreateSession("user1", "shared_session");
    Interpreter blockingInterpreter = spy(original);
    CountDownLatch closeEntered = new CountDownLatch(1);
    CountDownLatch releaseClose = new CountDownLatch(1);
    doAnswer(call -> {
      closeEntered.countDown();
      assertTrue(releaseClose.await(5, TimeUnit.SECONDS));
      return null;
    }).when(blockingInterpreter).close();
    session.set(session.indexOf(original), blockingInterpreter);

    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread closer = new Thread(() -> {
      try {
        interpreterSetting.close();
      } catch (Throwable t) {
        failure.compareAndSet(null, t);
      }
    }, "interpreter-setting-closer");
    closer.setDaemon(true);
    closer.start();
    assertTrue(closeEntered.await(5, TimeUnit.SECONDS));

    AtomicReference<Interpreter> replacement = new AtomicReference<>();
    Thread opener = new Thread(() -> {
      try {
        replacement.set(interpreterSetting.getDefaultInterpreter("user1", note1Id));
      } catch (Throwable t) {
        failure.compareAndSet(null, t);
      }
    }, "interpreter-setting-opener");
    opener.setDaemon(true);
    opener.start();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (opener.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertEquals(Thread.State.WAITING, opener.getState());
    assertSame(oldGroup, interpreterSetting.getInterpreterGroup("user1", note1Id));

    releaseClose.countDown();
    closer.join(TimeUnit.SECONDS.toMillis(5));
    opener.join(TimeUnit.SECONDS.toMillis(5));
    assertFalse(closer.isAlive());
    assertFalse(opener.isAlive());
    assertNull(failure.get());
    assertNotNull(replacement.get());
    assertNotSame(oldGroup, replacement.get().getInterpreterGroup());
  }

  @Test
  void failedSessionCloseCannotReopenTheUnknownRemoteSession() throws Exception {
    InterpreterSetting interpreterSetting = spy(createSharedEchoSetting());
    RemoteInterpreterRunningProcess process = mock(RemoteInterpreterRunningProcess.class);
    when(process.isStopManagedExternally()).thenReturn(true);
    when(process.isRunning()).thenReturn(true);
    doReturn(process).when(interpreterSetting)
        .createInterpreterProcess(anyString(), anyString(), any(Properties.class));
    Interpreter original = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) original.getInterpreterGroup();
    assertSame(process, group.getOrCreateInterpreterProcess("user1", new Properties()));
    replaceWithInterpreterFailingToClose(group, original);

    assertThrows(IllegalStateException.class,
        () -> interpreterSetting.closeInterpreters("user1", note1Id));

    assertSame(group, interpreterSetting.getInterpreterGroup("user1", note1Id));
    assertSame(process, group.getRemoteInterpreterProcess());
    assertThrows(IllegalStateException.class,
        () -> interpreterSetting.getDefaultInterpreter("user1", note1Id));
    verify(process, never()).stop();
    verify(process, never()).close();
  }

  @Test
  void failedSessionCloseDoesNotBlockTheGroupOnceItsProcessHasStopped() throws Exception {
    InterpreterSetting interpreterSetting = spy(createSharedEchoSetting());
    RemoteInterpreterProcess process = mock(RemoteInterpreterProcess.class);
    when(process.waitForTermination(anyLong())).thenReturn(true);
    doReturn(process).when(interpreterSetting)
        .createInterpreterProcess(anyString(), anyString(), any(Properties.class));
    Interpreter original = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) original.getInterpreterGroup();
    assertSame(process, group.getOrCreateInterpreterProcess("user1", new Properties()));
    replaceWithInterpreterFailingToClose(group, original);

    interpreterSetting.closeInterpreters("user1", note1Id);

    verify(process).stop();
    assertNull(interpreterSetting.getInterpreterGroup("user1", note1Id));
    Interpreter replacement = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    assertNotSame(group, replacement.getInterpreterGroup());
  }

  @Test
  void failedSessionCloseDetachesAnExternallyManagedProcessThatIsNotRunning() throws Exception {
    InterpreterSetting interpreterSetting = spy(createSharedEchoSetting());
    RemoteInterpreterRunningProcess process = mock(RemoteInterpreterRunningProcess.class);
    when(process.isStopManagedExternally()).thenReturn(true);
    when(process.isRunning()).thenReturn(false);
    doReturn(process).when(interpreterSetting)
        .createInterpreterProcess(anyString(), anyString(), any(Properties.class));
    Interpreter original = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) original.getInterpreterGroup();
    assertSame(process, group.getOrCreateInterpreterProcess("user1", new Properties()));
    replaceWithInterpreterFailingToClose(group, original);

    interpreterSetting.closeInterpreters("user1", note1Id);

    assertNull(interpreterSetting.getInterpreterGroup("user1", note1Id));
    assertNull(group.getRemoteInterpreterProcess());
    verify(process, never()).stop();
    verify(process).close();
  }

  @Test
  void fullSettingCloseDoesNotBlockTheGroupAfterAFailedInterpreterClose() throws Exception {
    InterpreterSetting interpreterSetting = createSharedEchoSetting();
    Interpreter original = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) original.getInterpreterGroup();
    replaceWithInterpreterFailingToClose(group, original);

    interpreterSetting.close();

    assertNull(interpreterSetting.getInterpreterGroup("user1", note1Id));
    Interpreter replacement = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    assertNotSame(group, replacement.getInterpreterGroup());
  }

  @Test
  void fullSettingCloseDetachesTheExternallyManagedGroup() throws Exception {
    InterpreterSetting interpreterSetting = spy(createSharedEchoSetting());
    RemoteInterpreterRunningProcess process = mock(RemoteInterpreterRunningProcess.class);
    when(process.isStopManagedExternally()).thenReturn(true);
    doReturn(process).when(interpreterSetting)
        .createInterpreterProcess(anyString(), anyString(), any(Properties.class));
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) interpreterSetting
        .getDefaultInterpreter("user1", note1Id).getInterpreterGroup();
    assertSame(process,
        group.getOrCreateInterpreterProcess("user1", new Properties()));

    interpreterSetting.close();

    assertNull(interpreterSetting.getInterpreterGroup("user1", note1Id));
    assertNull(group.getRemoteInterpreterProcess());
    verify(process, never()).stop();
    verify(process).close();
  }

  @Test
  void fullSettingCloseJoinsAndReportsAnExistingRetirementFailure() throws Exception {
    InterpreterSetting interpreterSetting = spy(createSharedEchoSetting());
    RemoteInterpreterProcess process = mock(RemoteInterpreterProcess.class);
    CountDownLatch terminationWaitEntered = new CountDownLatch(1);
    CountDownLatch releaseTermination = new CountDownLatch(1);
    when(process.waitForTermination(anyLong())).thenAnswer(invocation -> {
      terminationWaitEntered.countDown();
      assertTrue(releaseTermination.await(5, TimeUnit.SECONDS));
      return false;
    });
    doReturn(process).when(interpreterSetting)
        .createInterpreterProcess(anyString(), anyString(), any(Properties.class));
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) interpreterSetting
        .getDefaultInterpreter("user1", note1Id).getInterpreterGroup();
    assertSame(process, group.getOrCreateInterpreterProcess("user1", new Properties()));

    AtomicReference<Throwable> sessionFailure = new AtomicReference<>();
    Thread sessionCloser = closeSession(
        interpreterSetting, "user1", "interpreter-session-closer", sessionFailure);
    assertTrue(terminationWaitEntered.await(5, TimeUnit.SECONDS));

    AtomicReference<Throwable> settingFailure = new AtomicReference<>();
    Thread settingCloser = new Thread(() -> {
      try {
        interpreterSetting.close();
      } catch (Throwable t) {
        settingFailure.set(t);
      }
    }, "interpreter-setting-joiner");
    settingCloser.setDaemon(true);
    settingCloser.start();
    settingCloser.join(TimeUnit.MILLISECONDS.toMillis(100));
    assertTrue(settingCloser.isAlive());

    releaseTermination.countDown();
    sessionCloser.join(TimeUnit.SECONDS.toMillis(5));
    settingCloser.join(TimeUnit.SECONDS.toMillis(5));
    assertFalse(sessionCloser.isAlive());
    assertFalse(settingCloser.isAlive());
    assertNotNull(sessionFailure.get());
    assertNotNull(settingFailure.get());
    assertSame(group, interpreterSetting.getInterpreterGroup("user1", note1Id));
  }

  @Test
  void processUnregisterRetiresAnExternallyManagedGroup() throws Exception {
    InterpreterSetting interpreterSetting = spy(createSharedEchoSetting());
    RemoteInterpreterRunningProcess process = mock(RemoteInterpreterRunningProcess.class);
    when(process.isStopManagedExternally()).thenReturn(true);
    doReturn(process).when(interpreterSetting)
        .createInterpreterProcess(anyString(), anyString(), any(Properties.class));
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) interpreterSetting
        .getDefaultInterpreter("user1", note1Id).getInterpreterGroup();
    assertSame(process,
        group.getOrCreateInterpreterProcess("user1", new Properties()));

    group.closeAfterInterpreterProcessUnregistered();

    assertNull(interpreterSetting.getInterpreterGroup("user1", note1Id));
    assertNull(group.getRemoteInterpreterProcess());
    verify(process, never()).stop();
    verify(process).close();
  }

  @Test
  void finalRetirementWaitsForAsynchronousProcessTermination() throws Exception {
    InterpreterSetting interpreterSetting = spy(createSharedEchoSetting());
    RemoteInterpreterProcess process = mock(RemoteInterpreterProcess.class);
    CountDownLatch terminationWaitEntered = new CountDownLatch(1);
    CountDownLatch releaseTermination = new CountDownLatch(1);
    when(process.waitForTermination(anyLong())).thenAnswer(invocation -> {
      terminationWaitEntered.countDown();
      assertTrue(releaseTermination.await(5, TimeUnit.SECONDS));
      return true;
    });
    doReturn(process).when(interpreterSetting)
        .createInterpreterProcess(anyString(), anyString(), any(Properties.class));
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) interpreterSetting
        .getDefaultInterpreter("user1", note1Id).getInterpreterGroup();
    assertSame(process, group.getOrCreateInterpreterProcess("user1", new Properties()));

    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread closer = closeSession(
        interpreterSetting, "user1", "async-process-closer", failure);
    assertTrue(terminationWaitEntered.await(5, TimeUnit.SECONDS));
    assertSame(group, interpreterSetting.getInterpreterGroup("user1", note1Id));
    assertTrue(group.isRetired());

    releaseTermination.countDown();
    closer.join(TimeUnit.SECONDS.toMillis(5));
    assertFalse(closer.isAlive());
    assertNull(failure.get());
    assertNull(interpreterSetting.getInterpreterGroup("user1", note1Id));
    verify(process).stop();
  }

  @Test
  void unregisterDuringExternalProcessRetirementPreventsReuse() throws Exception {
    InterpreterSetting interpreterSetting = spy(createSharedEchoSetting());
    RemoteInterpreterRunningProcess process = mock(RemoteInterpreterRunningProcess.class);
    CountDownLatch reuseCheckEntered = new CountDownLatch(1);
    CountDownLatch releaseReuseCheck = new CountDownLatch(1);
    when(process.isStopManagedExternally()).thenAnswer(invocation -> {
      reuseCheckEntered.countDown();
      assertTrue(releaseReuseCheck.await(5, TimeUnit.SECONDS));
      return true;
    });
    doReturn(process).when(interpreterSetting)
        .createInterpreterProcess(anyString(), anyString(), any(Properties.class));
    ManagedInterpreterGroup group = (ManagedInterpreterGroup) interpreterSetting
        .getDefaultInterpreter("user1", note1Id).getInterpreterGroup();
    assertSame(process, group.getOrCreateInterpreterProcess("user1", new Properties()));

    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread closer = closeSession(
        interpreterSetting, "user1", "external-process-closer", failure);
    assertTrue(reuseCheckEntered.await(5, TimeUnit.SECONDS));
    group.closeAfterInterpreterProcessUnregistered();
    releaseReuseCheck.countDown();

    closer.join(TimeUnit.SECONDS.toMillis(5));
    assertFalse(closer.isAlive());
    assertNull(failure.get());
    assertNull(interpreterSetting.getInterpreterGroup("user1", note1Id));
    assertNull(group.getRemoteInterpreterProcess());
    verify(process, never()).stop();
    verify(process).close();
  }

  private void replaceWithInterpreterFailingToClose(ManagedInterpreterGroup group,
                                                    Interpreter original) throws Exception {
    List<Interpreter> session = group.getOrCreateSession("user1", "shared_session");
    Interpreter failingInterpreter = spy(original);
    // A remote call to a process that has exited or cannot be reached fails this way.
    doThrow(new RuntimeException("broken connection")).when(failingInterpreter).close();
    session.set(session.indexOf(original), failingInterpreter);
  }

  private Thread closeSession(InterpreterSetting interpreterSetting, String user,
                              String threadName, AtomicReference<Throwable> failure) {
    Thread closer = new Thread(() -> {
      try {
        interpreterSetting.closeInterpreters(user, note1Id);
      } catch (Throwable t) {
        failure.compareAndSet(null, t);
      }
    }, threadName);
    closer.setDaemon(true);
    closer.start();
    return closer;
  }

  private InterpreterSetting createSharedEchoSetting() {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.SHARED);
    InterpreterInfo interpreterInfo = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<>(), new HashMap<>());
    return new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(List.of(interpreterInfo))
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();
  }

  @Test
  void testPerUserScopedMode() {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.SCOPED);
    InterpreterInfo interpreterInfo1 = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<String, Object>(), new HashMap<String, Object>());
    InterpreterInfo interpreterInfo2 = new InterpreterInfo(DoubleEchoInterpreter.class.getName(),
        "double_echo", false, new HashMap<String, Object>(), new HashMap<String, Object>());
    List<InterpreterInfo> interpreterInfos = new ArrayList<>();
    interpreterInfos.add(interpreterInfo1);
    interpreterInfos.add(interpreterInfo2);
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(interpreterInfos)
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();

    // create interpreter for user1 and note1
    Interpreter interpreter = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());
    assertEquals("test-shared_process", interpreter.getInterpreterGroup().getId());

    // create interpreter for user2 and note1
    interpreterSetting.getDefaultInterpreter("user2", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    interpreterSetting.closeInterpreters("user1", note1Id);
    // InterpreterGroup is still there, but one session is removed
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    interpreterSetting.closeInterpreters("user2", note1Id);
    assertEquals(0, interpreterSetting.getAllInterpreterGroups().size());
  }

  @Test
  void testPerNoteScopedMode() {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerNote(InterpreterOption.SCOPED);
    InterpreterInfo interpreterInfo1 = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<String, Object>(), new HashMap<String, Object>());
    InterpreterInfo interpreterInfo2 = new InterpreterInfo(DoubleEchoInterpreter.class.getName(),
        "double_echo", false, new HashMap<String, Object>(), new HashMap<String, Object>());
    List<InterpreterInfo> interpreterInfos = new ArrayList<>();
    interpreterInfos.add(interpreterInfo1);
    interpreterInfos.add(interpreterInfo2);
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(interpreterInfos)
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();

    // create interpreter for user1 and note1
    Interpreter interpreter = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());
    assertEquals("test-shared_process", interpreter.getInterpreterGroup().getId());

    // create interpreter for user1 and note2
    interpreterSetting.getDefaultInterpreter("user1", note2Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    interpreterSetting.closeInterpreters("user1", note1Id);
    // InterpreterGroup is still there, but one session is removed
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    interpreterSetting.closeInterpreters("user1", note2Id);
    assertEquals(0, interpreterSetting.getAllInterpreterGroups().size());
  }

  @Test
  void testPerUserIsolatedMode() {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.ISOLATED);
    InterpreterInfo interpreterInfo1 = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<String, Object>(), new HashMap<String, Object>());
    InterpreterInfo interpreterInfo2 = new InterpreterInfo(DoubleEchoInterpreter.class.getName(),
        "double_echo", false, new HashMap<String, Object>(), new HashMap<String, Object>());
    List<InterpreterInfo> interpreterInfos = new ArrayList<>();
    interpreterInfos.add(interpreterInfo1);
    interpreterInfos.add(interpreterInfo2);
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(interpreterInfos)
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();

    // create interpreter for user1 and note1
    Interpreter interpreter1 = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());
    assertEquals("test-user1", interpreter1.getInterpreterGroup().getId());

    // create interpreter for user2 and note1
    Interpreter interpreter2 = interpreterSetting.getDefaultInterpreter("user2", note1Id);
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals("test-user2", interpreter2.getInterpreterGroup().getId());

    // Each user own one InterpreterGroup and one session per InterpreterGroup
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(1).getSessionNum());

    interpreterSetting.closeInterpreters("user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    interpreterSetting.closeInterpreters("user2", note1Id);
    assertEquals(0, interpreterSetting.getAllInterpreterGroups().size());
  }

  @Test
  void testPerNoteIsolatedMode() {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerNote(InterpreterOption.ISOLATED);
    InterpreterInfo interpreterInfo1 = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<String, Object>(), new HashMap<String, Object>());
    InterpreterInfo interpreterInfo2 = new InterpreterInfo(DoubleEchoInterpreter.class.getName(),
        "double_echo", false, new HashMap<String, Object>(), new HashMap<String, Object>());
    List<InterpreterInfo> interpreterInfos = new ArrayList<>();
    interpreterInfos.add(interpreterInfo1);
    interpreterInfos.add(interpreterInfo2);
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(interpreterInfos)
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();

    // create interpreter for user1 and note1
    Interpreter interpreter1 = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());
    assertEquals("test-" + note1Id, interpreter1.getInterpreterGroup().getId());

    // create interpreter for user2 and note2
    Interpreter interpreter2 = interpreterSetting.getDefaultInterpreter("user1", note2Id);
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals("test-" + note2Id, interpreter2.getInterpreterGroup().getId());

    // Each user own one InterpreterGroup and one session per InterpreterGroup
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(1).getSessionNum());

    interpreterSetting.closeInterpreters("user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    interpreterSetting.closeInterpreters("user1", note2Id);
    assertEquals(0, interpreterSetting.getAllInterpreterGroups().size());
  }

  @Test
  void testPerUserIsolatedPerNoteScopedMode() {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.ISOLATED);
    interpreterOption.setPerNote(InterpreterOption.SCOPED);
    InterpreterInfo interpreterInfo1 = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<String, Object>(), new HashMap<String, Object>());
    InterpreterInfo interpreterInfo2 = new InterpreterInfo(DoubleEchoInterpreter.class.getName(),
        "double_echo", false, new HashMap<String, Object>(), new HashMap<String, Object>());
    List<InterpreterInfo> interpreterInfos = new ArrayList<>();
    interpreterInfos.add(interpreterInfo1);
    interpreterInfos.add(interpreterInfo2);
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(interpreterInfos)
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();

    // create interpreter for user1 and note1
    Interpreter interpreter1 = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());
    assertEquals("test-user1", interpreter1.getInterpreterGroup().getId());

    interpreterSetting.getDefaultInterpreter("user1", note2Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    // create interpreter for user2 and note1
    Interpreter interpreter2 = interpreterSetting.getDefaultInterpreter("user2", note1Id);
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals("test-user2", interpreter2.getInterpreterGroup().getId());

    // group1 for user1 has 2 sessions, and group2 for user2 has 1 session
    assertEquals(interpreterSetting.getInterpreterGroup("user1", note1Id), interpreterSetting.getInterpreterGroup("user1", note2Id));
    assertEquals(2, interpreterSetting.getInterpreterGroup("user1", note1Id).getSessionNum());
    assertEquals(2, interpreterSetting.getInterpreterGroup("user1", note2Id).getSessionNum());
    assertEquals(1, interpreterSetting.getInterpreterGroup("user2", note1Id).getSessionNum());

    // close one session for user1
    interpreterSetting.closeInterpreters("user1", note1Id);
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(1, interpreterSetting.getInterpreterGroup("user1", note1Id).getSessionNum());

    // close another session for user1
    interpreterSetting.closeInterpreters("user1", note2Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());

    // close session for user2
    interpreterSetting.closeInterpreters("user2", note1Id);
    assertEquals(0, interpreterSetting.getAllInterpreterGroups().size());
  }

  @Test
  void testPerUserIsolatedPerNoteIsolatedMode() {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.ISOLATED);
    interpreterOption.setPerNote(InterpreterOption.ISOLATED);
    InterpreterInfo interpreterInfo1 = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<String, Object>(), new HashMap<String, Object>());
    InterpreterInfo interpreterInfo2 = new InterpreterInfo(DoubleEchoInterpreter.class.getName(),
        "double_echo", false, new HashMap<String, Object>(), new HashMap<String, Object>());
    List<InterpreterInfo> interpreterInfos = new ArrayList<>();
    interpreterInfos.add(interpreterInfo1);
    interpreterInfos.add(interpreterInfo2);
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(interpreterInfos)
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();

    // create interpreter for user1 and note1
    Interpreter interpreter1 = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals("test-user1-" + note1Id, interpreter1.getInterpreterGroup().getId());

    // create interpreter for user1 and note2
    Interpreter interpreter2 = interpreterSetting.getDefaultInterpreter("user1", note2Id);
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals("test-user1-" + note2Id, interpreter2.getInterpreterGroup().getId());

    // create interpreter for user2 and note1
    Interpreter interpreter3 = interpreterSetting.getDefaultInterpreter("user2", note1Id);
    assertEquals("test-user2-" + note1Id, interpreter3.getInterpreterGroup().getId());

    // create interpreter for user2 and note2
    Interpreter interpreter4 = interpreterSetting.getDefaultInterpreter("user2", note2Id);
    assertEquals(4, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals("test-user2-" + note2Id, interpreter4.getInterpreterGroup().getId());

    for (InterpreterGroup interpreterGroup : interpreterSetting.getAllInterpreterGroups()) {
      // each InterpreterGroup has one session
      assertEquals(1, interpreterGroup.getSessionNum());
    }

    // close one session for user1 and note1
    interpreterSetting.closeInterpreters("user1", note1Id);
    assertEquals(3, interpreterSetting.getAllInterpreterGroups().size());

    // close one session for user1 and note2
    interpreterSetting.closeInterpreters("user1", note2Id);
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().size());

    // close one session for user2 and note1
    interpreterSetting.closeInterpreters("user2", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());

    // close one session for user2 and note2
    interpreterSetting.closeInterpreters("user2", note2Id);
    assertEquals(0, interpreterSetting.getAllInterpreterGroups().size());
  }

  @Test
  void testPerUserScopedPerNoteScopedMode() {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.SCOPED);
    interpreterOption.setPerNote(InterpreterOption.SCOPED);
    InterpreterInfo interpreterInfo1 = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<String, Object>(), new HashMap<String, Object>());
    InterpreterInfo interpreterInfo2 = new InterpreterInfo(DoubleEchoInterpreter.class.getName(),
        "double_echo", false, new HashMap<String, Object>(), new HashMap<String, Object>());
    List<InterpreterInfo> interpreterInfos = new ArrayList<>();
    interpreterInfos.add(interpreterInfo1);
    interpreterInfos.add(interpreterInfo2);
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("test")
        .setGroup("test")
        .setInterpreterInfos(interpreterInfos)
        .setOption(interpreterOption)
        .setIntepreterSettingManager(interpreterSettingManager)
        .setConf(zConf)
        .create();

    // create interpreter for user1 and note1
    Interpreter interpreter1 = interpreterSetting.getDefaultInterpreter("user1", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());
    assertEquals("test-shared_process", interpreter1.getInterpreterGroup().getId());

    // create interpreter for user1 and note2
    interpreterSetting.getDefaultInterpreter("user1", note2Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    // create interpreter for user2 and note1
    interpreterSetting.getDefaultInterpreter("user2", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(3, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    // create interpreter for user2 and note2
    interpreterSetting.getDefaultInterpreter("user2", note2Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().size());
    assertEquals(4, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    // close one session for user1 and note1
    interpreterSetting.closeInterpreters("user1", note1Id);
    assertEquals(3, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    // close one session for user1 and note2
    interpreterSetting.closeInterpreters("user1", note2Id);
    assertEquals(2, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    // close one session for user2 and note1
    interpreterSetting.closeInterpreters("user2", note1Id);
    assertEquals(1, interpreterSetting.getAllInterpreterGroups().get(0).getSessionNum());

    // close one session for user2 and note2
    interpreterSetting.closeInterpreters("user2", note2Id);
    assertEquals(0, interpreterSetting.getAllInterpreterGroups().size());
  }

  @Test
  void testInterpreterJsonSerializable() {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setPerUser(InterpreterOption.SHARED);
    InterpreterInfo interpreterInfo1 = new InterpreterInfo(EchoInterpreter.class.getName(),
        "echo", true, new HashMap<String, Object>(), new HashMap<String, Object>());
    InterpreterInfo interpreterInfo2 = new InterpreterInfo(DoubleEchoInterpreter.class.getName(),
        "double_echo", false, new HashMap<String, Object>(),
        new HashMap<String, Object>());
    List<InterpreterInfo> interpreterInfos = new ArrayList<>();
    interpreterInfos.add(interpreterInfo1);
    interpreterInfos.add(interpreterInfo2);
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
        .setId("id")
        .setName("id")
        .setGroup("group")
        .setInterpreterInfos(interpreterInfos)
        .setOption(interpreterOption)
        .create();

    String json = InterpreterSetting.toJson(interpreterSetting);

    InterpreterSetting checkIntpSetting = InterpreterSetting.fromJson(json);
    assertEquals("id", checkIntpSetting.getId());
    assertEquals("id", checkIntpSetting.getName());
    assertEquals("group", checkIntpSetting.getGroup());
    assertTrue(checkIntpSetting.getOption().perUserShared());
    assertNotNull(checkIntpSetting.getInterpreterInfo("echo"));
    assertNotNull(checkIntpSetting.getInterpreterInfo("double_echo"));
  }

  @Test
  void testIsUserAuthorized() {
      List<String> userAndRoles = new ArrayList<>();
      userAndRoles.add("User1");
      userAndRoles.add("Role1");
      userAndRoles.add("Role2");
      List<String> owners;
      InterpreterSetting interpreterSetting;
      InterpreterOption interpreterOption;

      // With match
      owners = new ArrayList<>();
      owners.add("Role1");
      interpreterOption = new InterpreterOption();
      interpreterOption.setUserPermission(true);
      interpreterOption.owners = owners;
      interpreterSetting = new InterpreterSetting.Builder()
          .setId("id")
          .setName("id")
          .setGroup("group")
          .setOption(interpreterOption)
          .setConf(zConf)
          .create();
      assertTrue(interpreterSetting.isUserAuthorized(userAndRoles));

      // Without match
      owners = new ArrayList<>();
      owners.add("Role88");
      interpreterOption = new InterpreterOption();
      interpreterOption.setUserPermission(true);
      interpreterOption.owners = owners;
      interpreterSetting = new InterpreterSetting.Builder()
          .setId("id")
          .setName("id")
          .setGroup("group")
          .setOption(interpreterOption)
          .setConf(zConf)
          .create();
      assertFalse(interpreterSetting.isUserAuthorized(userAndRoles));

      // Without permissions
      owners = new ArrayList<>();
      interpreterOption = new InterpreterOption();
      interpreterOption.setUserPermission(false);
      interpreterOption.owners = owners;
      interpreterSetting = new InterpreterSetting.Builder()
          .setId("id")
          .setName("id")
          .setGroup("group")
          .setOption(interpreterOption)
          .create();
      assertTrue(interpreterSetting.isUserAuthorized(userAndRoles));
  }

  @Test
  void testLoadDependency() throws InterruptedException {
    InterpreterOption interpreterOption = new InterpreterOption();
    interpreterOption.setUserPermission(true);
    InterpreterSetting interpreterSetting = new InterpreterSetting.Builder()
            .setId("id")
            .setName("id")
            .setGroup("group")
            .setOption(interpreterOption)
            .setIntepreterSettingManager(interpreterSettingManager)
            .setDependencyResolver(new DependencyResolver("/tmp", null, null, null, null))
            .setConf(zConf)
            .create();

    // set invalid dependency
    interpreterSetting.setDependencies(Lists.newArrayList(new Dependency("a:b:0.1")));
    long start = System.currentTimeMillis();
    long threshold = 60 * 1000;
    while(interpreterSetting.getStatus() != InterpreterSetting.Status.ERROR &&
            (System.currentTimeMillis() - start) < threshold) {
      Thread.sleep(1000);
      LOGGER.warn("Downloading dependency");
    }
    assertTrue(
            interpreterSetting.getErrorReason().contains("Cannot fetch dependencies"),
            interpreterSetting.getErrorReason());

    // clean dependency
    interpreterSetting.setDependencies(new ArrayList<>());
    assertEquals(InterpreterSetting.Status.READY, interpreterSetting.getStatus());
    assertNull(interpreterSetting.getErrorReason());

  }
}
