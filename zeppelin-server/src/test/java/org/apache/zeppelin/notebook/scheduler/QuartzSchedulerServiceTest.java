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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;

import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.ListenerManager;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;

class QuartzSchedulerServiceTest {

  @Test
  void refreshCronSucceedsWhenNoScheduleIsNeeded() throws Exception {
    Scheduler scheduler = mockScheduler();
    when(scheduler.deleteJob(any(JobKey.class))).thenReturn(false);
    Notebook notebook = mock(Notebook.class);
    Note note = mock(Note.class);
    when(note.getConfig()).thenReturn(new HashMap<>());
    when(note.isCronSupported(any())).thenReturn(true);
    when(notebook.processNote(eq("note-id"), any())).thenAnswer(invocation ->
        invocation.getArgument(1, Notebook.NoteProcessor.class).process(note));
    QuartzSchedulerService service = new QuartzSchedulerService(
        mock(ZeppelinConfiguration.class), notebook, scheduler);

    assertTrue(service.refreshCron("note-id"));

    verify(scheduler).deleteJob(new JobKey("note-id", "note"));
    verify(scheduler, never()).scheduleJob(any(JobDetail.class), any(Trigger.class));
  }

  @Test
  void refreshCronReportsJobDeletionFailure() throws Exception {
    Scheduler scheduler = mockScheduler();
    when(scheduler.deleteJob(any(JobKey.class)))
        .thenThrow(new SchedulerException("delete failed"));
    Notebook notebook = mock(Notebook.class);
    QuartzSchedulerService service = new QuartzSchedulerService(
        mock(ZeppelinConfiguration.class), notebook, scheduler);

    assertFalse(service.refreshCron("note-id"));

    verify(notebook, never()).processNote(eq("note-id"), any());
  }

  @Test
  void noSchedulerRefreshIsSuccessfulNoOp() {
    assertTrue(new NoSchedulerService().refreshCron("note-id"));
  }

  private Scheduler mockScheduler() throws SchedulerException {
    Scheduler scheduler = mock(Scheduler.class);
    when(scheduler.getListenerManager()).thenReturn(mock(ListenerManager.class));
    return scheduler;
  }
}
