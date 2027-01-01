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
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterRunningProcess;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterServer;
import org.apache.zeppelin.scheduler.Job;
import org.apache.zeppelin.scheduler.Scheduler;
import org.apache.zeppelin.scheduler.SchedulerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * ManagedInterpreterGroup runs under zeppelin server
 */
public class ManagedInterpreterGroup extends InterpreterGroup {

  private static final Logger LOGGER = LoggerFactory.getLogger(ManagedInterpreterGroup.class);

  private InterpreterSetting interpreterSetting;
  private volatile RemoteInterpreterProcess remoteInterpreterProcess;
  private Object interpreterProcessCreationLock = new Object();
  private final ZeppelinConfiguration zConf;
  private volatile long lastUsedTimeInMillis = System.currentTimeMillis();
  private volatile boolean launchingInterpreterProcess;
  private volatile boolean retired;
  private boolean retirementComplete;
  private Throwable retirementFailure;
  private volatile boolean interpreterProcessUnregistered;
  private boolean detachExternallyManagedProcess;
  private final Set<String> closingSessions = new HashSet<>();
  private final Set<String> failedSessionClosures = new HashSet<>();

  static final class RetiredInterpreterGroupException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    RetiredInterpreterGroupException(String groupId) {
      super("Interpreter group is retired: " + groupId);
    }
  }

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

  public RemoteInterpreterProcess getOrCreateInterpreterProcess(String userName,
                                                                Properties properties)
      throws IOException {
    synchronized (interpreterProcessCreationLock) {
      try {
        if (retired) {
          throw new IOException("Interpreter group is retired: " + id);
        }
        if (remoteInterpreterProcess == null) {
          LOGGER.info("Create InterpreterProcess for InterpreterGroup: {}", getId());
          launchingInterpreterProcess = true;
          interpreterProcessUnregistered = false;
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

  synchronized boolean runIfActive(
      InterpreterSetting.AuthorizedInterpreterGroupOperation operation) throws IOException {
    if (retired) {
      return false;
    }
    operation.run(this);
    return true;
  }


  /**
   * Close all interpreter instances in this group
   */
  @Override
  public void close() {
    LOGGER.info("Close InterpreterGroup: {}", id);
    Collection<Interpreter> interpreters;
    while (true) {
      synchronized (this) {
        // A full setting close must detach an externally managed process as well. If a final
        // session close is already retiring this group, make that retirement authoritative and
        // join it instead of reporting success while its old process is still live.
        detachExternallyManagedProcess = true;
        if (!retired) {
          retired = true;
          retirementComplete = false;
          retirementFailure = null;
          notifyAll();
          interpreters = new ArrayList<>();
          for (Collection<Interpreter> sessionInterpreters : sessions.values()) {
            interpreters.addAll(sessionInterpreters);
          }
          sessions.clear();
          break;
        }
      }
      awaitRetirement();
      synchronized (this) {
        if (retired) {
          return;
        }
      }
    }
    RuntimeException closeFailure = null;
    try {
      close(interpreters);
    } catch (RuntimeException e) {
      closeFailure = e;
    } catch (Error e) {
      failRetirement(e);
      throw e;
    }
    retireGroup(closeFailure);
  }

  /**
   * Close all interpreter instances in this session
   * @param sessionId
   */
  public void close(String sessionId) {
    LOGGER.info("Close Session: {} for interpreter setting: {}",
        sessionId, interpreterSetting.getName());

    Collection<Interpreter> interpreters;
    boolean retireGroup;
    synchronized (this) {
      if (retired || closingSessions.contains(sessionId)) {
        return;
      }
      interpreters = sessions.remove(sessionId);
      closingSessions.add(sessionId);
      retireGroup = sessions.isEmpty() && interpreterSetting != null;
      if (retireGroup) {
        // Once the final session is detached, this group must never accept a replacement session.
        // The setting may still expose this object briefly, so callers retry through the setting
        // when they encounter the retired marker.
        retired = true;
        retirementComplete = false;
        retirementFailure = null;
        notifyAll();
      }
    }
    RuntimeException closeFailure = null;
    try {
      close(interpreters);
    } catch (RuntimeException e) {
      closeFailure = e;
    } catch (Error e) {
      synchronized (this) {
        failedSessionClosures.add(sessionId);
        if (retireGroup) {
          retirementFailure = e;
        }
      }
      throw e;
    } finally {
      synchronized (this) {
        if (closeFailure != null && !retireGroup) {
          // The process keeps serving the other sessions, so the state of this session in it is
          // unknown.
          failedSessionClosures.add(sessionId);
        }
        closingSessions.remove(sessionId);
        notifyAll();
      }
    }

    if (retireGroup) {
      // The process of the final session is stopped next. Whether this group id may be used again
      // is decided by that stop, not by the close request sent to a process that is going away.
      retireGroup(closeFailure);
      return;
    }

    if (closeFailure != null) {
      throw closeFailure;
    }
  }

  /**
   * Stop the process of this group and remove the group from its setting.
   *
   * @param closeFailure failure of the preceding interpreter close, or {@code null}. An interpreter
   *                     process that has already exited or cannot be reached cannot answer a close
   *                     request. Such a failure is logged and does not keep this group id blocked,
   *                     as long as the process is confirmed to be gone.
   */
  private void retireGroup(RuntimeException closeFailure) {
    LOGGER.info("Remove this InterpreterGroup: {} as all the sessions are closed", id);
    if (closeFailure != null) {
      LOGGER.warn("Fail to close the interpreters of interpreter group: {}. "
          + "Continue to stop its interpreter process.", id, closeFailure);
    }
    try {
      synchronized (this) {
        while (!closingSessions.isEmpty()) {
          wait();
        }
      }
      RemoteInterpreterProcess processToStop;
      synchronized (interpreterProcessCreationLock) {
        processToStop = remoteInterpreterProcess;
        remoteInterpreterProcess = null;
      }
      if (processToStop != null) {
        if (processToStop instanceof RemoteInterpreterRunningProcess
            && ((RemoteInterpreterRunningProcess) processToStop).isStopManagedExternally()) {
          if (closeFailure != null && processToStop.isRunning()) {
            // Zeppelin does not stop this process and it still answers, so the sessions whose
            // close failed may still exist in it. Keep the group retired.
            synchronized (interpreterProcessCreationLock) {
              remoteInterpreterProcess = processToStop;
            }
            throw new IllegalStateException(
                "Failed to close the sessions of the running interpreter process for group: " + id,
                closeFailure);
          }
          // Make the reuse decision and active transition atomic with unregister. If unregister
          // wins, it sets detachExternallyManagedProcess while holding this monitor and this exact
          // process wrapper is retired instead of being made active again. A process whose
          // interpreters could not be closed is not reused either.
          synchronized (interpreterProcessCreationLock) {
            synchronized (this) {
              if (!detachExternallyManagedProcess && closeFailure == null) {
                remoteInterpreterProcess = processToStop;
                retired = false;
                retirementComplete = true;
                notifyAll();
                return;
              }
            }
          }
          // The process either initiated unregister or a full setting close deliberately detached
          // from it. Close the server-side client and retire this exact wrapper; the process is
          // externally owned and must not be reused after announcing unregister.
          processToStop.close();
        } else {
          LOGGER.info("Kill RemoteInterpreterProcess");
          processToStop.stop();
          if (processToStop instanceof RemoteInterpreterRunningProcess
              && ((RemoteInterpreterRunningProcess) processToStop).isRecoveryProcess()) {
            synchronized (this) {
              if (!interpreterProcessUnregistered) {
                throw new IllegalStateException(
                    "Recovered interpreter process termination was not confirmed for group: " + id);
              }
            }
          }
          if (!processToStop.waitForTermination(
              RemoteInterpreterServer.DEFAULT_SHUTDOWN_TIMEOUT + 500L)) {
            throw new IllegalStateException(
                "Interpreter process did not stop for group: " + id);
          }
        }
        try {
          interpreterSetting.getRecoveryStorage().onInterpreterClientStop(processToStop);
        } catch (IOException e) {
          throw new IllegalStateException(
              "Failed to retire recovery state for interpreter group: " + id, e);
        }
      }
      // Keep the retired group as a tombstone until its old process and callbacks are fully
      // stopped. A replacement with the same deterministic id must not exist while those
      // callbacks can still target it.
      interpreterSetting.removeInterpreterGroup(id, this);
      synchronized (this) {
        retirementComplete = true;
        notifyAll();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      failRetirement(e);
      throw new IllegalStateException(
          "Interrupted while draining interpreter sessions for group: " + id, e);
    } catch (RuntimeException | Error e) {
      // An unknown stop outcome must remain fail closed. Keep the tombstone mapped and fail
      // waiters instead of allowing a replacement process to reuse the deterministic group id.
      failRetirement(e);
      throw e;
    }
  }

  private synchronized void failRetirement(Throwable failure) {
    retirementFailure = failure;
    notifyAll();
  }

  public synchronized boolean isRetired() {
    return retired;
  }

  void closeAfterInterpreterProcessUnregistered() {
    boolean closeActiveGroup;
    synchronized (this) {
      interpreterProcessUnregistered = true;
      detachExternallyManagedProcess = true;
      closeActiveGroup = !retired;
      notifyAll();
    }
    // Do not join an existing retirement from the callback thread. A server-initiated stop can
    // synchronously wait for this unregister RPC, so joining here would deadlock the stop owner.
    if (closeActiveGroup) {
      close();
    }
  }

  synchronized void awaitRetirement() {
    while (!retirementComplete && retirementFailure == null) {
      try {
        wait();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(
            "Interrupted while waiting for interpreter group to retire: " + id, e);
      }
    }
    if (retirementFailure != null) {
      throw new IllegalStateException("Interpreter group retirement failed: " + id,
          retirementFailure);
    }
  }

  private void close(Collection<Interpreter> interpreters) {
    if (interpreters == null) {
      return;
    }
    AtomicReference<Throwable> closeFailure = new AtomicReference<>();
    List<Thread> closeThreads = interpreters.stream()
            .map(interpreter -> new Thread(() -> {
              try {
                closeInterpreter(interpreter);
              } catch (Throwable t) {
                closeFailure.compareAndSet(null, t);
              }
            }, interpreter.getClass().getSimpleName() + "-close"))
            .peek(Thread::start)
            .collect(Collectors.toList());

    boolean interrupted = false;
    for (Thread t : closeThreads) {
      while (t.isAlive()) {
        try {
          t.join();
        } catch (InterruptedException e) {
          // Keep the session barrier until every old close has finished; otherwise the same
          // session id could reopen while a close RPC is still in flight.
          interrupted = true;
        }
      }
    }
    if (interrupted) {
      Thread.currentThread().interrupt();
    }
    if (closeFailure.get() != null) {
      throw new IllegalStateException("Failed to close interpreter group: " + id,
          closeFailure.get());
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
      throw new IllegalStateException(
          "Failed to close interpreter: " + interpreter.getClassName(), e);
    } finally {
      //TODO(zjffdu) move the close of schedule to Interpreter
      SchedulerFactory.singleton().removeScheduler(scheduler.getName());
    }
  }

  public synchronized List<Interpreter> getOrCreateSession(String user, String sessionId) {
    while (!retired && closingSessions.contains(sessionId)) {
      try {
        wait();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(
            "Interrupted while waiting for interpreter session to close: " + sessionId, e);
      }
    }
    if (retired) {
      throw new RetiredInterpreterGroupException(id);
    }
    if (failedSessionClosures.contains(sessionId)) {
      throw new IllegalStateException(
          "Previous interpreter session close failed: " + sessionId);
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
