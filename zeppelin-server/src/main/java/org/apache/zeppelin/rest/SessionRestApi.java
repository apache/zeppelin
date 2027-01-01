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

package org.apache.zeppelin.rest;

import org.apache.zeppelin.annotation.ZeppelinApi;
import org.apache.zeppelin.common.SessionInfo;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.interpreter.InterpreterSettingManager;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.rest.exception.SessionNoteFoundException;
import org.apache.zeppelin.server.JsonResponse;
import org.apache.zeppelin.service.AuthenticationService;
import org.apache.zeppelin.service.NoAuthenticationService;
import org.apache.zeppelin.service.SessionManagerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;
import java.util.List;

/**
 * Rest api endpoint for ZSession operations.
 */
@Path("/session")
@Produces("application/json")
@Singleton
public class SessionRestApi extends AbstractRestApi {

  private static final Logger LOGGER = LoggerFactory.getLogger(SessionRestApi.class);

  private final SessionManagerService sessionManagerService;

  /**
   * Compatibility constructor for embedders that instantiate the REST resource directly.
   *
   * <p>The injected constructor below supplies the request authentication service in production.
   * Direct legacy construction keeps the previous anonymous-mode behavior.</p>
   */
  public SessionRestApi(Notebook notebook, InterpreterSettingManager interpreterSettingManager,
      ZeppelinConfiguration zConf) {
    this(notebook, interpreterSettingManager, zConf, new NoAuthenticationService());
  }

  @Inject
  public SessionRestApi(Notebook notebook, InterpreterSettingManager interpreterSettingManager,
      ZeppelinConfiguration zConf, AuthenticationService authenticationService) {
    super(authenticationService);
    this.sessionManagerService =
        new SessionManagerService(notebook, interpreterSettingManager, zConf);
  }

  /**
   * List the caller's sessions, optionally filtered by interpreter.
   */
  @GET
  @ZeppelinApi
  public Response listSessions(@QueryParam("interpreter") String interpreter) {
    List<SessionInfo> sessionList =
        sessionManagerService.listSessions(interpreter, getServiceContext().getAutheInfo());
    return new JsonResponse<>(Response.Status.OK, sessionList).build();
  }

  /**
   * Create a session for this provided interpreter.
   *
   * @param interpreter
   * @return
   * @throws Exception
   */
  @POST
  @ZeppelinApi
  public Response createSession(@QueryParam("interpreter") String interpreter) throws Exception {
    LOGGER.info("Create new session for interpreter: {}", interpreter);
    SessionInfo sessionInfo =
        sessionManagerService.createSession(interpreter, getServiceContext().getAutheInfo());
    return new JsonResponse<>(Response.Status.OK, sessionInfo).build();
  }

  /**
   * Stop the session of the provided sessionId.
   *
   * @param sessionId
   * @return
   */
  @DELETE
  @Path("{sessionId}")
  @ZeppelinApi
  public Response stopSession(@PathParam("sessionId") String sessionId) {
    try {
      if (sessionManagerService.stopSession(sessionId, getServiceContext().getAutheInfo())) {
        return new JsonResponse<>(Response.Status.OK, sessionId).build();
      }
    } catch (Exception e) {
      return new JsonResponse<>(Response.Status.INTERNAL_SERVER_ERROR, e.getMessage()).build();
    }
    throw new SessionNoteFoundException(sessionId);
  }

  /**
   * Get session info for provided sessionId.
   */
  @GET
  @Path("{sessionId}")
  @ZeppelinApi
  public Response getSession(@PathParam("sessionId") String sessionId) {
    SessionInfo sessionInfo =
        sessionManagerService.getSessionInfo(sessionId, getServiceContext().getAutheInfo());
    if (sessionInfo == null) {
      throw new SessionNoteFoundException(sessionId);
    }
    return new JsonResponse<>(Response.Status.OK, "", sessionInfo).build();
  }
}
