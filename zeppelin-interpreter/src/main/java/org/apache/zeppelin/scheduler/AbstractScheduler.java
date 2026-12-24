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

import org.apache.zeppelin.interpreter.InterpreterResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;

/**
 * Abstract class for scheduler implementation. Implementor just need to implement method
 * runJobInScheduler.
 */
public abstract class AbstractScheduler implements Scheduler {

  private static final Logger LOGGER = LoggerFactory.getLogger(AbstractScheduler.class);

  protected final String name;
  protected volatile boolean terminate = false;
  private volatile boolean admissionClosed;
  protected BlockingQueue<Job<?>> queue = new LinkedBlockingQueue<>();
  // JobId -> Job
  protected Map<String, Job<?>> jobs = new ConcurrentHashMap<>();
  // Guarded by jobs. A dispatched task isn't running until its worker claims it.
  private final Set<Job<?>> pending = Collections.newSetFromMap(new IdentityHashMap<>());
  private final Set<Job<?>> running = Collections.newSetFromMap(new IdentityHashMap<>());
  private Thread schedulerThread;

  protected AbstractScheduler(String name) {
    this.name = name;
  }

  @Override
  public String getName() {
    return this.name;
  }

  @Override
  public List<Job<?>> getAllJobs() {
    synchronized (jobs) {
      List<Job<?>> all = new ArrayList<>(pending.size() + running.size());
      all.addAll(pending);
      all.addAll(running);
      return all;
    }
  }

  @Override
  public Job<?> getJob(String jobId) {
    return jobs.get(jobId);
  }

  @Override
  public void submit(Job<?> job) {
    job.setStatus(Job.Status.PENDING);
    synchronized (jobs) {
      if (admissionClosed || terminate) {
        throw new RejectedExecutionException("Scheduler is stopped: " + name);
      }
      jobs.put(job.getId(), job);
      pending.add(job);
      queue.add(job);
    }
  }

  @Override
  public Job<?> cancel(String jobId) {
    Job<?> job = jobs.get(jobId);
    if (job != null) {
      // Keep the registry entry until the worker releases the job.
      synchronized (job) {
        if (jobs.get(jobId) == job && !job.isTerminated()) {
          job.abort();
        }
      }
    }
    return job;
  }

  @Override
  public void run() {
    schedulerThread = Thread.currentThread();
    while (!terminate && !schedulerThread.isInterrupted()) {
      Job<?> runningJob = null;
      try {
        runningJob = queue.take();
      } catch (InterruptedException e) {
        LOGGER.warn("{} is interrupted", getClass().getSimpleName());
        // Restore interrupted state...
        Thread.currentThread().interrupt();
        break;
      }

      try {
        runJobInScheduler(runningJob);
      } catch (RejectedExecutionException e) {
        discard(runningJob);
      }
    }
    stop();
  }

  public abstract void runJobInScheduler(Job<?> job);

  /** Prevent new work during interpreter close without interrupting its current jobs. */
  public void closeAdmission() {
    synchronized (jobs) {
      admissionClosed = true;
    }
  }

  @Override
  public void stop() {
    List<Job<?>> discarded;
    synchronized (jobs) {
      terminate = true;
      discarded = new ArrayList<>(pending);
      pending.clear();
      discarded.forEach(this::removeRegistryEntry);
      queue.clear();
    }
    for (Job<?> job : discarded) {
      finishDiscarded(job);
    }
    if (schedulerThread != null) {
      schedulerThread.interrupt();
    }
  }

  // Guarded by jobs. Different job instances may share the same paragraph ID.
  private void removeRegistryEntry(Job<?> job) {
    if (jobs.get(job.getId()) == job) {
      jobs.remove(job.getId());
    }
  }

  private void discard(Job<?> job) {
    synchronized (jobs) {
      if (!pending.remove(job)) {
        return;
      }
      removeRegistryEntry(job);
    }
    finishDiscarded(job);
  }

  private void finishDiscarded(Job<?> job) {
    synchronized (job) {
      try {
        job.setStatus(Job.Status.ABORT);
      } finally {
        job.aborted = false;
        job.onSchedulerRelease(this, true);
      }
    }
  }

  /**
   * This is the logic of running job.
   * Subclass can use this method and can customize where and when to run this method.
   *
   * @param job the submitted job
   */
  protected void runJob(Job<?> job) {
    runJob(job, null, null);
  }

  protected void runJob(Job<?> job, Runnable startWorker, Runnable retireWorker) {
    synchronized (job) {
      synchronized (jobs) {
        if (terminate || !pending.remove(job)) {
          return;
        }
        running.add(job);
      }
    }

    try {
      synchronized (job) {
        if (!job.mayStart()) {
          job.setStatus(Job.Status.ABORT);
          return;
        }
        LOGGER.info("Job {} started by scheduler {}", job.getId(), name);
        // The remote scheduler reports RUNNING only after the remote process starts the job.
        if (retireWorker == null) {
          job.setStatus(Job.Status.RUNNING);
        }
      }
      if (startWorker != null) {
        startWorker.run();
      }
      job.run();
      synchronized (job) {
        Object result = job.getExecutionResult();
        if (job.isAborted() || job.getStatus().isAbort()) {
          job.setStatus(Job.Status.ABORT);
        } else if (job.getException() != null || (result instanceof InterpreterResult
            && ((InterpreterResult) result).code() == InterpreterResult.Code.ERROR)) {
          job.setStatus(Job.Status.ERROR);
        } else {
          job.setStatus(Job.Status.FINISHED);
        }
        LOGGER.info("Job {} finished by scheduler {} with status {}", job.getId(), name,
            job.getStatus());
      }
    } finally {
      try {
        if (retireWorker != null) {
          retireWorker.run();
        }
      } finally {
        synchronized (job) {
          try {
            if (!job.isTerminated()) {
              job.setStatus(Job.Status.ERROR);
            }
          } finally {
            job.aborted = false;
            synchronized (jobs) {
              running.remove(job);
              removeRegistryEntry(job);
            }
            job.onSchedulerRelease(this, admissionClosed || terminate);
          }
        }
      }
    }
  }
}
