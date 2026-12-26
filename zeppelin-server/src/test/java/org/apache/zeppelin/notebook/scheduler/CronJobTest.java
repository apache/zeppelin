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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.Notebook;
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

  private static JobExecutionContext mockContext(Note note, Map<String, Object> config)
      throws IOException {
    Notebook notebook = mock(Notebook.class);
    when(note.getConfig()).thenReturn(config);
    when(notebook.processNote(eq("note-id"), any())).thenAnswer(invocation ->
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
}
