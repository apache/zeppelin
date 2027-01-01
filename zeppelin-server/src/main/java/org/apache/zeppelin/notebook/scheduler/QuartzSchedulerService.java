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

import java.io.IOException;
import java.util.Map;
import jakarta.inject.Inject;

import org.apache.commons.lang3.StringUtils;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.notebook.Notebook;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.TriggerBuilder;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.impl.matchers.GroupMatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class QuartzSchedulerService implements SchedulerService {
  private static final Logger LOGGER = LoggerFactory.getLogger(QuartzSchedulerService.class);

  private final ZeppelinConfiguration zConf;
  private final Notebook notebook;
  private final Scheduler scheduler;

  @Inject
  public QuartzSchedulerService(ZeppelinConfiguration zConf, Notebook notebook)
      throws SchedulerException {
    this(zConf, notebook, new StdSchedulerFactory().getScheduler());
  }

  QuartzSchedulerService(ZeppelinConfiguration zConf, Notebook notebook, Scheduler scheduler)
      throws SchedulerException {
    this.zConf = zConf;
    this.notebook = notebook;
    this.scheduler = scheduler;
    this.scheduler.getListenerManager().addJobListener(new MetricCronJobListener());
    this.scheduler.getListenerManager().addTriggerListener(new ZeppelinCronJobTriggerListerner());
    this.scheduler.start();
    // Start Init
    notebook.addInitConsumer(this::refreshCron);
  }

  @Override
  public boolean refreshCron(String noteId) {
    if (!removeCron(noteId)) {
      return false;
    }
    try {
      return notebook.processNote(noteId,
        note -> {
          if (note == null) {
            LOGGER.warn("Skip refresh cron of note: {} because there's no such note", noteId);
            return true;
          }
          if (note.isTrash()) {
            LOGGER.warn("Skip refresh cron of note: {} because it is in trash", noteId);
            return true;
          }
          Map<String, Object> config = note.getConfig();
          if (config == null) {
            LOGGER.warn("Skip refresh cron of note: {} because its config is empty.", noteId);
            return true;
          }
          if (!note.isCronSupported(zConf)) {
            LOGGER.warn("Skip refresh cron of note {} because its cron is not enabled.", noteId);
            return true;
          }
          String cronExpr = (String) note.getConfig().get("cron");
          if (StringUtils.isBlank(cronExpr)) {
            LOGGER.warn("Skip refresh cron of note: {} because its cron expression is empty.", noteId);
            return true;
          }
          JobDataMap jobDataMap = new JobDataMap();
          jobDataMap.put("notebook", notebook);
          jobDataMap.put("noteId", noteId);
          JobDetail newJob =
              JobBuilder.newJob(CronJob.class)
                  .withIdentity(noteId, "note")
                  .setJobData(jobDataMap)
                  .build();
          Map<String, Object> info = note.getInfo();
          info.put("cron", null);
          CronTrigger trigger = null;
          try {
            trigger =
                TriggerBuilder.newTrigger()
                    .withIdentity("trigger_" + noteId, "note")
                    .withSchedule(CronScheduleBuilder.cronSchedule(cronExpr))
                    .forJob(noteId, "note")
                    .build();
          } catch (Exception e) {
            LOGGER.error("Fail to create cron trigger for note: {}", noteId, e);
            info.put("cron", e.getMessage());
            return false;
          }

          try {
            LOGGER.info("Trigger cron for note: {}, with cron expression: {}",  noteId, cronExpr);
            scheduler.scheduleJob(newJob, trigger);
            return true;
          } catch (SchedulerException e) {
            LOGGER.error("Fail to schedule cron job for note: {}", noteId, e);
            info.put("cron", "Scheduler Exception");
            return false;
          }
        });
    } catch (IOException e) {
      LOGGER.error("Fail to schedule cron job for note: {}", noteId, e);
      return false;
    }
  }

  @Override
  public int getJobsSize() {
    try {
      return scheduler.getJobKeys(GroupMatcher.anyGroup()).size();
    } catch (SchedulerException e) {
      LOGGER.error("Error while getting jobKeys", e);
      return 0;
    }
  }

  private boolean removeCron(String id) {
    try {
      scheduler.deleteJob(new JobKey(id, "note"));
      return true;
    } catch (SchedulerException e) {
      LOGGER.error("Can't remove Quartz job {}", id, e);
      return false;
    }
  }
}
