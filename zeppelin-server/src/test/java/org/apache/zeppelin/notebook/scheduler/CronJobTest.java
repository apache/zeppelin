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

package org.apache.zeppelin.notebook.scheduler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars;
import org.apache.zeppelin.interpreter.InterpreterFactory;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.notebook.GsonNoteParser;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteInfo;
import org.apache.zeppelin.notebook.NoteManager;
import org.apache.zeppelin.notebook.NoteParser;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.repo.NotebookRepoSync;
import org.apache.zeppelin.service.NotebookService;
import org.apache.zeppelin.service.ServiceCallback;
import org.apache.zeppelin.service.ServiceContext;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.apache.zeppelin.user.Credentials;
import org.junit.jupiter.api.Test;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;

class CronJobTest {

  @Test
  void skipsNoteWithoutCronExpression() throws Exception {
    Note note = mock(Note.class);
    JobExecutionContext context = mockContext(note, new HashMap<>());

    new CronJob().execute(context);

    verify(note, never()).runAll(any(), eq(true), eq(true), anyMap());
    verify(context).setResult("failed");
  }

  @Test
  void runsNoteWithCronExpression() throws Exception {
    Map<String, Object> config = new HashMap<>();
    config.put("cron", "0 0/5 * * * ?");
    Note note = mock(Note.class);
    JobExecutionContext context = mockContext(note, config);

    new CronJob().execute(context);

    verify(note).runAll(any(), eq(true), eq(true), anyMap());
    verify(context).setResult("succeeded");
  }

  @Test
  void dispatchedJobWaitsForRevisionRestoreBeforeRunning() throws Exception {
    ZeppelinConfiguration zConf = ZeppelinConfiguration.load();
    zConf.setProperty(ConfVars.ZEPPELIN_NOTE_CACHE_THRESHOLD.getVarName(), "1");
    NoteParser noteParser = new GsonNoteParser(zConf);
    AtomicInteger runCount = new AtomicInteger();
    Note scheduledNote = new Note(
        "/scheduled/note", "test", null, null, null, null, null, zConf, noteParser);
    scheduledNote.getConfig().put("cron", "0 0/5 * * * ?");
    Note restoredNote = new Note(
        scheduledNote.getPath(), "test", null, null, null, null, null, zConf, noteParser);
    restoredNote.setId(scheduledNote.getId());
    NotebookRepoSync repo = mock(NotebookRepoSync.class);
    Map<String, Note> repositoryNotes = new ConcurrentHashMap<>();
    repositoryNotes.put(scheduledNote.getId(), scheduledNote);
    AtomicInteger repositoryReads = new AtomicInteger();
    CountDownLatch restoreReadingRevision = new CountDownLatch(1);
    CountDownLatch allowRevisionRead = new CountDownLatch(1);
    when(repo.list(any())).thenReturn(Map.of(
        scheduledNote.getId(), new NoteInfo(scheduledNote)));
    when(repo.get(eq(scheduledNote.getId()), eq(scheduledNote.getPath()), any()))
        .thenAnswer(invocation -> {
          repositoryReads.incrementAndGet();
          return copyNote(
              repositoryNotes.get(scheduledNote.getId()), zConf, noteParser, runCount);
        });
    when(repo.isRevisionSupportedInDefaultRepo()).thenReturn(true);
    when(repo.get(
        scheduledNote.getId(),
        scheduledNote.getPath(),
        "revision-id",
        AuthenticationInfo.ANONYMOUS)).thenAnswer(invocation -> {
          restoreReadingRevision.countDown();
          try {
            if (!allowRevisionRead.await(10, TimeUnit.SECONDS)) {
              throw new IOException("Timed out while reading the revision");
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while reading the revision", e);
          }
          return restoredNote;
        });
    doAnswer(invocation -> {
      Note savedNote = invocation.getArgument(0);
      repositoryNotes.put(savedNote.getId(), savedNote);
      return null;
    }).when(repo).save(any(), any());
    NoteManager noteManager = new NoteManager(repo, zConf);

    AuthorizationService authorizationService = mock(AuthorizationService.class);
    when(authorizationService.isWriter(eq(scheduledNote.getId()), any())).thenReturn(true);
    Notebook notebook = new Notebook(
        zConf,
        authorizationService,
        repo,
        noteManager,
        mock(InterpreterFactory.class),
        mock(InterpreterSettingManager.class),
        new Credentials(),
        null);
    SchedulerService schedulerService = mock(SchedulerService.class);
    when(schedulerService.refreshCron(scheduledNote.getId())).thenReturn(true);
    NotebookService service = new NotebookService(
        notebook, authorizationService, zConf, schedulerService);
    ServiceContext serviceContext = new ServiceContext(
        AuthenticationInfo.ANONYMOUS, Set.of("anonymous"));
    ServiceCallback<Note> callback = mock(ServiceCallback.class);
    JobExecutionContext context = mockContext(notebook, scheduledNote.getId());
    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch cronStarted = new CountDownLatch(1);
    AtomicReference<Thread> cronThread = new AtomicReference<>();
    Note evictionNote = new Note(
        "/other", "test", null, null, null, null, null, zConf, noteParser);

    noteManager.saveNote(evictionNote);
    evictionNote.getLock().readLock().lock();
    try {
      Future<?> restore = pool.submit(() -> {
        service.setNoteRevision(
            scheduledNote.getId(), "revision-id", serviceContext, callback);
        return null;
      });
      assertTrue(restoreReadingRevision.await(10, TimeUnit.SECONDS));

      Future<?> dispatched = pool.submit(() -> {
        cronThread.set(Thread.currentThread());
        cronStarted.countDown();
        new CronJob().execute(context);
      });
      assertTrue(cronStarted.await(10, TimeUnit.SECONDS));
      awaitBlocked(cronThread.get());

      allowRevisionRead.countDown();

      restore.get(10, TimeUnit.SECONDS);
      dispatched.get(10, TimeUnit.SECONDS);
      assertEquals(3, repositoryReads.get(),
          "the dispatched job must reload the restored note after cache eviction");
      assertEquals(0, runCount.get());
      verify(context).setResult("failed");
      verify(callback).onSuccess(eq(restoredNote), eq(serviceContext));
    } finally {
      allowRevisionRead.countDown();
      if (evictionNote.getLock().getReadHoldCount() > 0) {
        evictionNote.getLock().readLock().unlock();
      }
      pool.shutdownNow();
    }
  }

  private static JobExecutionContext mockContext(Note note, Map<String, Object> config)
      throws IOException {
    Notebook notebook = mock(Notebook.class);
    when(note.getConfig()).thenReturn(config);
    when(notebook.processNoteForScheduledExecution(eq("note-id"), any())).thenAnswer(invocation ->
        invocation.getArgument(1, Notebook.NoteProcessor.class).process(note));
    JobDataMap jobDataMap = new JobDataMap();
    jobDataMap.put("noteId", "note-id");
    jobDataMap.put("notebook", notebook);
    JobDetail jobDetail = mock(JobDetail.class);
    when(jobDetail.getJobDataMap()).thenReturn(jobDataMap);
    JobExecutionContext context = mock(JobExecutionContext.class);
    when(context.getJobDetail()).thenReturn(jobDetail);
    return context;
  }

  private static JobExecutionContext mockContext(Notebook notebook, String noteId) {
    JobDataMap jobDataMap = new JobDataMap();
    jobDataMap.put("noteId", noteId);
    jobDataMap.put("notebook", notebook);
    JobDetail jobDetail = mock(JobDetail.class);
    when(jobDetail.getJobDataMap()).thenReturn(jobDataMap);
    JobExecutionContext context = mock(JobExecutionContext.class);
    when(context.getJobDetail()).thenReturn(jobDetail);
    return context;
  }

  private static Note copyNote(
      Note source,
      ZeppelinConfiguration zConf,
      NoteParser noteParser,
      AtomicInteger runCount) {
    if (source == null) {
      return null;
    }
    CountingNote copy = new CountingNote(source.getPath(), zConf, noteParser, runCount);
    copy.setId(source.getId());
    copy.getConfig().clear();
    copy.getConfig().putAll(source.getConfig());
    return copy;
  }

  private static void awaitBlocked(Thread thread) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      Thread.State state = thread.getState();
      if (state == Thread.State.WAITING || state == Thread.State.BLOCKED) {
        return;
      }
      if (state == Thread.State.TERMINATED) {
        throw new AssertionError("CronJob completed before revision restore was released");
      }
      Thread.sleep(10);
    }
    throw new AssertionError("CronJob did not block on revision restore");
  }

  private static final class CountingNote extends Note {
    private final AtomicInteger runCount;

    private CountingNote(
        String path,
        ZeppelinConfiguration zConf,
        NoteParser noteParser,
        AtomicInteger runCount) {
      super(path, "test", null, null, null, null, null, zConf, noteParser);
      this.runCount = runCount;
    }

    @Override
    public void runAll(
        AuthenticationInfo authInfo,
        boolean blocking,
        boolean isolated,
        Map<String, Object> params) {
      runCount.incrementAndGet();
    }
  }
}
