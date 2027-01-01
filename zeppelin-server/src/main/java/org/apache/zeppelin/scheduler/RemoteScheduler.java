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

import org.apache.commons.lang3.StringUtils;
import org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreter;
import org.apache.zeppelin.scheduler.Job.Status;
import org.apache.zeppelin.util.ExecutorUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dispatches jobs in submission order. Once the remote interpreter reports a job as running
 * or the local worker finishes, the next job can be submitted. The remote interpreter's
 * scheduler determines whether jobs run concurrently.
 */
public class RemoteScheduler extends AbstractScheduler {
  private static final Logger LOGGER = LoggerFactory.getLogger(RemoteScheduler.class);

  private static final String PARAGRAPH_POOL_SIZE_KEY =
      ConfVars.ZEPPELIN_INTERPRETER_CONNECTION_POOL_SIZE.getVarName();
  private static final int DEFAULT_PARAGRAPH_POOL_SIZE =
      ConfVars.ZEPPELIN_INTERPRETER_CONNECTION_POOL_SIZE.getIntValue();

  private final RemoteInterpreter remoteInterpreter;
  private final ExecutorService executor;

  public RemoteScheduler(String name,
                         RemoteInterpreter remoteInterpreter) {
    super(name);
    this.remoteInterpreter = remoteInterpreter;
    this.executor = Executors.newFixedThreadPool(
        resolveParagraphPoolSize(remoteInterpreter), new NamedThreadFactory("FIFO-" + name));
  }

  private static int resolveParagraphPoolSize(RemoteInterpreter remoteInterpreter) {
    String value = remoteInterpreter.getProperty(PARAGRAPH_POOL_SIZE_KEY);
    if (StringUtils.isBlank(value)) {
      return DEFAULT_PARAGRAPH_POOL_SIZE;
    }
    try {
      int parsed = Integer.parseInt(value.trim());
      return parsed > 0 ? parsed : DEFAULT_PARAGRAPH_POOL_SIZE;
    } catch (NumberFormatException e) {
      LOGGER.warn("Invalid {} value: {}, falling back to default {}",
          PARAGRAPH_POOL_SIZE_KEY, value, DEFAULT_PARAGRAPH_POOL_SIZE);
      return DEFAULT_PARAGRAPH_POOL_SIZE;
    }
  }

  @Override
  public void runJobInScheduler(Job<?> job) {
    JobRunner jobRunner = new JobRunner(job);
    executor.execute(jobRunner);
    try {
      jobRunner.submitted.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Polls until the job starts or finishes. The worker supplies the final status because
   * a remote terminal status can belong to a previous run of the same paragraph.
   */
  private class JobStatusPoller extends Thread {
    private final Logger LOGGER = LoggerFactory.getLogger(JobRunner.class);
    private final long checkIntervalMsec;
    private final AtomicBoolean terminate;
    private final JobListener listener;
    private final Job<?> job;
    private volatile Status lastStatus;

    public JobStatusPoller(Job<?> job,
                           JobListener listener,
                           long checkIntervalMsec) {
      setName("JobStatusPoller-" + job.getId());
      this.checkIntervalMsec = checkIntervalMsec;
      this.job = job;
      this.listener = listener;
      this.terminate = new AtomicBoolean(false);
    }

    @Override
    public void run() {
      while (!terminate.get() && !Thread.currentThread().isInterrupted()) {
        Status newStatus = getStatus();
        if (newStatus == Status.RUNNING ||
                newStatus == Status.FINISHED ||
                newStatus == Status.ERROR ||
                newStatus == Status.ABORT) {
          terminate.set(true);
        } else {
          synchronized (terminate) {
            try {
              terminate.wait(checkIntervalMsec);
            } catch (InterruptedException e) {
              LOGGER.error("Exception in RemoteScheduler while run this.wait", e);
              Thread.currentThread().interrupt();
            }
          }
        }
      }
      terminate.set(true);
    }

    public void shutdown() {
      synchronized (terminate) {
        terminate.set(true);
        terminate.notifyAll();
      }
    }

    public Status getStatus() {
      if (!remoteInterpreter.isOpened()) {
        if (lastStatus != null) {
          return lastStatus;
        } else {
          return job.getStatus();
        }
      }
      Status status = Status.valueOf(remoteInterpreter.getStatus(job.getId()));
      if (status == Status.UNKNOWN) {
        // The remote scheduler may not have received the job yet or may have removed it.
        return job.getStatus();
      }
      listener.onStatusChange(job, lastStatus, status);
      lastStatus = status;
      return status;
    }
  }

  private class JobRunner implements Runnable, JobListener {
    private final Job<?> job;
    private final CountDownLatch submitted = new CountDownLatch(1);

    JobRunner(Job<?> job) {
      this.job = job;
    }

    @Override
    public void run() {
      JobStatusPoller jobStatusPoller = new JobStatusPoller(job, this, 100);
      jobStatusPoller.start();
      try {
        runJob(job);
      } finally {
        // A fast job may finish before the poller observes RUNNING.
        submitted.countDown();
        jobStatusPoller.shutdown();
      }
      try {
        jobStatusPoller.join();
      } catch (InterruptedException e) {
        LOGGER.error("JobStatusPoller interrupted", e);
        Thread.currentThread().interrupt();
      }
    }

    @Override
    public void onProgressUpdate(Job<?> job, int progress) {
    }

    @Override
    public void onStatusChange(Job<?> job, Status before, Status after) {
      if (after == Status.RUNNING) {
        // Allow the next submission before status listeners start saving the note.
        submitted.countDown();
        synchronized (job) {
          // A late poll must not overwrite a terminal status.
          if (job.getStatus() == Status.PENDING) {
            job.setStatus(Status.RUNNING);
          }
        }
      }
    }
  }

  @Override
  public void stop() {
    super.stop();
    // A worker can remove its own scheduler, so it must not wait for pool termination.
    executor.shutdown();
  }

  @Override
  public void stop(int stopTimeoutVal, TimeUnit stopTimeoutUnit) {
    super.stop();
    ExecutorUtil.softShutdown(name, executor, stopTimeoutVal, stopTimeoutUnit);
  }

}
