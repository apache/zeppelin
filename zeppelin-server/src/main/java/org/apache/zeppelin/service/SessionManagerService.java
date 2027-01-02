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


package org.apache.zeppelin.service;

import org.apache.commons.lang3.StringUtils;
import org.apache.zeppelin.common.SessionInfo;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.rest.exception.ForbiddenException;
import org.apache.zeppelin.scheduler.ExecutorFactory;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 *
 * Service class of SessionManager.
 */
public class SessionManagerService {

  private static final Logger LOGGER = LoggerFactory.getLogger(SessionManagerService.class);
  private static final int RETRY = 3;

  private final Map<String, Session> sessions = new ConcurrentHashMap<>();
  private final InterpreterSettingManager interpreterSettingManager;
  private final Notebook notebook;
  private final ScheduledExecutorService sessionCheckerExecutor;
  private final ZeppelinConfiguration zConf;

  public SessionManagerService(Notebook notebook,
      InterpreterSettingManager interpreterSettingManager, ZeppelinConfiguration zConf) {
    this(notebook, interpreterSettingManager, zConf,
        ExecutorFactory.singleton().createOrGetScheduled("Session-Checker-Executor", 1));
  }

  SessionManagerService(Notebook notebook,
      InterpreterSettingManager interpreterSettingManager, ZeppelinConfiguration zConf,
      ScheduledExecutorService sessionCheckerExecutor) {
    this.notebook = notebook;
    this.interpreterSettingManager = interpreterSettingManager;
    this.zConf = zConf;
    this.sessionCheckerExecutor = sessionCheckerExecutor;
    int sessionCheckerInterval =
        zConf.getInt(ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL);
    this.sessionCheckerExecutor.scheduleAtFixedRate(
        this::checkSessions, sessionCheckerInterval, sessionCheckerInterval,
        TimeUnit.MILLISECONDS);
  }

  void checkSessions() {
    LOGGER.info("Start session check task");
    for (Map.Entry<String, Session> entry : sessions.entrySet()) {
      try {
        if (entry.getValue().cleanupPending.get()) {
          cleanupSession(entry.getKey(), entry.getValue());
          continue;
        }
        SessionInfo sessionInfo = getSessionInfo(entry.getKey());
        if (sessionInfo != null
            && SessionState.STOPPED.name().equalsIgnoreCase(sessionInfo.getState())) {
          LOGGER.info("Session {} has been stopped, remove it and its associated note",
              entry.getKey());
          cleanupSession(entry.getKey(), entry.getValue());
        }
      } catch (Exception e) {
        LOGGER.warn("Fail to check session for session: " + entry.getKey(), e);
      }
    }
  }

  /**
   * Create a new anonymous session.
   *
   * @param interpreter
   * @return
   * @throws Exception
   */
  public synchronized SessionInfo createSession(String interpreter) throws Exception {
    return createSession(interpreter, AuthenticationInfo.ANONYMOUS);
  }

  /**
   * Create a new session and its dedicated note as the authenticated subject.
   *
   * @param interpreter interpreter name
   * @param subject authenticated creator
   * @return session information
   * @throws Exception when the session or note cannot be created
   */
  public synchronized SessionInfo createSession(String interpreter, AuthenticationInfo subject)
      throws Exception {
    String sessionId = null;
    int i = 0;
    while (i < RETRY) {
      sessionId = interpreter + "_" + System.currentTimeMillis();
       if (sessions.containsKey(sessionId)) {
         try {
           Thread.sleep(1);
         } catch (InterruptedException e) {
           LOGGER.error("Interrupted", e);
         }
       } else {
         break;
      }
    }

    if (sessionId == null) {
      throw new Exception("Unable to generate session id");
    }

    String creator = snapshotCreator(subject);
    String sessionNoteId = notebook.createNote(
        buildNotePath(interpreter, sessionId), creatorSubject(creator));
    SessionInfo sessionInfo = new SessionInfo(sessionId, sessionNoteId, interpreter);
    sessions.put(sessionId, new Session(sessionInfo, sessionNoteId, creator));
    return sessionInfo;
  }

  private String snapshotCreator(AuthenticationInfo subject) {
    if (AuthenticationInfo.isAnonymous(subject)) {
      return AuthenticationInfo.ANONYMOUS.getUser();
    }
    String creator = subject.getUser();
    if (zConf.isUsernameForceLowerCase()) {
      creator = creator.toLowerCase(Locale.getDefault());
    }
    return creator;
  }

  private AuthenticationInfo creatorSubject(String creator) {
    return new AuthenticationInfo(creator);
  }

  private String buildNotePath(String interpreter, String sessionId) {
    return "/_ZSession/" + interpreter + "/" + sessionId;
  }

  /**
   * Remove and stop this session.
   * 1. Stop associated interpreter process (InterpreterGroup)
   * 2. Remove associated session note
   *
   * @param sessionId
   */
  public void stopSession(String sessionId) throws Exception {
    stopSession(sessionId, AuthenticationInfo.ANONYMOUS);
  }

  /**
   * Remove and stop a session after authorizing the request caller.
   *
   * @param sessionId session to stop
   * @param caller authenticated request caller
   */
  public void stopSession(String sessionId, AuthenticationInfo caller) throws Exception {
    Session session = this.sessions.get(sessionId);
    if (session == null) {
      throw new Exception("No such session: " + sessionId);
    }
    if (!canStopSession(session, caller)) {
      throw new ForbiddenException("Insufficient privileges to stop session: " + sessionId);
    }
    session.cleanupPending.set(true);
    if (!cleanupSession(sessionId, session) && sessions.get(sessionId) == session) {
      throw new Exception("Session is already stopping: " + sessionId);
    }
  }

  private boolean canStopSession(Session session, AuthenticationInfo caller) {
    if (session.creator.equals(snapshotCreator(caller))) {
      return true;
    }
    String ownerRole = zConf.getString(ZeppelinConfiguration.ConfVars.ZEPPELIN_OWNER_ROLE);
    return StringUtils.isNotBlank(ownerRole)
        && caller != null
        && caller.getUsersAndRoles().contains(ownerRole);
  }

  private boolean cleanupSession(String sessionId, Session session) throws Exception {
    session.cleanupPending.set(true);
    if (!session.cleanupInProgress.compareAndSet(false, true)) {
      return false;
    }
    try {
      ManagedInterpreterGroup interpreterGroup =
          this.interpreterSettingManager.getInterpreterGroupById(sessionId);
      if (interpreterGroup == null) {
        LOGGER.info("No interpreterGroup for session: {}", sessionId);
      } else {
        interpreterGroup.getInterpreterSetting().closeInterpreters(sessionId);
      }

      notebook.removeNote(session.noteId, creatorSubject(session.creator));
      sessions.remove(sessionId, session);
      return true;
    } finally {
      session.cleanupInProgress.set(false);
    }
  }

  /**
   * Get the sessionInfo.
   * It method will also update its state if there's an associated interpreter process.
   *
   * @param sessionId
   * @return
   * @throws Exception
   */
  public SessionInfo getSessionInfo(String sessionId) throws Exception {
    Session session = sessions.get(sessionId);
    if (session == null) {
      LOGGER.warn("No such session: {}", sessionId);
      return null;
    }
    SessionInfo sessionInfo = session.info;
    ManagedInterpreterGroup interpreterGroup = this.interpreterSettingManager.getInterpreterGroupById(sessionId);
    if (interpreterGroup != null) {
      RemoteInterpreterProcess remoteInterpreterProcess =
              interpreterGroup.getRemoteInterpreterProcess();
      if (remoteInterpreterProcess == null) {
        sessionInfo.setState(SessionState.READY.name());
      } else {
        sessionInfo.setStartTime(remoteInterpreterProcess.getStartTime());
        sessionInfo.setWeburl(interpreterGroup.getWebUrl());
        if (remoteInterpreterProcess.isRunning()) {
          sessionInfo.setState(SessionState.RUNNING.name());
        } else {
          // if it is running before, but interpreterGroup is not running now, that means the session is stopped.
          // e.g. InterpreterProcess is terminated for whatever unexpected reason.
          if (SessionState.RUNNING.name().equalsIgnoreCase(sessionInfo.getState())) {
            sessionInfo.setState(SessionState.STOPPED.name());
          }
        }
      }
    } else {
      if (SessionState.RUNNING.name().equalsIgnoreCase(sessionInfo.getState())) {
        // if it is running before, but interpreterGroup is null now, that means the session is stopped.
        // e.g. InterpreterProcess is killed if it exceed idle timeout threshold.
        sessionInfo.setState(SessionState.STOPPED.name());
      }
    }

    return sessionInfo;
  }

  /**
   * Get all sessions.
   *
   * @return
   * @throws Exception
   */
  public List<SessionInfo> listSessions() {
    List<SessionInfo> sessionList = new ArrayList<>();
    for (String sessionId : sessions.keySet()) {
      SessionInfo session = null;
      try {
        session = getSessionInfo(sessionId);
      } catch (Exception e) {
        LOGGER.warn("Fail to get sessionInfo for session: " + sessionId, e);
      }
      if (session != null) {
        sessionList.add(session);
      }
    }
    return sessionList;
  }

  /**
   * Get all sessions for provided interpreter.
   *
   * @param interpreter
   * @return
   * @throws Exception
   */
  public List<SessionInfo> listSessions(String interpreter) {
    List<SessionInfo> sessionList = new ArrayList<>();
    for (String sessionId : sessions.keySet()) {
      SessionInfo status = null;
      try {
        status = getSessionInfo(sessionId);
      } catch (Exception e) {
        LOGGER.warn("Fail to get sessionInfo for session: " + sessionId, e);
      }
      if (status != null && interpreter.equals(status.getInterpreter())) {
        sessionList.add(status);
      }
    }
    return sessionList;
  }

  enum SessionState {
    READY,
    RUNNING,
    STOPPED
  }

  private static final class Session {
    private final SessionInfo info;
    private final String noteId;
    private final String creator;
    private final AtomicBoolean cleanupPending = new AtomicBoolean();
    private final AtomicBoolean cleanupInProgress = new AtomicBoolean();

    private Session(SessionInfo info, String noteId, String creator) {
      this.info = info;
      this.noteId = noteId;
      this.creator = creator;
    }
  }
}
