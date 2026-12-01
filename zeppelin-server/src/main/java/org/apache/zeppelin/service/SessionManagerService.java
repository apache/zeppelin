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
import org.apache.zeppelin.scheduler.ExecutorFactory;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Manages ZSessions and their backing notes.
 */
public class SessionManagerService {

  private static final Logger LOGGER = LoggerFactory.getLogger(SessionManagerService.class);
  private static final int RETRY = 3;

  private final Map<String, Session> sessions = new ConcurrentHashMap<>();
  private final InterpreterSettingManager interpreterSettingManager;
  private final Notebook notebook;
  private final ZeppelinConfiguration zConf;

  public SessionManagerService(Notebook notebook,
      InterpreterSettingManager interpreterSettingManager, ZeppelinConfiguration zConf) {
    this.notebook = notebook;
    this.interpreterSettingManager = interpreterSettingManager;
    this.zConf = zConf;
    ScheduledExecutorService sessionCheckerExecutor =
        ExecutorFactory.singleton().createOrGetScheduled("Session-Checker-Executor", 1);
    int sessionCheckerInterval =
        zConf.getInt(ZeppelinConfiguration.ConfVars.ZEPPELIN_SESSION_CHECK_INTERVAL);
    sessionCheckerExecutor.scheduleAtFixedRate(this::checkSessions,
        sessionCheckerInterval, sessionCheckerInterval, TimeUnit.MILLISECONDS);
  }

  void checkSessions() {
    for (Session session : sessions.values()) {
      String sessionId = session.info.getSessionId();
      synchronized (session) {
        if (sessions.get(sessionId) != session) {
          continue;
        }
        try {
          updateSessionState(session.info);
          if (SessionState.STOPPED.name().equals(session.info.getState())) {
            LOGGER.info("Session {} has stopped, removing its session note", sessionId);
            removeSession(session);
          }
        } catch (Exception e) {
          LOGGER.warn("Failed to check or clean up session {}", sessionId, e);
        }
      }
    }
  }

  /**
   * Create a session and its backing note for the caller.
   */
  public synchronized SessionInfo createSession(String interpreter, AuthenticationInfo subject)
      throws IOException, InterruptedException {
    String owner = Objects.requireNonNull(subject.getUser());
    for (int attempt = 0; attempt < RETRY; attempt++) {
      String sessionId = interpreter + "_" + System.currentTimeMillis();
      if (!sessions.containsKey(sessionId)) {
        String noteId = notebook.createNote(buildNotePath(interpreter, sessionId), subject);
        SessionInfo sessionInfo = new SessionInfo(sessionId, noteId, interpreter);
        sessions.put(sessionId, new Session(owner, sessionInfo));
        return sessionInfo;
      }
      Thread.sleep(1);
    }
    throw new IOException("Unable to generate session id");
  }

  private String buildNotePath(String interpreter, String sessionId) {
    return "/_ZSession/" + interpreter + "/" + sessionId;
  }

  /**
   * Stop a session the caller may manage and remove its backing note.
   */
  public boolean stopSession(String sessionId, AuthenticationInfo subject) throws IOException {
    Session session = getManageableSession(sessionId, subject);
    if (session == null) {
      return false;
    }

    synchronized (session) {
      if (sessions.get(sessionId) != session) {
        return false;
      }
      removeSession(session);
      return true;
    }
  }

  private void removeSession(Session session) throws IOException {
    ManagedInterpreterGroup interpreterGroup =
        interpreterSettingManager.getInterpreterGroupById(session.info.getSessionId());
    if (interpreterGroup != null) {
      interpreterGroup.close();
    }
    notebook.removeNote(session.info.getNoteId(), new AuthenticationInfo(session.owner));
    sessions.remove(session.info.getSessionId(), session);
  }

  private Session getManageableSession(String sessionId, AuthenticationInfo subject) {
    Session session = sessions.get(sessionId);
    return session != null && canManage(session, subject) ? session : null;
  }

  private boolean canManage(Session session, AuthenticationInfo subject) {
    if (subject == null) {
      return false;
    }
    if (session.owner.equals(subject.getUser())) {
      return true;
    }
    String adminRole = zConf.getString(ZeppelinConfiguration.ConfVars.ZEPPELIN_OWNER_ROLE);
    return StringUtils.isNotBlank(adminRole)
        && subject.getUsersAndRoles().contains(adminRole);
  }

  /**
   * Get and refresh a session the caller may manage.
   */
  public SessionInfo getSessionInfo(String sessionId, AuthenticationInfo subject) {
    Session session = getManageableSession(sessionId, subject);
    return session == null ? null : getCurrentSessionInfo(session);
  }

  private SessionInfo getCurrentSessionInfo(Session session) {
    synchronized (session) {
      if (sessions.get(session.info.getSessionId()) != session) {
        return null;
      }
      updateSessionState(session.info);
      return session.info;
    }
  }

  private void updateSessionState(SessionInfo sessionInfo) {
    ManagedInterpreterGroup interpreterGroup =
        interpreterSettingManager.getInterpreterGroupById(sessionInfo.getSessionId());
    if (interpreterGroup != null) {
      RemoteInterpreterProcess remoteInterpreterProcess = interpreterGroup.getRemoteInterpreterProcess();
      if (remoteInterpreterProcess == null) {
        sessionInfo.setState(SessionState.READY.name());
        return;
      }
      sessionInfo.setStartTime(remoteInterpreterProcess.getStartTime());
      sessionInfo.setWeburl(interpreterGroup.getWebUrl());
      if (remoteInterpreterProcess.isRunning()) {
        sessionInfo.setState(SessionState.RUNNING.name());
        return;
      }
    }
    // A previously running process may have exited or exceeded its idle timeout.
    if (SessionState.RUNNING.name().equals(sessionInfo.getState())) {
      sessionInfo.setState(SessionState.STOPPED.name());
    }
  }

  /**
   * List sessions the caller may manage, optionally filtered by interpreter.
   */
  public List<SessionInfo> listSessions(String interpreter, AuthenticationInfo subject) {
    List<SessionInfo> sessionList = new ArrayList<>();
    for (Session session : sessions.values()) {
      if (!canManage(session, subject)
          || (StringUtils.isNotBlank(interpreter)
              && !interpreter.equals(session.info.getInterpreter()))) {
        continue;
      }
      try {
        SessionInfo sessionInfo = getCurrentSessionInfo(session);
        if (sessionInfo != null) {
          sessionList.add(sessionInfo);
        }
      } catch (RuntimeException e) {
        LOGGER.warn("Failed to get information for session {}", session.info.getSessionId(), e);
      }
    }
    return sessionList;
  }

  private static class Session {
    private final String owner;
    private final SessionInfo info;

    private Session(String owner, SessionInfo info) {
      this.owner = owner;
      this.info = info;
    }
  }

  enum SessionState {
    READY,
    RUNNING,
    STOPPED
  }
}
