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
import org.apache.zeppelin.interpreter.Interpreter;
import org.apache.zeppelin.interpreter.InterpreterGroup;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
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
          updateSessionState(session);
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
  public SessionInfo createSession(String interpreter) throws Exception {
    return createSession(interpreter, AuthenticationInfo.ANONYMOUS);
  }

  public synchronized SessionInfo createSession(String interpreter, AuthenticationInfo subject)
      throws IOException, InterruptedException {
    String owner = Objects.requireNonNull(subject.getUser());
    for (int attempt = 0; attempt < RETRY; attempt++) {
      String sessionId = interpreter + "_" + System.currentTimeMillis();
      if (!sessions.containsKey(sessionId)) {
        String noteId = notebook.createNote(buildNotePath(interpreter, sessionId), subject);
        SessionInfo sessionInfo = new SessionInfo(sessionId, noteId, interpreter);
        notebook.registerSessionInterpreterGroup(noteId, sessionId);
        sessions.put(sessionId, new Session(owner, sessionId, sessionInfo));
        return snapshot(sessionInfo);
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
  public void stopSession(String sessionId) throws Exception {
    if (!stopSession(sessionId, AuthenticationInfo.ANONYMOUS)) {
      throw new Exception("No such session: " + sessionId);
    }
  }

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
    if (!session.interpreterGroupClosed) {
      if (!session.interpreterGroupResolved) {
        ManagedInterpreterGroup executedGroup = findExecutedInterpreterGroup(session);
        if (executedGroup != null) {
          session.interpreterGroup = executedGroup;
        }
        session.cleanupInterpreterGroup = session.interpreterGroup;
        session.interpreterGroupResolved = true;
      }
      if (session.cleanupInterpreterGroup != null) {
        session.cleanupInterpreterGroup.close();
      }
      // Notebook removal may fail and be retried. Do not resolve the id again on that retry:
      // another group may have legitimately reused it after the original group was closed.
      session.interpreterGroupClosed = true;
    }
    notebook.removeNote(session.info.getNoteId(), new AuthenticationInfo(session.owner),
        session.interpreterGroupId);
    notebook.clearRetainedSessionInterpreterGroup(
        session.info.getNoteId(), session.interpreterGroupId);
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
  public SessionInfo getSessionInfo(String sessionId) throws Exception {
    return getSessionInfo(sessionId, AuthenticationInfo.ANONYMOUS);
  }

  public SessionInfo getSessionInfo(String sessionId, AuthenticationInfo subject) {
    Session session = getManageableSession(sessionId, subject);
    return session == null ? null : getCurrentSessionInfo(session);
  }

  private SessionInfo getCurrentSessionInfo(Session session) {
    synchronized (session) {
      if (sessions.get(session.info.getSessionId()) != session) {
        return null;
      }
      updateSessionState(session);
      return snapshot(session.info);
    }
  }

  private SessionInfo snapshot(SessionInfo sessionInfo) {
    return new SessionInfo(sessionInfo.getSessionId(), sessionInfo.getNoteId(),
        sessionInfo.getInterpreter(), sessionInfo.getState(), sessionInfo.getWeburl(),
        sessionInfo.getStartTime());
  }

  private void updateSessionState(Session session) {
    SessionInfo sessionInfo = session.info;
    if (session.interpreterGroupClosed
        || SessionState.STOPPED.name().equals(sessionInfo.getState())) {
      // STOPPED is terminal until every cleanup phase succeeds. In particular, a failed group
      // close or backing-note removal must not let a later status refresh revive the session.
      sessionInfo.setState(SessionState.STOPPED.name());
      return;
    }
    if (!session.interpreterGroupResolved) {
      try {
        ManagedInterpreterGroup executedGroup = findExecutedInterpreterGroup(session);
        if (executedGroup != null) {
          session.interpreterGroup = executedGroup;
        }
      } catch (IOException e) {
        LOGGER.warn("Failed to resolve interpreter group for session {}",
            session.info.getSessionId(), e);
        return;
      }
    }
    ManagedInterpreterGroup interpreterGroup = session.interpreterGroupResolved
        ? session.cleanupInterpreterGroup : session.interpreterGroup;
    if (interpreterGroup != null) {
      RemoteInterpreterProcess remoteInterpreterProcess =
          interpreterGroup.getRemoteInterpreterProcess();
      if (remoteInterpreterProcess == null) {
        sessionInfo.setState(SessionState.RUNNING.name().equals(sessionInfo.getState())
            ? SessionState.STOPPED.name() : SessionState.READY.name());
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

  private ManagedInterpreterGroup findExecutedInterpreterGroup(Session session) throws IOException {
    ManagedInterpreterGroup retainedGroup = notebook.getRetainedSessionInterpreterGroup(
        session.info.getNoteId(), session.interpreterGroupId);
    if (retainedGroup != null) {
      return retainedGroup;
    }
    ManagedInterpreterGroup executedGroup = notebook.processNote(session.info.getNoteId(), note -> {
      if (note == null) {
        return null;
      }
      ManagedInterpreterGroup currentExecuted = null;
      ManagedInterpreterGroup retiredExecuted = null;
      ManagedInterpreterGroup persistedExecuted = null;
      for (Paragraph paragraph : note.getParagraphs()) {
        Interpreter interpreter = paragraph.getInterpreter();
        if (session.owner.equals(paragraph.getUser()) && interpreter != null) {
          InterpreterGroup interpreterGroup = interpreter.getInterpreterGroup();
          if (interpreterGroup instanceof ManagedInterpreterGroup
              && session.interpreterGroupId.equals(interpreterGroup.getId())) {
            ManagedInterpreterGroup managedGroup = (ManagedInterpreterGroup) interpreterGroup;
            InterpreterSetting setting = managedGroup.getInterpreterSetting();
            ManagedInterpreterGroup currentGroup =
                interpreterSettingManager.getInterpreterGroupById(
                    setting.getName(), session.interpreterGroupId);
            if (currentGroup == managedGroup) {
              if (currentExecuted != null && currentExecuted != managedGroup) {
                throw new IllegalStateException("Multiple interpreter groups were executed for "
                    + "session " + session.info.getSessionId());
              }
              currentExecuted = managedGroup;
            } else if (retiredExecuted == null) {
              // Keep the retired exact handle only as a last resort. A later paragraph may point
              // at the currently registered replacement for this session generation.
              retiredExecuted = managedGroup;
            }
          }
        }
        // A cache reload deliberately resets the transient paragraph subject to anonymous. The
        // persisted tuple is execution evidence from this exact backing note, so do not discard it
        // based on that transient user value.
        if (session.interpreterGroupId.equals(paragraph.getSessionInterpreterGroupId())
            && StringUtils.isNotBlank(paragraph.getSessionInterpreterSettingName())
            && StringUtils.isNotBlank(paragraph.getSessionInterpreterGroupLifecycleId())) {
          ManagedInterpreterGroup persistedGroup =
              interpreterSettingManager.getInterpreterGroupById(
                  paragraph.getSessionInterpreterSettingName(), session.interpreterGroupId);
          if (persistedGroup != null
              && paragraph.getSessionInterpreterGroupLifecycleId()
                  .equals(persistedGroup.getLifecycleId())) {
            if (persistedExecuted != null && persistedExecuted != persistedGroup) {
              throw new IllegalStateException("Multiple persisted interpreter groups exist for "
                  + "session " + session.info.getSessionId());
            }
            persistedExecuted = persistedGroup;
          }
        }
      }
      if (currentExecuted != null) {
        return currentExecuted;
      }
      if (persistedExecuted != null) {
        return persistedExecuted;
      }
      if (session.interpreterGroup != null) {
        return session.interpreterGroup;
      }
      return retiredExecuted;
    });
    if (executedGroup != null) {
      return executedGroup;
    }
    return null;
  }

  /**
   * List sessions the caller may manage, optionally filtered by interpreter.
   */
  public List<SessionInfo> listSessions() {
    return listSessions(null, AuthenticationInfo.ANONYMOUS);
  }

  public List<SessionInfo> listSessions(String interpreter) {
    return listSessions(interpreter, AuthenticationInfo.ANONYMOUS);
  }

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
    private final String interpreterGroupId;
    private final SessionInfo info;
    private boolean interpreterGroupResolved;
    private ManagedInterpreterGroup interpreterGroup;
    private ManagedInterpreterGroup cleanupInterpreterGroup;
    private boolean interpreterGroupClosed;

    private Session(String owner, String interpreterGroupId, SessionInfo info) {
      this.owner = owner;
      this.interpreterGroupId = interpreterGroupId;
      this.info = info;
    }
  }

  enum SessionState {
    READY,
    RUNNING,
    STOPPED
  }
}
