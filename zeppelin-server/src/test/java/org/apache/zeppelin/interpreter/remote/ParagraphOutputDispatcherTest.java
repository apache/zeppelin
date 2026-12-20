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

package org.apache.zeppelin.interpreter.remote;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.interpreter.InterpreterResultMessage;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteManager;
import org.apache.zeppelin.notebook.repo.NotebookRepo;
import org.apache.zeppelin.user.AuthenticationInfo;

class ParagraphOutputDispatcherTest {
  @Test
  void invalidOutputSettingsIdentifyTheProperty() {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    IllegalArgumentException workerCount = assertThrows(IllegalArgumentException.class,
        () -> new ParagraphOutputDispatcher(listener, 0, 1));
    assertTrue(workerCount.getMessage().contains("zeppelin.interpreter.output.worker.count"));
    IllegalArgumentException eventsPerBatch = assertThrows(IllegalArgumentException.class,
        () -> new ParagraphOutputDispatcher(listener, 1, 0));
    assertTrue(eventsPerBatch.getMessage().contains("zeppelin.interpreter.output.events.per.batch"));
  }

  @Test
  void boundariesFlushEarlierAppendsAndKeepLaterAppendsInOrder() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener)) {
      dispatcher.appendOutput("note", "para", 0, null, "a");
      dispatcher.appendOutput("note", "para", 0, null, "b");
      verifyNoInteractions(listener);
      dispatcher.updateOutput("note", "para", 0, null, InterpreterResult.Type.TEXT, "replacement")
          .get(5, TimeUnit.SECONDS);
      dispatcher.appendOutput("note", "para", 0, null, "after");
      dispatcher.checkpointOutput("note", "para").get(5, TimeUnit.SECONDS);
      InOrder order = inOrder(listener);
      order.verify(listener).onParagraphOutputAppend("note", "para", 0, null, "ab");
      order.verify(listener).onParagraphOutputUpdated("note", "para", 0, null, InterpreterResult.Type.TEXT, "replacement");
      order.verify(listener).onParagraphOutputAppend("note", "para", 0, null, "after");
      order.verify(listener).checkpointOutput("note", "para");
      order.verifyNoMoreInteractions();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void appendInterruptDoesNotReachAnotherCallbackOrStopOutput(boolean fail) throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    doAnswer(call -> {
      Thread.currentThread().interrupt();
      if (fail) {
        throw new IllegalStateException("append failed");
      }
      return null;
    }).when(listener).onParagraphOutputAppend("note", "first", 0, null, "first");
    AtomicBoolean nextAppendInterrupted = new AtomicBoolean(true);
    doAnswer(call -> {
      nextAppendInterrupted.set(Thread.currentThread().isInterrupted());
      return null;
    }).when(listener).onParagraphOutputAppend("note", "second", 0, null, "second");

    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      dispatcher.appendOutput("note", "first", 0, null, "first");
      dispatcher.appendOutput("note", "second", 0, null, "second");
      dispatcher.updateOutput("note", "second", 0, null, InterpreterResult.Type.TEXT, "first update")
          .get(5, TimeUnit.SECONDS);
      dispatcher.updateOutput("note", "second", 0, null, InterpreterResult.Type.TEXT, "later update")
          .get(5, TimeUnit.SECONDS);
      assertFalse(nextAppendInterrupted.get());
      verify(listener).onParagraphOutputUpdated(
          "note", "second", 0, null, InterpreterResult.Type.TEXT, "later update");
    }
  }

  @Test
  void updateAllClearsInterruptBetweenCallbacksAndKeepsWorkerAlive() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    doAnswer(call -> {
      Thread.currentThread().interrupt();
      return null;
    }).when(listener).onParagraphOutputClear("note", "para", null);
    doAnswer(call -> {
      assertFalse(Thread.currentThread().isInterrupted());
      Thread.currentThread().interrupt();
      return null;
    }).when(listener).onParagraphOutputUpdated(
        anyString(), anyString(), anyInt(), isNull(), any(), anyString());

    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      dispatcher.updateAllOutput("note", "para", null, List.of(
          new InterpreterResultMessage(InterpreterResult.Type.TEXT, "first"),
          new InterpreterResultMessage(InterpreterResult.Type.TEXT, "second")))
          .get(5, TimeUnit.SECONDS);
      dispatcher.updateOutput("note", "para", 0, null, InterpreterResult.Type.TEXT, "later")
          .get(5, TimeUnit.SECONDS);
      dispatcher.updateOutput("note", "para", 0, null, InterpreterResult.Type.TEXT, "last")
          .get(5, TimeUnit.SECONDS);
      verify(listener).onParagraphOutputUpdated(
          "note", "para", 0, null, InterpreterResult.Type.TEXT, "last");
    }
  }

  @Test
  void interleavedAppendsMergeWithinEachBoundary() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener)) {
      dispatcher.appendOutput("note", "first", 0, null, "a");
      dispatcher.appendOutput("note", "second", 0, null, "b");
      dispatcher.appendOutput("note", "first", 0, null, "c");
      dispatcher.updateOutput("note", "first", 0, null, InterpreterResult.Type.TEXT, "replace")
          .get(5, TimeUnit.SECONDS);
      dispatcher.appendOutput("note", "first", 0, null, "after");
      dispatcher.checkpointOutput("note", "first").get(5, TimeUnit.SECONDS);

      InOrder order = inOrder(listener);
      order.verify(listener).onParagraphOutputAppend("note", "first", 0, null, "ac");
      order.verify(listener).onParagraphOutputAppend("note", "second", 0, null, "b");
      order.verify(listener).onParagraphOutputUpdated("note", "first", 0, null, InterpreterResult.Type.TEXT, "replace");
      order.verify(listener).onParagraphOutputAppend("note", "first", 0, null, "after");
      order.verify(listener).checkpointOutput("note", "first");
      order.verifyNoMoreInteractions();
    }
  }

  @Test
  void heavilyInterleavedParagraphsUseOneCallbackPerOutputKey() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    StringBuilder expected = new StringBuilder();
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1, 1000)) {
      for (int i = 0; i < 250; i++) {
        String token = i + ";";
        expected.append(token);
        for (int paragraph = 0; paragraph < 4; paragraph++) {
          dispatcher.appendOutput("note", "p" + paragraph, 0, null, token);
        }
      }
      dispatcher.checkpointOutput("note", "p0").get(5, TimeUnit.SECONDS);

      InOrder order = inOrder(listener);
      for (int paragraph = 0; paragraph < 4; paragraph++) {
        order.verify(listener).onParagraphOutputAppend("note", "p" + paragraph, 0, null, expected.toString());
      }
      order.verify(listener).checkpointOutput("note", "p0");
      order.verifyNoMoreInteractions();
    }
  }

  @Test
  void scheduledFlushDeliversAppendsWithoutRpcBoundaries() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch delivered = new CountDownLatch(1);
    doAnswer(call -> {
      delivered.countDown();
      return null;
    }).when(listener).onParagraphOutputAppend("note", "para", 0, null, "periodic");
    ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener)) {
      dispatcher.appendOutput("note", "para", 0, null, "periodic");
      timer.scheduleWithFixedDelay(dispatcher::flush, 0,
          AppendOutputRunner.BUFFER_TIME_MS, TimeUnit.MILLISECONDS);
      assertTrue(delivered.await(5, TimeUnit.SECONDS));
      dispatcher.checkpointOutput("note", "para").get(5, TimeUnit.SECONDS);
      verify(listener).onParagraphOutputAppend("note", "para", 0, null, "periodic");
    } finally {
      timer.shutdownNow();
    }
  }

  @Test
  void flushAndSubmissionDoNotWaitForCallbacksOrLoseAnInFlightFlushRequest() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch later = new CountDownLatch(1);
    doAnswer(call -> {
      entered.countDown();
      assertTrue(release.await(5, TimeUnit.SECONDS));
      return null;
    }).when(listener).onParagraphOutputAppend("note", "para", 0, null, "slow");
    doAnswer(call -> {
      later.countDown();
      return null;
    }).when(listener).onParagraphOutputAppend("note", "para", 0, null, "later");
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener)) {
      dispatcher.appendOutput("note", "para", 0, null, "slow");
      dispatcher.flush();
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
        dispatcher.appendOutput("note", "para", 0, null, "later");
        dispatcher.flush();
      });
      release.countDown();
      // No further tick or boundary may rescue a lost flush request.
      assertTrue(later.await(5, TimeUnit.SECONDS));
    } finally {
      release.countDown();
    }
  }

  @Test
  void boundaryFailureIsReportedAndDoesNotDiscardLaterEvents() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    doThrow(new IllegalStateException("removed")).when(listener)
        .onParagraphOutputUpdated("note", "gone", 0, null, InterpreterResult.Type.TEXT, "bad");
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener)) {
      Future<Void> failed = dispatcher.updateOutput("note", "gone", 0, null, InterpreterResult.Type.TEXT, "bad");
      ExecutionException failure = assertThrows(ExecutionException.class,
          () -> failed.get(5, TimeUnit.SECONDS));
      assertEquals("removed", failure.getCause().getMessage());
      dispatcher.appendOutput("note", "present", 0, null, "good");
      dispatcher.checkpointOutput("note", "present").get(5, TimeUnit.SECONDS);
      verify(listener).onParagraphOutputAppend("note", "present", 0, null, "good");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"update", "checkpoint"})
  void appendErrorFailsBatchBoundariesAndKeepsTheWorker(String boundary) throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    StackOverflowError error = new StackOverflowError("append failed");
    doThrow(error).when(listener).onParagraphOutputAppend("note", "para", 0, null, "bad");
    // With a single worker, the unrelated note progresses only if the worker survives.
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      dispatcher.appendOutput("note", "para", 0, null, "bad");
      Future<Void> sameBatch = "update".equals(boundary)
          ? dispatcher.updateOutput("note", "para", 0, null, InterpreterResult.Type.TEXT, "update")
          : dispatcher.checkpointOutput("note", "para");
      ExecutionException failure = assertThrows(ExecutionException.class,
          () -> sameBatch.get(5, TimeUnit.SECONDS));
      assertSame(error, failure.getCause());
      if ("checkpoint".equals(boundary)) {
        verify(listener, never()).checkpointOutput("note", "para");
      }

      dispatcher.updateOutput("other", "para", 0, null, InterpreterResult.Type.TEXT, "later")
          .get(5, TimeUnit.SECONDS);
      verify(listener).onParagraphOutputUpdated(
          "other", "para", 0, null, InterpreterResult.Type.TEXT, "later");
    }
  }

  @Test
  void appendErrorReschedulesEventsQueuedBehindTheFailedBatch() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(call -> {
      entered.countDown();
      awaitIgnoringInterrupt(release);
      return null;
    }).when(listener).onParagraphOutputAppend("blocker", "para", 0, null, "hold");
    doThrow(new StackOverflowError("append failed")).when(listener)
        .onParagraphOutputAppend("note", "para", 0, null, "bad");
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      dispatcher.appendOutput("blocker", "para", 0, null, "hold");
      dispatcher.flush();
      assertTrue(entered.await(5, TimeUnit.SECONDS));

      // The update queued behind the failed batch must run without waiting for flush().
      dispatcher.appendOutput("note", "para", 0, null, "bad");
      Future<Void> checkpoint = dispatcher.checkpointOutput("note", "para");
      Future<Void> after =
          dispatcher.updateOutput("note", "para", 0, null, InterpreterResult.Type.TEXT, "after");
      release.countDown();

      assertThrows(ExecutionException.class, () -> checkpoint.get(5, TimeUnit.SECONDS));
      after.get(5, TimeUnit.SECONDS);
      verify(listener).onParagraphOutputUpdated(
          "note", "para", 0, null, InterpreterResult.Type.TEXT, "after");
    } finally {
      release.countDown();
    }
  }

  @Test
  void largeNoteYieldsAndKeepsAllOutputAcrossWorkerBatches() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    StringBuilder received = new StringBuilder();
    AtomicInteger callbacks = new AtomicInteger();
    AtomicInteger sizeWhenSmallRan = new AtomicInteger();
    doAnswer(call -> {
      if ("large".equals(call.getArgument(0))) {
        received.append((String) call.getArgument(4));
        if (callbacks.incrementAndGet() == 1) {
          entered.countDown();
          awaitIgnoringInterrupt(release);
        }
      } else {
        sizeWhenSmallRan.set(received.length());
      }
      return null;
    }).when(listener).onParagraphOutputAppend(
        anyString(), anyString(), anyInt(), isNull(), anyString());
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1, 2)) {
      for (int i = 0; i < 5; i++) {
        dispatcher.appendOutput("large", "para", 0, null, "x");
      }
      Future<Void> largeDone = dispatcher.checkpointOutput("large", "para");
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      // Submit only after a large batch has been claimed, rather than ahead of its ready entry.
      dispatcher.appendOutput("small", "para", 0, null, "small");
      Future<Void> smallDone = dispatcher.checkpointOutput("small", "para");
      release.countDown();
      smallDone.get(5, TimeUnit.SECONDS);
      largeDone.get(5, TimeUnit.SECONDS);
      assertTrue(sizeWhenSmallRan.get() > 0);
      assertTrue(sizeWhenSmallRan.get() < 5, "Small note must run before all large output");
      InOrder order = inOrder(listener);
      order.verify(listener).onParagraphOutputAppend("small", "para", 0, null, "small");
      order.verify(listener).checkpointOutput("large", "para");
      assertEquals("x".repeat(5), received.toString());
      assertTrue(callbacks.get() < 5, "Adjacent appends must still be batched");
    } finally {
      release.countDown();
    }
  }

  @Test
  void concurrentProducersKeepOneWriterAndDeliverEveryEventOnceInProducerOrder() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    AtomicInteger active = new AtomicInteger();
    AtomicInteger maximum = new AtomicInteger();
    List<String> received = Collections.synchronizedList(new ArrayList<>());
    doAnswer(call -> {
      maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
      try {
        String output = call.getArgument(4);
        Collections.addAll(received, output.split("\n"));
      } finally {
        active.decrementAndGet();
      }
      return null;
    }).when(listener).onParagraphOutputAppend(
        anyString(), anyString(), anyInt(), isNull(), anyString());
    ExecutorService producers = Executors.newFixedThreadPool(4);
    ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener)) {
      timer.scheduleWithFixedDelay(dispatcher::flush, 0, 1, TimeUnit.MILLISECONDS);
      List<Future<?>> futures = new ArrayList<>();
      for (int producer = 0; producer < 4; producer++) {
        final int id = producer;
        futures.add(producers.submit(() -> {
          for (int i = 0; i < 1000; i++) {
            dispatcher.appendOutput("note", "para", 0, null, id + ":" + i + "\n");
            if (i % 100 == 0) {
              dispatcher.checkpointOutput("note", "para").get(5, TimeUnit.SECONDS);
            }
          }
          return null;
        }));
      }
      for (Future<?> future : futures) {
        future.get(10, TimeUnit.SECONDS);
      }
      dispatcher.checkpointOutput("note", "para").get(5, TimeUnit.SECONDS);
      assertEquals(1, maximum.get());
      assertEquals(4000, received.size());
      assertEquals(4000, new HashSet<>(received).size());
      int[] next = new int[4];
      for (String token : received) {
        String[] parts = token.split(":");
        int producer = Integer.parseInt(parts[0]);
        assertEquals(next[producer]++, Integer.parseInt(parts[1]));
      }
    } finally {
      timer.shutdownNow();
      producers.shutdownNow();
    }
  }

  @Test
  void blockedCheckpointsDoNotOccupyOutputWorkersOrReleaseTheirNotes() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch entered = new CountDownLatch(2);
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch unrelatedOutput = new CountDownLatch(1);
    CountDownLatch laterOutput = new CountDownLatch(1);
    AtomicReference<Future<Void>> firstCheckpoint = new AtomicReference<>();
    AtomicBoolean appendOverlappedCheckpoint = new AtomicBoolean();
    Set<String> checkpointThreadNames = ConcurrentHashMap.newKeySet();
    AtomicReference<String> outputThreadName = new AtomicReference<>();

    doAnswer(call -> {
      checkpointThreadNames.add(Thread.currentThread().getName());
      entered.countDown();
      awaitIgnoringInterrupt(release);
      return null;
    }).when(listener).checkpointOutput(anyString(), anyString());

    doAnswer(call -> {
      outputThreadName.set(Thread.currentThread().getName());
      unrelatedOutput.countDown();
      return null;
    }).when(listener).onParagraphOutputAppend("C", "para", 0, null, "unrelated");
    doAnswer(call -> {
      appendOverlappedCheckpoint.set(!firstCheckpoint.get().isDone());
      laterOutput.countDown();
      return null;
    }).when(listener).onParagraphOutputAppend("A", "para", 0, null, "later");

    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 2)) {
      Future<Void> first = dispatcher.checkpointOutput("A", "para");
      firstCheckpoint.set(first);
      Future<Void> second = dispatcher.checkpointOutput("B", "para");
      assertTrue(entered.await(5, TimeUnit.SECONDS));

      dispatcher.appendOutput("A", "para", 0, null, "later");
      dispatcher.appendOutput("C", "para", 0, null, "unrelated");
      Future<Void> third = dispatcher.checkpointOutput("C", "para");
      dispatcher.flush();

      assertTrue(unrelatedOutput.await(5, TimeUnit.SECONDS));
      assertEquals(2, checkpointThreadNames.size());
      assertTrue(checkpointThreadNames.stream()
          .allMatch(name -> name.matches("zeppelin-output-checkpoint-[0-9]+")));
      assertTrue(outputThreadName.get().matches("zeppelin-output-worker-[0-9]+"));
      assertEquals(1, laterOutput.getCount());
      assertFalse(first.isDone());
      assertFalse(second.isDone());
      assertFalse(third.isDone());
      verify(listener, never()).checkpointOutput("C", "para");

      release.countDown();
      first.get(5, TimeUnit.SECONDS);
      second.get(5, TimeUnit.SECONDS);
      third.get(5, TimeUnit.SECONDS);
      assertTrue(laterOutput.await(5, TimeUnit.SECONDS));

      assertFalse(appendOverlappedCheckpoint.get(), "Append must wait for checkpoint release");
      verify(listener).checkpointOutput("A", "para");
      verify(listener).checkpointOutput("B", "para");

      InOrder order = inOrder(listener);
      order.verify(listener).checkpointOutput("A", "para");
      order.verify(listener).onParagraphOutputAppend("A", "para", 0, null, "later");
    } finally {
      release.countDown();
    }
  }

  @Test
  void noteManagerSaveLockDoesNotOccupyOutputWorkers() throws Exception {
    NotebookRepo repo = mock(NotebookRepo.class);
    when(repo.list(any())).thenReturn(Collections.emptyMap());
    NoteManager manager = new NoteManager(repo, ZeppelinConfiguration.load());
    Note firstNote = new Note();
    firstNote.setId("A");
    firstNote.setPath("/A");
    Note secondNote = new Note();
    secondNote.setId("B");
    secondNote.setPath("/B");
    Note unrelatedNote = new Note();
    unrelatedNote.setId("C");
    unrelatedNote.setPath("/C");
    manager.saveNote(unrelatedNote);
    CountDownLatch saveStarted = new CountDownLatch(1);
    CountDownLatch releaseSave = new CountDownLatch(1);
    AtomicReference<Thread> savingThread = new AtomicReference<>();
    doAnswer(call -> {
      if (call.getArgument(0) == firstNote) {
        savingThread.set(Thread.currentThread());
        saveStarted.countDown();
        awaitIgnoringInterrupt(releaseSave);
      }
      return null;
    }).when(repo).save(any(), any());

    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    doAnswer(call -> {
      manager.saveNote(firstNote);
      return null;
    }).when(listener).checkpointOutput("A", "para");
    CountDownLatch secondStarted = new CountDownLatch(1);
    AtomicReference<Thread> secondThread = new AtomicReference<>();
    doAnswer(call -> {
      secondThread.set(Thread.currentThread());
      secondStarted.countDown();
      manager.saveNote(secondNote);
      return null;
    }).when(listener).checkpointOutput("B", "para");
    CountDownLatch unrelatedOutput = new CountDownLatch(1);
    doAnswer(call -> {
      manager.processNote("C", note -> {
        unrelatedOutput.countDown();
        return null;
      });
      return null;
    }).when(listener).onParagraphOutputAppend("C", "para", 0, null, "output");

    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 2)) {
      Future<Void> first = dispatcher.checkpointOutput("A", "para");
      assertTrue(saveStarted.await(5, TimeUnit.SECONDS));
      Future<Void> second = dispatcher.checkpointOutput("B", "para");
      assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
      await().atMost(Duration.ofSeconds(5)).until(() ->
          secondThread.get().getState() == Thread.State.BLOCKED
              && ManagementFactory.getThreadMXBean().getThreadInfo(secondThread.get().getId())
                  .getLockOwnerId() == savingThread.get().getId());
      dispatcher.appendOutput("C", "para", 0, null, "output");
      dispatcher.flush();
      assertTrue(unrelatedOutput.await(5, TimeUnit.SECONDS));
      assertFalse(first.isDone());
      assertFalse(second.isDone());
      releaseSave.countDown();
      first.get(5, TimeUnit.SECONDS);
      second.get(5, TimeUnit.SECONDS);
      verify(repo).save(firstNote, AuthenticationInfo.ANONYMOUS);
      verify(repo).save(secondNote, AuthenticationInfo.ANONYMOUS);
    } finally {
      releaseSave.countDown();
    }
  }

  @Test
  void failedCheckpointReleasesItsNoteForLaterOutput() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    doThrow(new IllegalStateException("save failed")).when(listener)
        .checkpointOutput("note", "para");
    CountDownLatch delivered = new CountDownLatch(1);
    doAnswer(call -> {
      delivered.countDown();
      return null;
    }).when(listener).onParagraphOutputAppend("note", "para", 0, null, "after");
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      Future<Void> checkpoint = dispatcher.checkpointOutput("note", "para");
      dispatcher.appendOutput("note", "para", 0, null, "after");
      ExecutionException failure = assertThrows(ExecutionException.class,
          () -> checkpoint.get(5, TimeUnit.SECONDS));
      assertEquals("save failed", failure.getCause().getMessage());
      assertTrue(delivered.await(5, TimeUnit.SECONDS));
      InOrder order = inOrder(listener);
      order.verify(listener).checkpointOutput("note", "para");
      order.verify(listener).onParagraphOutputAppend("note", "para", 0, null, "after");
    }
  }

  @Test
  void checkpointStopsBatchBeforeLaterAppend() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch later = new CountDownLatch(1);
    doAnswer(call -> {
      entered.countDown();
      awaitIgnoringInterrupt(release);
      return null;
    }).when(listener).onParagraphOutputAppend("blocker", "para", 0, null, "busy");
    doAnswer(call -> {
      later.countDown();
      return null;
    }).when(listener).onParagraphOutputAppend("note", "para", 0, null, "after");
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      dispatcher.appendOutput("blocker", "para", 0, null, "busy");
      dispatcher.flush();
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      dispatcher.appendOutput("note", "para", 0, null, "before");
      Future<Void> checkpoint = dispatcher.checkpointOutput("note", "para");
      dispatcher.appendOutput("note", "para", 0, null, "after");
      dispatcher.flush();
      release.countDown();
      checkpoint.get(5, TimeUnit.SECONDS);
      assertTrue(later.await(5, TimeUnit.SECONDS));
      InOrder order = inOrder(listener);
      order.verify(listener).onParagraphOutputAppend("note", "para", 0, null, "before");
      order.verify(listener).checkpointOutput("note", "para");
      order.verify(listener).onParagraphOutputAppend("note", "para", 0, null, "after");
    } finally {
      release.countDown();
    }
  }

  @Test
  void idleQueuesAreReclaimedAndTheSameNoteCanDeliverAgain() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener)) {
      for (int i = 0; i < 200; i++) {
        dispatcher.appendOutput("note" + i, "para", 0, null, "data");
        dispatcher.checkpointOutput("note" + i, "para").get(5, TimeUnit.SECONDS);
      }
      await().atMost(Duration.ofSeconds(5)).until(() -> dispatcher.pendingNoteCount() == 0);
      dispatcher.appendOutput("note0", "para", 0, null, "again");
      dispatcher.checkpointOutput("note0", "para").get(5, TimeUnit.SECONDS);
      verify(listener).onParagraphOutputAppend("note0", "para", 0, null, "data");
      verify(listener).onParagraphOutputAppend("note0", "para", 0, null, "again");
      await().atMost(Duration.ofSeconds(5)).until(() -> dispatcher.pendingNoteCount() == 0);
    }
  }

  @Test
  void closeCancelsABoundaryAlreadyDrainedBehindABlockedAppend() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicReference<Thread> callbackThread = new AtomicReference<>();
    doAnswer(call -> {
      callbackThread.set(Thread.currentThread());
      entered.countDown();
      try {
        release.await(5, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return null;
    }).when(listener).onParagraphOutputAppend("note", "para", 0, null, "blocked");
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      dispatcher.appendOutput("note", "para", 0, null, "blocked");
      Future<Void> boundary = dispatcher.checkpointOutput("note", "para");
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      dispatcher.close();
      assertStopped(boundary);
      release.countDown();
      callbackThread.get().join(5000);
      assertFalse(callbackThread.get().isAlive());
      verify(listener, never()).checkpointOutput("note", "para");
    } finally {
      release.countDown();
    }
  }

  @Test
  void closeFailsQueuedAndInFlightBoundariesAndRejectsNewEvents() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(call -> {
      entered.countDown();
      try {
        release.await(5, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return null;
    }).when(listener).checkpointOutput("A", "para");
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      Future<Void> inFlight = dispatcher.checkpointOutput("A", "para");
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      Future<Void> queued = dispatcher.checkpointOutput("B", "para");
      dispatcher.close();
      assertStopped(inFlight);
      assertStopped(queued);
      assertEquals(0, dispatcher.pendingNoteCount());
      assertThrows(IllegalStateException.class, () ->
          dispatcher.appendOutput("A", "para", 0, null, "late"));
      assertThrows(IllegalStateException.class, () -> dispatcher.checkpointOutput("A", "para"));
      verify(listener, never()).checkpointOutput("B", "para");
    } finally {
      release.countDown();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void shutdownStopsLaterAppendGroupsEvenWhenActiveCallbackIgnoresInterrupt(boolean withBoundary)
      throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicReference<Thread> worker = new AtomicReference<>();
    doAnswer(call -> {
      worker.set(Thread.currentThread());
      entered.countDown();
      awaitIgnoringInterrupt(release);
      return null;
    }).when(listener).onParagraphOutputAppend("note", "first", 0, null, "a");
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      dispatcher.appendOutput("note", "first", 0, null, "a");
      dispatcher.appendOutput("note", "second", 0, null, "b");
      Future<Void> boundary = null;
      if (withBoundary) {
        boundary = dispatcher.checkpointOutput("note", "para");
      } else {
        dispatcher.flush();
      }
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      dispatcher.close();
      if (boundary != null) {
        assertStopped(boundary);
      }
      release.countDown();
      worker.get().join(5000);
      assertFalse(worker.get().isAlive());
      verify(listener).onParagraphOutputAppend("note", "first", 0, null, "a");
      verify(listener, never()).onParagraphOutputAppend("note", "second", 0, null, "b");
      verify(listener, never()).checkpointOutput("note", "para");
    } finally {
      release.countDown();
    }
  }

  @Test
  void closeReleasesAllBoundaryWaitersWithoutWaitingForAnActiveCallback() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch interrupted = new CountDownLatch(1);
    AtomicReference<Thread> worker = new AtomicReference<>();
    doAnswer(call -> {
      worker.set(Thread.currentThread());
      entered.countDown();
      try {
        release.await();
      } catch (InterruptedException e) {
        interrupted.countDown();
        awaitIgnoringInterrupt(release);
      }
      return null;
    }).when(listener).checkpointOutput("note", "running");
    ExecutorService callers = Executors.newFixedThreadPool(4);
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      List<Future<Void>> boundaries = new ArrayList<>();
      boundaries.add(dispatcher.checkpointOutput("note", "running"));
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      for (int i = 0; i < 20; i++) {
        boundaries.add(dispatcher.checkpointOutput("note", "queued" + i));
        boundaries.add(dispatcher.checkpointOutput("other", "queued" + i));
      }
      CountDownLatch waiting = new CountDownLatch(4);
      List<Future<?>> waiters = new ArrayList<>();
      for (int i = 0; i < 4; i++) {
        Future<Void> boundary = boundaries.get(i);
        waiters.add(callers.submit(() -> {
          waiting.countDown();
          assertStopped(boundary);
        }));
      }
      assertTrue(waiting.await(5, TimeUnit.SECONDS));
      assertTimeoutPreemptively(Duration.ofSeconds(1), dispatcher::close);
      assertTrue(interrupted.await(5, TimeUnit.SECONDS));
      for (Future<Void> boundary : boundaries) {
        assertStopped(boundary);
      }
      for (Future<?> waiter : waiters) {
        waiter.get(5, TimeUnit.SECONDS);
      }
      assertEquals(1, release.getCount(), "Callback must still be blocked after waiters exit");
      assertThrows(IllegalStateException.class,
          () -> dispatcher.appendOutput("other", "para", 0, null, "late"));
      verify(listener, never()).checkpointOutput("note", "queued0");
      verify(listener, never()).checkpointOutput("other", "queued0");
      release.countDown();
      worker.get().join(5000);
      assertFalse(worker.get().isAlive(), "Shutdown must survive a callback clearing interruption");
    } finally {
      release.countDown();
      callers.shutdownNow();
    }
  }

  @Test
  void acceptedBoundaryCannotBeCancelledOrSkipped() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(call -> {
      entered.countDown();
      awaitIgnoringInterrupt(release);
      return null;
    }).when(listener).onParagraphOutputAppend("note", "para", 0, null, "before");
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      dispatcher.appendOutput("note", "para", 0, null, "before");
      Future<Void> boundary = dispatcher.checkpointOutput("note", "para");
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertFalse(boundary.cancel(true));
      assertFalse(boundary.isCancelled());
      release.countDown();
      boundary.get(5, TimeUnit.SECONDS);
      verify(listener).checkpointOutput("note", "para");
    } finally {
      release.countDown();
    }
  }

  @Test
  void queuedUpdateAllUsesASnapshotOfItsReplacementList() throws Exception {
    RemoteInterpreterProcessListener listener = mock(RemoteInterpreterProcessListener.class);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(call -> {
      entered.countDown();
      assertTrue(release.await(5, TimeUnit.SECONDS));
      return null;
    }).when(listener).onParagraphOutputAppend("note", "para", 0, null, "old");
    try (ParagraphOutputDispatcher dispatcher = new ParagraphOutputDispatcher(listener, 1)) {
      dispatcher.appendOutput("note", "para", 0, null, "old");
      dispatcher.flush();
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      List<InterpreterResultMessage> replacements = new ArrayList<>();
      replacements.add(new InterpreterResultMessage(InterpreterResult.Type.TEXT, "new"));
      Future<Void> updated = dispatcher.updateAllOutput("note", "para", null, replacements);
      replacements.clear();
      release.countDown();
      updated.get(5, TimeUnit.SECONDS);
      InOrder order = inOrder(listener);
      order.verify(listener).onParagraphOutputAppend("note", "para", 0, null, "old");
      order.verify(listener).onParagraphOutputClear("note", "para", null);
      order.verify(listener).onParagraphOutputUpdated("note", "para", 0, null, InterpreterResult.Type.TEXT, "new");
      order.verifyNoMoreInteractions();
    } finally {
      release.countDown();
    }
  }

  private void assertStopped(Future<Void> completion) {
    ExecutionException failure = assertThrows(ExecutionException.class,
        () -> completion.get(5, TimeUnit.SECONDS));
    assertTrue(failure.getCause() instanceof IllegalStateException);
  }

  private void awaitIgnoringInterrupt(CountDownLatch release) {
    boolean interrupted = false;
    try {
      while (true) {
        try {
          release.await();
          return;
        } catch (InterruptedException e) {
          interrupted = true;
        }
      }
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
