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

package org.apache.zeppelin.shell.terminal;

import jakarta.websocket.server.ServerEndpointConfig;

import org.apache.zeppelin.shell.terminal.websocket.TerminalSessionConfigurator;
import org.apache.zeppelin.shell.terminal.websocket.TerminalSocket;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.HandlerCollection;
import org.eclipse.jetty.server.handler.ResourceHandler;
import org.eclipse.jetty.servlet.ServletContextHandler;

import org.eclipse.jetty.websocket.jakarta.server.config.JakartaWebSocketServletContainerInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URL;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

// Terminal service thread
public class TerminalThread extends Thread {
  private static final Logger LOGGER = LoggerFactory.getLogger(TerminalThread.class);

  private final Server jettyServer = new Server();
  private final CompletableFuture<Void> started = new CompletableFuture<>();
  private volatile boolean stopRequested;

  private final int port;
  private final String allowedOrigin;
  private final TerminalAuthorizationRegistry authorizationRegistry =
      new TerminalAuthorizationRegistry();

  public TerminalThread(int port, String allowedOrigin) {
    this.port = port;
    this.allowedOrigin = allowedOrigin;
  }

  @Override
  public void run() {
    try {
      ServerConnector connector = new ServerConnector(jettyServer);
      connector.setPort(port);
      jettyServer.addConnector(connector);

      ServletContextHandler context = new ServletContextHandler(ServletContextHandler.SESSIONS);
      context.setContextPath("/terminal/");

      // We look for a file, as ClassLoader.getResource() is not
      // designed to look for directories (we resolve the directory later)
      ClassLoader clazz = TerminalThread.class.getClassLoader();
      URL url = clazz.getResource("html");
      if (url == null) {
        throw new RuntimeException("Unable to find resource directory");
      }

      ResourceHandler resourceHandler = new ResourceHandler();
      // Resolve file to directory
      String webRootUri = url.toExternalForm();
      LOGGER.info("WebRoot is " + webRootUri);
      // debug
      // webRootUri = "/home/hadoop/zeppelin-current/interpreter/sh";
      resourceHandler.setResourceBase(webRootUri);

      HandlerCollection handlers = new HandlerCollection(context, resourceHandler);
      jettyServer.setHandler(handlers);

      JakartaWebSocketServletContainerInitializer.configure(context,
          (servletContext, container) -> {
            ServerEndpointConfig endpointConfig =
                ServerEndpointConfig.Builder.create(TerminalSocket.class, "/")
                    .configurator(new TerminalSessionConfigurator(allowedOrigin))
                    .build();
            endpointConfig.getUserProperties()
                .put(TerminalSocket.AUTHORIZATION_REGISTRY_PROPERTY, authorizationRegistry);
            container.addEndpoint(endpointConfig);
          });
      jettyServer.start();
      started.complete(null);
      if (stopRequested) {
        jettyServer.stop();
      }
      jettyServer.join();
    } catch (Exception e) {
      started.completeExceptionally(e);
      LOGGER.error("Unable to run terminal server", e);
    }
  }

  public boolean awaitStartup() throws InterruptedException {
    try {
      started.get(60, TimeUnit.SECONDS);
      return isRunning();
    } catch (ExecutionException | TimeoutException e) {
      LOGGER.warn("Terminal server did not start", e);
      return false;
    }
  }

  public TerminalAuthorizationRegistry getAuthorizationRegistry() {
    return authorizationRegistry;
  }

  public boolean isRunning() {
    return jettyServer.isStarted();
  }

  public void stopRunning() {
    stopRequested = true;
    if (!started.isDone()) {
      return;
    }
    try {
      jettyServer.stop();
    } catch (Exception e) {
      LOGGER.error(e.getMessage(), e);
    }
    LOGGER.info("stop TerminalThread");
  }
}
