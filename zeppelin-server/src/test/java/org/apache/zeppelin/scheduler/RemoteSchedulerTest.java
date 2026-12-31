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

package org.apache.zeppelin.scheduler;

import org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars;
import org.apache.zeppelin.interpreter.AbstractInterpreterTest;
import org.apache.zeppelin.interpreter.InterpreterContext;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreter;
import org.apache.zeppelin.resource.LocalResourcePool;
import org.apache.zeppelin.scheduler.Job.Status;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RemoteSchedulerTest extends AbstractInterpreterTest {
  private InterpreterSetting interpreterSetting;
  private final SchedulerFactory schedulerSvc = SchedulerFactory.singleton();
  private String note1Id;

  @Override
  @BeforeEach
  public void setUp() throws Exception {
    super.setUp();
    note1Id = notebook.createNote("/note_1", AuthenticationInfo.ANONYMOUS);
    interpreterSetting = interpreterSettingManager.getInterpreterSettingByName("test");
  }

  @Test
  void remoteJobReportsRunningThenFinishes() throws Exception {
    RemoteInterpreter interpreter = openInterpreter(false);
    TestJob job = remoteJob("job", interpreter, 1000);
    interpreter.getScheduler().submit(job);

    assertTrue(job.running.await(10, TimeUnit.SECONDS));
    job.awaitCompletion(Status.FINISHED);
    assertEquals("1000", job.getReturn());
  }

  @Test
  void testAbortOnPending() throws Exception {
    RemoteInterpreter interpreter = openInterpreter(false);
    // Limit only the local pool so the second job cannot start before cancellation.
    interpreter.setProperty(ConfVars.ZEPPELIN_INTERPRETER_CONNECTION_POOL_SIZE.getVarName(), "1");
    Scheduler scheduler = interpreter.getScheduler();
    CountDownLatch releaseFirst = new CountDownLatch(1);
    TestJob first = new TestJob("first", () -> {
      String result = interpret("first", interpreter, 1000);
      assertTrue(releaseFirst.await(10, TimeUnit.SECONDS));
      return result;
    });
    TestJob second = remoteJob("second", interpreter, 1000);
    second.setResult("previous result");

    scheduler.submit(first);
    scheduler.submit(second);
    try {
      assertTrue(first.running.await(10, TimeUnit.SECONDS));
      assertEquals(Status.PENDING, second.getStatus());
      scheduler.cancel(second.getId());
    } finally {
      releaseFirst.countDown();
    }

    first.awaitCompletion(Status.FINISHED);
    assertNotNull(first.getDateFinished());
    assertEquals("1000", first.getReturn());
    second.awaitCompletion(Status.ABORT);
    assertNull(second.getDateStarted());
    assertNull(second.getDateFinished());
    assertEquals("previous result", second.getReturn());
  }

  @Test
  void removingSchedulerFromWorkerReleasesTheWorker() throws Exception {
    Scheduler scheduler = interpreterSetting.getInterpreter("user1", note1Id, "mock").getScheduler();
    CompletableFuture<Thread> worker = new CompletableFuture<>();
    TestJob job = new TestJob("remove", () -> {
      worker.complete(Thread.currentThread());
      schedulerSvc.removeScheduler(scheduler.getName());
      return "removed";
    });

    scheduler.submit(job);
    Thread thread = worker.get(5, TimeUnit.SECONDS);
    thread.join(TimeUnit.SECONDS.toMillis(5));
    assertFalse(thread.isAlive(), "The worker must exit without waiting for itself");
    assertEquals(Status.FINISHED, job.getStatus());
    assertEquals("removed", job.getReturn());
  }

  @Test
  void blockedRunningListenerDoesNotDelayTheNextSubmission() throws Exception {
    RemoteInterpreter interpreter = mock(RemoteInterpreter.class);
    when(interpreter.isOpened()).thenReturn(true);
    when(interpreter.getStatus("first")).thenReturn(Status.RUNNING.name());
    when(interpreter.getStatus("second")).thenReturn(Status.UNKNOWN.name());
    when(interpreter.getProperty(ConfVars.ZEPPELIN_INTERPRETER_CONNECTION_POOL_SIZE.getVarName()))
        .thenReturn("2");
    Scheduler scheduler = schedulerSvc.createOrGetScheduler(new RemoteScheduler(note1Id, interpreter));
    CountDownLatch listenerEntered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch secondStarted = new CountDownLatch(1);
    JobListener listener = mock(JobListener.class);
    TestJob first = new TestJob("first", () -> {
      release.await();
      return "first";
    });
    doAnswer(call -> {
      listenerEntered.countDown();
      release.await();
      return null;
    }).when(listener).onStatusChange(first, Status.PENDING, Status.RUNNING);
    first.setListener(listener);
    try {
      scheduler.submit(first);
      assertTrue(listenerEntered.await(5, TimeUnit.SECONDS));
      scheduler.submit(new TestJob("second", () -> {
        secondStarted.countDown();
        return "second";
      }));
      assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
    } finally {
      release.countDown();
      schedulerSvc.removeScheduler(scheduler.getName());
    }
  }

  @Test
  void parallelInterpreterRunsBothJobsConcurrently() throws Exception {
    RemoteInterpreter interpreter = openInterpreter(true);
    Scheduler scheduler = interpreter.getScheduler();
    TestJob first = remoteJob("first", interpreter, 3000);
    TestJob second = remoteJob("second", interpreter, 3000);

    scheduler.submit(first);
    scheduler.submit(second);

    assertTrue(first.running.await(10, TimeUnit.SECONDS));
    assertTrue(second.running.await(10, TimeUnit.SECONDS));
    assertTrue(first.isRunning() && second.isRunning(), "Both jobs should overlap");
    first.awaitCompletion(Status.FINISHED);
    second.awaitCompletion(Status.FINISHED);
  }

  private RemoteInterpreter openInterpreter(boolean parallel) throws Exception {
    RemoteInterpreter interpreter =
        (RemoteInterpreter) interpreterSetting.getInterpreter("user1", note1Id, "mock");
    interpreter.setProperty("parallel", Boolean.toString(parallel));
    interpreter.open();
    return interpreter;
  }

  private TestJob remoteJob(String id, RemoteInterpreter interpreter, int millis) {
    return new TestJob(id, () -> interpret(id, interpreter, millis));
  }

  private String interpret(String id, RemoteInterpreter interpreter, int millis) throws Exception {
    InterpreterContext context = InterpreterContext.builder()
        .setNoteId(note1Id)
        .setParagraphId(id)
        .setResourcePool(new LocalResourcePool("pool-" + id))
        .build();
    return interpreter.interpret(String.valueOf(millis), context).message().get(0).getData();
  }

  private static class TestJob extends Job<String> implements JobListener {
    private final CountDownLatch running = new CountDownLatch(1);
    private final CountDownLatch completed = new CountDownLatch(1);
    private final Callable<String> body;
    private String result;

    TestJob(String id, Callable<String> body) {
      super(id, id, null);
      this.body = body;
      setListener(this);
    }

    void awaitCompletion(Status expected) throws InterruptedException {
      assertTrue(completed.await(10, TimeUnit.SECONDS), getId());
      assertEquals(expected, getStatus(), getId());
    }

    @Override
    public void onStatusChange(Job<?> job, Status before, Status after) {
      if (after == Status.RUNNING) {
        running.countDown();
      } else if (after.isCompleted()) {
        completed.countDown();
      }
    }

    @Override
    public void onProgressUpdate(Job<?> job, int progress) {
    }

    @Override
    public String getReturn() {
      return result;
    }

    @Override
    public int progress() {
      return 0;
    }

    @Override
    public Map<String, Object> info() {
      return null;
    }

    @Override
    protected String jobRun() throws Exception {
      return body.call();
    }

    @Override
    protected boolean jobAbort() {
      return true;
    }

    @Override
    public void setResult(String result) {
      this.result = result;
    }
  }
}
