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

import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.lifecycle.IdleInterpreterReclaimer;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.scheduler.Job;
import org.apache.zeppelin.scheduler.Scheduler;
import org.apache.zeppelin.scheduler.SchedulerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * ManagedInterpreterGroup runs under zeppelin server
 */
public class ManagedInterpreterGroup extends InterpreterGroup {

  private static final Logger LOGGER = LoggerFactory.getLogger(ManagedInterpreterGroup.class);

  private InterpreterSetting interpreterSetting;
  private final String lifecycleId = UUID.randomUUID().toString();
  private volatile RemoteInterpreterProcess remoteInterpreterProcess;
  private Object interpreterProcessCreationLock = new Object();
  private final ZeppelinConfiguration zConf;
  private volatile long lastUsedTimeInMillis = System.currentTimeMillis();
  private volatile boolean launchingInterpreterProcess;
  private volatile boolean closeCompleted;

  /**
   * Create InterpreterGroup with given id and interpreterSetting, used in ZeppelinServer
   * @param id
   * @param interpreterSetting
   */
  ManagedInterpreterGroup(String id, InterpreterSetting interpreterSetting,
      ZeppelinConfiguration zConf) {
    super(id);
    this.zConf = zConf;
    this.interpreterSetting = interpreterSetting;
  }

  public InterpreterSetting getInterpreterSetting() {
    return interpreterSetting;
  }

  public String getLifecycleId() {
    return lifecycleId;
  }

  public boolean isCloseCompleted() {
    return closeCompleted;
  }

  public RemoteInterpreterProcess getOrCreateInterpreterProcess(String userName,
                                                                Properties properties)
      throws IOException {
    synchronized (interpreterProcessCreationLock) {
      if (closeCompleted) {
        throw new IOException("Interpreter group has already been closed: " + getId());
      }
      try {
        if (remoteInterpreterProcess == null) {
          LOGGER.info("Create InterpreterProcess for InterpreterGroup: {}", getId());
          launchingInterpreterProcess = true;
          remoteInterpreterProcess = interpreterSetting.createInterpreterProcess(id, userName,
                  properties);
          remoteInterpreterProcess.start(userName);
          remoteInterpreterProcess.init(zConf,
                  IdleInterpreterReclaimer.processConfigurationOverrides(zConf,
                          interpreterSetting));
          getInterpreterSetting().getRecoveryStorage()
                  .onInterpreterClientStart(remoteInterpreterProcess);
        }
        return remoteInterpreterProcess;
      } finally {
        // Reset the idle clock before dropping the flag, so that this group is never momentarily
        // visible as idle with a timestamp from before the launch.
        onInterpreterUse();
        launchingInterpreterProcess = false;
      }
    }
  }

  /**
   * A launch takes a while - minutes for Spark on YARN - and counts as activity rather than as
   * idle time.
   *
   * @return whether a process is currently being launched for this group
   */
  public boolean isLaunchingInterpreterProcess() {
    return launchingInterpreterProcess;
  }

  /**
   * Records that this group has just been used, so that server side idle reclaim does not consider
   * it idle. A single volatile write on purpose: while a paragraph runs this is called on every
   * status poll of that paragraph.
   *
   * @see org.apache.zeppelin.interpreter.lifecycle.IdleInterpreterReclaimer
   */
  public void onInterpreterUse() {
    lastUsedTimeInMillis = System.currentTimeMillis();
  }

  public long getLastUsedTimeInMillis() {
    return lastUsedTimeInMillis;
  }

  public RemoteInterpreterProcess getInterpreterProcess() {
    return remoteInterpreterProcess;
  }

  public RemoteInterpreterProcess getRemoteInterpreterProcess() {
    return remoteInterpreterProcess;
  }


  /**
   * Close all interpreter instances in this group
   */
  @Override
  public void close() {
    LOGGER.info("Close InterpreterGroup: {}", id);
    for (String sessionId : sessions.keySet()) {
      close(sessionId);
    }
    finishCloseIfEmpty();
  }

  /**
   * Close all interpreter instances in this session
   * @param sessionId
   */
  public void close(String sessionId) {
    LOGGER.info("Close Session: {} for interpreter setting: {}",
        sessionId, interpreterSetting.getName());

    Collection<Interpreter> interpreters = sessions.remove(sessionId);
    close(interpreters);

    finishCloseIfEmpty();
  }

  private void finishCloseIfEmpty() {
    //TODO(zjffdu) whether close InterpreterGroup if there's no session left in Zeppelin Server
    synchronized (this) {
      if (!closeCompleted && sessions.isEmpty() && interpreterSetting != null) {
        LOGGER.info("Remove this InterpreterGroup: {} as all the sessions are closed", id);
        interpreterSetting.removeInterpreterGroup(id, this);
        if (remoteInterpreterProcess != null) {
          LOGGER.info("Kill RemoteInterpreterProcess");
          remoteInterpreterProcess.stop();
          try {
            interpreterSetting.getRecoveryStorage()
                .onInterpreterClientStop(remoteInterpreterProcess);
          } catch (IOException e) {
            LOGGER.error("Fail to store recovery data", e);
          }
          remoteInterpreterProcess = null;
        }
        closeCompleted = true;
      }
    }
  }

  private void close(Collection<Interpreter> interpreters) {
    if (interpreters == null) {
      return;
    }
    List<Thread> closeThreads = interpreters.stream()
            .map(interpreter -> new Thread(() ->
                    closeInterpreter(interpreter),
                    interpreter.getClass().getSimpleName() + "-close"))
            .peek(t -> t.setUncaughtExceptionHandler((th, e) ->
                    LOGGER.error("Interpreter close error", e)))
            .peek(Thread::start)
            .collect(Collectors.toList());

    for (Thread t : closeThreads) {
      try {
        t.join();
      } catch (InterruptedException e) {
        LOGGER.error("Can't wait interpreter close threads", e);
        Thread.currentThread().interrupt();
        break;
      }
    }
  }

  private void closeInterpreter(Interpreter interpreter) {
    Scheduler scheduler = interpreter.getScheduler();
    try {
      if (Boolean.parseBoolean(
              interpreter.getProperty("zeppelin.interpreter.close.cancel_job", "true"))) {
        for (final Job<?> job : scheduler.getAllJobs()) {
          if (!job.isTerminated()) {
            job.abort();
            job.setStatus(Job.Status.ABORT);
            LOGGER.info("Job {} aborted ", job.getJobName());
          }
        }
      } else {
        LOGGER.info("Keep job running while closing interpreter: {}", interpreter.getClassName());
      }

      LOGGER.info("Trying to close interpreter {}", interpreter.getClassName());
      interpreter.close();
    } catch (InterpreterException e) {
      LOGGER.warn("Fail to close interpreter {}", interpreter.getClassName(), e);
    } finally {
      //TODO(zjffdu) move the close of schedule to Interpreter
      SchedulerFactory.singleton().removeScheduler(scheduler.getName());
    }
  }

  public synchronized List<Interpreter> getOrCreateSession(String user, String sessionId) {
    if (closeCompleted) {
      throw new IllegalStateException("Interpreter group has already been closed: " + getId());
    }
    if (sessions.containsKey(sessionId)) {
      return sessions.get(sessionId);
    } else {
      List<Interpreter> interpreters = interpreterSetting.createInterpreters(user, id, sessionId);
      for (Interpreter interpreter : interpreters) {
        interpreter.setInterpreterGroup(this);
      }
      LOGGER.info("Create Session: {} in InterpreterGroup: {} for user: {}", sessionId, id, user);
      sessions.put(sessionId, interpreters);
      return interpreters;
    }
  }

  @Override
  public boolean isEmpty() {
    return this.sessions.isEmpty();
  }
}
