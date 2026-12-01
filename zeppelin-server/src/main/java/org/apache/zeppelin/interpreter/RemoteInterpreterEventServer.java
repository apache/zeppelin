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

import static org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars
    .ZEPPELIN_INTERPRETER_OUTPUT_EVENTS_PER_BATCH;
import static org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars
    .ZEPPELIN_INTERPRETER_OUTPUT_WORKER_COUNT;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import org.apache.commons.io.FileUtils;
import org.apache.thrift.TException;
import org.apache.thrift.server.TThreadPoolServer;
import org.apache.thrift.transport.TServerSocket;
import org.apache.thrift.transport.TTransportException;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.display.AngularObject;
import org.apache.zeppelin.interpreter.remote.AppendOutputRunner;
import org.apache.zeppelin.interpreter.remote.InvokeResourceMethodEventMessage;
import org.apache.zeppelin.interpreter.remote.ParagraphOutputDispatcher;
import org.apache.zeppelin.interpreter.remote.RemoteAngularObject;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcessListener;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterUtils;
import org.apache.zeppelin.interpreter.thrift.InterpreterRPCException;
import org.apache.zeppelin.interpreter.thrift.LibraryMetadata;
import org.apache.zeppelin.interpreter.thrift.ParagraphInfo;
import org.apache.zeppelin.interpreter.thrift.RegisterInfo;
import org.apache.zeppelin.interpreter.thrift.OutputAppendEvent;
import org.apache.zeppelin.interpreter.thrift.OutputUpdateAllEvent;
import org.apache.zeppelin.interpreter.thrift.OutputUpdateEvent;
import org.apache.zeppelin.interpreter.thrift.RemoteInterpreterEventService;
import org.apache.zeppelin.interpreter.thrift.RemoteInterpreterResultMessage;
import org.apache.zeppelin.interpreter.thrift.RunParagraphsEvent;
import org.apache.zeppelin.interpreter.thrift.WebUrlInfo;
import org.apache.zeppelin.resource.RemoteResource;
import org.apache.zeppelin.resource.Resource;
import org.apache.zeppelin.resource.ResourceId;
import org.apache.zeppelin.resource.ResourcePool;
import org.apache.zeppelin.resource.ResourceResponseErrors;
import org.apache.zeppelin.resource.ResourceResponseDeserializer;
import org.apache.zeppelin.resource.ResourceResponseLimits;
import org.apache.zeppelin.resource.ResourceResponseMethodInvoker;
import org.apache.zeppelin.resource.ResourceResponseServerProcessor;
import org.apache.zeppelin.resource.ResourceResponseSerializer;
import org.apache.zeppelin.resource.ResourceSet;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

public class RemoteInterpreterEventServer implements RemoteInterpreterEventService.Iface {

  private static final Logger LOGGER = LoggerFactory.getLogger(RemoteInterpreterEventServer.class);
  private static final Gson GSON = new Gson();

  private int port;
  private String host;
  private ZeppelinConfiguration zConf;
  private TThreadPoolServer thriftServer;
  private InterpreterSettingManager interpreterSettingManager;

  private final ScheduledExecutorService appendService =
      Executors.newSingleThreadScheduledExecutor();
  private ScheduledFuture<?> appendFuture;
  private final ParagraphOutputDispatcher outputDispatcher;
  private final RemoteInterpreterProcessListener listener;

  public RemoteInterpreterEventServer(ZeppelinConfiguration zConf,
                                      InterpreterSettingManager interpreterSettingManager) {
    this.zConf = zConf;
    this.interpreterSettingManager = interpreterSettingManager;
    this.listener = interpreterSettingManager.getRemoteInterpreterProcessListener();
    this.outputDispatcher = new ParagraphOutputDispatcher(listener,
        zConf.getInt(ZEPPELIN_INTERPRETER_OUTPUT_WORKER_COUNT),
        zConf.getInt(ZEPPELIN_INTERPRETER_OUTPUT_EVENTS_PER_BATCH));
  }

  public void start() throws IOException {
    Thread startingThread = new Thread() {
      @Override
      public void run() {
        try (TServerSocket tSocket = new TServerSocket(zConf.getZeppelinServerRpcPort().orElse(
            RemoteInterpreterUtils.findAvailablePort(zConf.getZeppelinServerRPCPortRange())))
        ) {
          port = tSocket.getServerSocket().getLocalPort();
          host = RemoteInterpreterUtils.findAvailableHostAddress();
          LOGGER.info("InterpreterEventServer is starting at {}:{}", host, port);
          ResourceResponseServerProcessor<RemoteInterpreterEventServer> processor =
              new ResourceResponseServerProcessor<>(RemoteInterpreterEventServer.this);
          thriftServer = new TThreadPoolServer(
              new TThreadPoolServer.Args(tSocket).processor(processor));
          thriftServer.serve();
        } catch (IOException | TTransportException e ) {
          throw new RuntimeException("Fail to create TServerSocket", e);
        }
        LOGGER.info("ThriftServer-Thread finished");
      }
    };
    startingThread.start();
    long start = System.currentTimeMillis();
    while ((System.currentTimeMillis() - start) < 30 * 1000) {
      if (thriftServer != null && thriftServer.isServing()) {
        break;
      }
      try {
        Thread.sleep(500);
      } catch (InterruptedException e) {
        throw new IOException(e);
      }
    }

    if (thriftServer != null && !thriftServer.isServing()) {
      throw new IOException("Fail to start InterpreterEventServer in 30 seconds.");
    }
    LOGGER.info("RemoteInterpreterEventServer is started");

    appendFuture = appendService.scheduleWithFixedDelay(
        outputDispatcher::flush, 0, AppendOutputRunner.BUFFER_TIME_MS, TimeUnit.MILLISECONDS);
  }

  public void stop() {
    if (thriftServer != null) {
      thriftServer.stop();
    }
    if (appendFuture != null) {
      appendFuture.cancel(true);
    }
    appendService.shutdownNow();
    outputDispatcher.close();
    LOGGER.info("RemoteInterpreterEventServer is stopped");
  }


  public int getPort() {
    return port;
  }

  public String getHost() {
    return host;
  }

  @Override
  public void registerInterpreterProcess(RegisterInfo registerInfo) throws InterpreterRPCException, TException {
    InterpreterGroup interpreterGroup =
        interpreterSettingManager.getInterpreterGroupById(registerInfo.getInterpreterGroupId());
    if (interpreterGroup == null) {
      LOGGER.warn("Unable to register interpreter process, because no such interpreterGroup: {}",
              registerInfo.getInterpreterGroupId());
      return;
    }
    RemoteInterpreterProcess interpreterProcess =
        ((ManagedInterpreterGroup) interpreterGroup).getInterpreterProcess();
    if (interpreterProcess == null) {
      LOGGER.warn("Unable to register interpreter process, because no interpreter process associated with " +
              "interpreterGroup: {}", registerInfo.getInterpreterGroupId());
      return;
    }
    LOGGER.info("Register interpreter process: {}:{}, interpreterGroup: {}",
            registerInfo.getHost(), registerInfo.getPort(), registerInfo.getInterpreterGroupId());
    interpreterProcess.processStarted(registerInfo.port, registerInfo.host);
  }

  @Override
  public void unRegisterInterpreterProcess(String intpGroupId) throws InterpreterRPCException, TException {
    LOGGER.info("Unregister interpreter process: {}", intpGroupId);
    InterpreterGroup interpreterGroup =
            interpreterSettingManager.getInterpreterGroupById(intpGroupId);
    if (interpreterGroup == null) {
      LOGGER.warn("Unable to unregister interpreter process because no such interpreterGroup: {}",
              intpGroupId);
      return;
    }
    // Close RemoteInterpreter when RemoteInterpreterServer already timeout.
    // Otherwise the ProgressBar will be missing when rerun after the RemoteInterpreterServer timeout
    // and old RemoteInterpreterGroups will always alive after GC.
    interpreterGroup.close();
    interpreterSettingManager.removeInterpreterGroup(intpGroupId);
  }

  @Override
  public void sendWebUrl(WebUrlInfo weburlInfo) throws InterpreterRPCException, TException {
    InterpreterGroup interpreterGroup =
            interpreterSettingManager.getInterpreterGroupById(weburlInfo.getInterpreterGroupId());
    if (interpreterGroup == null) {
      LOGGER.warn("Unable to sendWebUrl, because no such interpreterGroup: {}",
              weburlInfo.getInterpreterGroupId());
      return;
    }
    interpreterGroup.setWebUrl(weburlInfo.getWeburl());
  }

  @Override
  public void appendOutput(OutputAppendEvent event) throws InterpreterRPCException, TException {
    try {
      outputDispatcher.appendOutput(event.getNoteId(), event.getParagraphId(), event.getIndex(),
          event.getExecutionOwner(), event.getData());
    } catch (IllegalStateException e) {
      throw new InterpreterRPCException(e.toString());
    }
  }

  @Override
  public void updateOutput(OutputUpdateEvent event) throws InterpreterRPCException, TException {
    // Complete replacements before the interpreter can publish its terminal result.
    awaitOutput(event.getNoteId(), () -> outputDispatcher.updateOutput(
        event.getNoteId(), event.getParagraphId(), event.getIndex(),
        event.getExecutionOwner(), InterpreterResult.Type.valueOf(event.getType()),
        event.getData()));
  }

  @Override
  public void updateAllOutput(OutputUpdateAllEvent event) throws InterpreterRPCException, TException {
    List<InterpreterResultMessage> messages = new ArrayList<>();
    for (RemoteInterpreterResultMessage message : event.getMsg()) {
      messages.add(new InterpreterResultMessage(
          InterpreterResult.Type.valueOf(message.getType()), message.getData()));
    }
    awaitOutput(event.getNoteId(), () -> outputDispatcher.updateAllOutput(
        event.getNoteId(), event.getParagraphId(), event.getExecutionOwner(), messages));
  }

  @Override
  public void checkpointOutput(String noteId, String paragraphId) throws InterpreterRPCException, TException {
    awaitOutput(noteId, () -> outputDispatcher.checkpointOutput(noteId, paragraphId));
  }

  private void awaitOutput(String noteId, Supplier<Future<Void>> submission)
      throws InterpreterRPCException {
    try {
      submission.get().get();
    } catch (InterruptedException e) {
      // Interrupting this RPC wait does not cancel output already accepted by the dispatcher.
      Thread.currentThread().interrupt();
      throw new InterpreterRPCException("Interrupted while waiting for output: " + noteId);
    } catch (ExecutionException e) {
      throw new InterpreterRPCException("Failed to process output for note " + noteId
          + ": " + e.getCause());
    } catch (IllegalStateException e) {
      throw new InterpreterRPCException(e.toString());
    }
  }

  @Override
  public void runParagraphs(RunParagraphsEvent event) throws InterpreterRPCException, TException {
    try {
      listener.runParagraphs(event.getNoteId(), event.getParagraphIndices(),
          event.getParagraphIds(), event.getCurParagraphId());
      if (InterpreterContext.get() != null) {
        LOGGER.info("complete runParagraphs.{} {}", InterpreterContext.get().getParagraphId(), event);
      } else {
        LOGGER.info("complete runParagraphs.{}", event);
      }
    } catch (IOException e) {
      throw new InterpreterRPCException(e.toString());
    }
  }

  @Override
  public void addAngularObject(String intpGroupId, String json) throws InterpreterRPCException, TException {
    LOGGER.debug("Add AngularObject, interpreterGroupId: {}, json: {}", intpGroupId, json);
    AngularObject<?> angularObject = AngularObject.fromJson(json);
    InterpreterGroup interpreterGroup =
        interpreterSettingManager.getInterpreterGroupById(intpGroupId);
    if (interpreterGroup == null) {
      LOGGER.warn("Invalid InterpreterGroupId: {}", intpGroupId);
      return;
    }
    interpreterGroup.getAngularObjectRegistry().add(angularObject.getName(),
        angularObject.get(), angularObject.getNoteId(), angularObject.getParagraphId());

    if (angularObject.getNoteId() != null) {
      try {
        interpreterSettingManager.getNotebook().processNote(angularObject.getNoteId(),
          note -> {
            if (note != null) {
              note.addOrUpdateAngularObject(intpGroupId, angularObject);
              interpreterSettingManager.getNotebook().saveNote(note, AuthenticationInfo.ANONYMOUS);
            }
            return null;
          });
      } catch (IOException e) {
        LOGGER.error("Fail to get note: {}", angularObject.getNoteId());
      }
    }
  }

  @Override
  public void updateAngularObject(String intpGroupId, String json) throws InterpreterRPCException, TException {
    AngularObject<?> angularObject = AngularObject.fromJson(json);
    InterpreterGroup interpreterGroup =
        interpreterSettingManager.getInterpreterGroupById(intpGroupId);
    if (interpreterGroup == null) {
      throw new InterpreterRPCException("Invalid InterpreterGroupId: " + intpGroupId);
    }
    AngularObject localAngularObject = interpreterGroup.getAngularObjectRegistry().get(
        angularObject.getName(), angularObject.getNoteId(), angularObject.getParagraphId());
    if (localAngularObject instanceof RemoteAngularObject) {
      // to avoid ping-pong loop
      ((RemoteAngularObject) localAngularObject).set(
          angularObject.get(), true, false);
    } else {
      localAngularObject.set(angularObject.get());
    }

    if (angularObject.getNoteId() != null) {
      try {
        interpreterSettingManager.getNotebook().processNote(angularObject.getNoteId(),
            note -> {
              if (note != null) {
                note.addOrUpdateAngularObject(intpGroupId, angularObject);
                interpreterSettingManager.getNotebook().saveNote(note, AuthenticationInfo.ANONYMOUS);
              }
              return null;
            });
      } catch (IOException e) {
        LOGGER.error("Fail to get note: {}", angularObject.getNoteId());
      }
    }
  }

  @Override
  public void removeAngularObject(String intpGroupId,
                                  String noteId,
                                  String paragraphId,
                                  String name) throws InterpreterRPCException, TException {
    InterpreterGroup interpreterGroup =
        interpreterSettingManager.getInterpreterGroupById(intpGroupId);
    if (interpreterGroup == null) {
      throw new InterpreterRPCException("Invalid InterpreterGroupId: " + intpGroupId);
    }
    interpreterGroup.getAngularObjectRegistry().remove(name, noteId, paragraphId);

    if (noteId != null) {
      try {
        interpreterSettingManager.getNotebook().processNote(noteId,
          note -> {
            if (note == null) {
              throw new IOException("Fail to get note: " + noteId);
            }
            note.deleteAngularObject(intpGroupId, noteId, paragraphId, name);
            return null;
          });
      } catch (IOException e) {
        LOGGER.warn("Fail to removeAngularObject of note: {}", noteId, e);
      }
    }
  }

  @Override
  public void sendParagraphInfo(String intpGroupId, String json) throws InterpreterRPCException, TException {
    InterpreterGroup interpreterGroup =
        interpreterSettingManager.getInterpreterGroupById(intpGroupId);
    if (interpreterGroup == null) {
      throw new InterpreterRPCException("Invalid InterpreterGroupId: " + intpGroupId);
    }

    Map<String, String> paraInfos = GSON.fromJson(json,
        new TypeToken<Map<String, String>>() {
        }.getType());
    String noteId = paraInfos.get("noteId");
    String paraId = paraInfos.get("paraId");
    String settingId = ((ManagedInterpreterGroup) interpreterGroup).getInterpreterSetting().getId();
    if (noteId != null && paraId != null && settingId != null) {
      listener.onParaInfosReceived(noteId, paraId, settingId, paraInfos);
    }
  }

  @Override
  public List<String> getAllResources(String intpGroupId) throws InterpreterRPCException, TException {
    ResourceSet resourceSet = getAllResourcePoolExcept(intpGroupId);
    List<String> resourceList = new LinkedList<>();
    for (Resource r : resourceSet) {
      resourceList.add(r.toJson());
    }
    return resourceList;
  }

  @Override
  public ByteBuffer getResource(String resourceIdJson) throws InterpreterRPCException, TException {
    ResourceId resourceId = ResourceId.fromJson(resourceIdJson);
    Object o = getResource(resourceId);
    return serializeResourceResponse(o);
  }

  /**
   *
   * @param intpGroupId caller interpreter group id
   * @param invokeMethodJson invoke information
   * @return
   * @throws TException
   */
  @Override
  public ByteBuffer invokeMethod(String intpGroupId, String invokeMethodJson)
          throws InterpreterRPCException, TException {
    InvokeResourceMethodEventMessage invokeMethodMessage =
        InvokeResourceMethodEventMessage.fromJson(invokeMethodJson);
    Object ret = invokeResourceMethod(intpGroupId, invokeMethodMessage);
    return serializeResourceResponse(ret);
  }

  @Override
  public List<ParagraphInfo> getParagraphList(String user, String noteId)
          throws InterpreterRPCException, TException {
    LOGGER.info("get paragraph list from remote interpreter noteId: {}, user = {}",noteId, user);

    if (user != null && noteId != null) {
      List<ParagraphInfo> paragraphInfos = null;
      try {
        paragraphInfos = listener.getParagraphList(user, noteId);
      } catch (IOException e) {
       throw new InterpreterRPCException(e.toString());
      }
      return paragraphInfos;
    } else {
      LOGGER.error("user or noteId is null!");
      return Collections.emptyList();
    }
  }

  private Object invokeResourceMethod(String intpGroupId,
                                      final InvokeResourceMethodEventMessage message)
      throws InterpreterRPCException {
    if (message == null || message.resourceId == null
        || message.resourceId.getResourcePoolId() == null
        || message.resourceId.getName() == null) {
      LOGGER.error("Local resource method target rejected");
      throw ResourceResponseErrors.unavailable();
    }
    final ResourceId resourceId = message.resourceId;
    ManagedInterpreterGroup intpGroup =
        interpreterSettingManager.getInterpreterGroupById(resourceId.getResourcePoolId());
    if (intpGroup == null) {
      return null;
    }

    RemoteInterpreterProcess remoteInterpreterProcess = intpGroup.getRemoteInterpreterProcess();
    if (remoteInterpreterProcess == null) {
      ResourcePool localPool = intpGroup.getResourcePool();
      if (localPool != null) {
        if (!resourceId.getResourcePoolId().equals(localPool.id())) {
          LOGGER.error("Local resource method target rejected");
          throw ResourceResponseErrors.unavailable();
        }
        Resource res = localPool.get(
            resourceId.getNoteId(), resourceId.getParagraphId(), resourceId.getName());
        if (res != null) {
          try {
            if (!resourceId.equals(res.getResourceId())) {
              LOGGER.error("Local resource method target rejected");
              throw ResourceResponseErrors.unavailable();
            }
            Object target = res.get();
            if (target == null) {
              LOGGER.error("Unable to invoke a method on a null local resource");
              return null;
            }
            Object result = ResourceResponseMethodInvoker.invokeWithTypeNames(
                target, message.methodName, message.paramClassnames, message.params);
            if (message.shouldPutResultIntoResourcePool()) {
              localPool.put(
                  resourceId.getNoteId(), resourceId.getParagraphId(),
                  message.returnResourceName, result);
              return requireExpectedReturnResource(localPool.get(
                  resourceId.getNoteId(), resourceId.getParagraphId(),
                  message.returnResourceName), message);
            }
            return result;
          } catch (Exception e) {
            LOGGER.error("Local resource method invocation failed");
            throw ResourceResponseErrors.unavailable();
          }
        } else {
          // object is null. can't invoke any method
          LOGGER.error("Unable to invoke a method on a null local resource");
          return null;
        }
      } else {
        LOGGER.error("no resource pool");
        return null;
      }
    } else if (remoteInterpreterProcess.isRunning()) {
      try (ResourceResponseLimits.Permit ignored = ResourceResponseLimits.acquire()) {
        ByteBuffer res = remoteInterpreterProcess.callResourceResponseFunction(client ->
                client.resourceInvokeMethod(
                    resourceId.getNoteId(),
                    resourceId.getParagraphId(),
                    resourceId.getName(),
                    message.toJson()));

        Object response = readRemoteResourceResponse(res);
        return message.shouldPutResultIntoResourcePool()
            ? requireExpectedReturnResource(response, message) : response;
      } catch (IOException e) {
        LOGGER.warn("Remote resource method response slot unavailable");
        throw ResourceResponseErrors.unavailable();
      } catch (RuntimeException e) {
        LOGGER.warn("Remote resource method response failed");
        throw ResourceResponseErrors.unavailable();
      }
    }
    return null;
  }

  private Object getResource(final ResourceId resourceId) throws InterpreterRPCException {
    if (resourceId == null || resourceId.getResourcePoolId() == null
        || resourceId.getName() == null) {
      LOGGER.error("Local resource target rejected");
      throw ResourceResponseErrors.unavailable();
    }
    ManagedInterpreterGroup intpGroup = interpreterSettingManager
        .getInterpreterGroupById(resourceId.getResourcePoolId());
    if (intpGroup == null) {
      return null;
    }
    RemoteInterpreterProcess remoteInterpreterProcess = intpGroup.getRemoteInterpreterProcess();
    if (remoteInterpreterProcess == null) {
      ResourcePool localPool = intpGroup.getResourcePool();
      if (localPool == null) {
        return null;
      }
      if (!resourceId.getResourcePoolId().equals(localPool.id())) {
        LOGGER.error("Local resource target rejected");
        throw ResourceResponseErrors.unavailable();
      }
      Resource local = localPool.get(
          resourceId.getNoteId(), resourceId.getParagraphId(), resourceId.getName());
      if (local == null) {
        return null;
      }
      if (!resourceId.equals(local.getResourceId())) {
        LOGGER.error("Local resource target rejected");
        throw ResourceResponseErrors.unavailable();
      }
      return local.get();
    }
    try (ResourceResponseLimits.Permit ignored = ResourceResponseLimits.acquire()) {
      ByteBuffer buffer = remoteInterpreterProcess.callResourceResponseFunction(client ->
              client.resourceGet(
                  resourceId.getNoteId(),
                  resourceId.getParagraphId(),
                  resourceId.getName()));

      return readRemoteResourceResponse(buffer);
    } catch (IOException e) {
      LOGGER.warn("Remote resource response slot unavailable");
      throw ResourceResponseErrors.unavailable();
    } catch (RuntimeException e) {
      LOGGER.warn("Remote resource response failed");
      throw ResourceResponseErrors.unavailable();
    }
  }

  private Resource requireExpectedReturnResource(
      Object response, InvokeResourceMethodEventMessage message)
      throws InterpreterRPCException {
    if (!(response instanceof Resource)) {
      LOGGER.error("Remote resource result handle rejected");
      throw ResourceResponseErrors.unavailable();
    }
    try {
      return ResourceResponseMethodInvoker.requireExpectedReturnResource(
          (Resource) response, message.resourceId, message.returnResourceName);
    } catch (NoSuchMethodException e) {
      LOGGER.error("Remote resource result handle rejected");
      throw ResourceResponseErrors.unavailable();
    }
  }

  private Object readRemoteResourceResponse(ByteBuffer response) throws InterpreterRPCException {
    try {
      return ResourceResponseDeserializer.deserializeResourceResponse(response);
    } catch (IOException | ClassNotFoundException | RuntimeException e) {
      LOGGER.warn("Remote resource response validation failed");
      throw ResourceResponseErrors.unavailable();
    }
  }

  private ByteBuffer serializeResourceResponse(Object value) throws InterpreterRPCException {
    try {
      return ResourceResponseSerializer.serializeResourceResponse(value);
    } catch (IOException | RuntimeException e) {
      LOGGER.error("Remote resource response serialization failed");
      throw ResourceResponseErrors.unavailable();
    }
  }

  private ResourceSet getAllResourcePoolExcept(String interpreterGroupId) {
    ResourceSet resourceSet = new ResourceSet();
    for (ManagedInterpreterGroup intpGroup : interpreterSettingManager.getAllInterpreterGroup()) {
      if (intpGroup.getId().equals(interpreterGroupId)) {
        continue;
      }

      RemoteInterpreterProcess remoteInterpreterProcess = intpGroup.getRemoteInterpreterProcess();
      if (remoteInterpreterProcess == null) {
        ResourcePool localPool = intpGroup.getResourcePool();
        if (localPool != null) {
          resourceSet.addAll(localPool.getAll());
        }
      } else if (remoteInterpreterProcess.isRunning()) {
        List<String> resourceList = remoteInterpreterProcess.callRemoteFunction(
                client -> client.resourcePoolGetAll());
        for (String res : resourceList) {
          resourceSet.add(RemoteResource.fromJson(res));
        }
      }
    }
    return resourceSet;
  }

  @Override
  public void updateParagraphConfig(String noteId,
                                    String paragraphId,
                                    Map<String, String> config)
          throws InterpreterRPCException, TException {
    try {
      LOGGER.info("Update paragraph config");
      interpreterSettingManager.getNotebook().processNote(noteId,
          note -> {
            note.getParagraph(paragraphId).updateConfig(config);
            interpreterSettingManager.getNotebook().saveNote(note, AuthenticationInfo.ANONYMOUS);
            return null;
          });
    } catch (Exception e) {
      LOGGER.error("Fail to updateParagraphConfig", e);
    }

  }

  @Override
  public List<LibraryMetadata> getAllLibraryMetadatas(String interpreter) throws TException {
    Optional<Path> interpreterLocalRepo = resolveInterpreterRepository(interpreter);
    if (interpreterLocalRepo.isEmpty()) {
      LOGGER.warn("Unable to resolve local repository for requested interpreter");
      return Collections.emptyList();
    }

    Path repository = interpreterLocalRepo.get();
    List<LibraryMetadata> metaDatas = new ArrayList<>();
    try (DirectoryStream<Path> libraries =
             Files.newDirectoryStream(repository, "*.jar")) {
      for (Path entry : libraries) {
        Optional<Path> library = resolveLibrary(repository, entry.getFileName().toString());
        if (library.isEmpty()) {
          continue;
        }

        Path libraryPath = library.get();
        try {
          metaDatas.add(new LibraryMetadata(
              libraryPath.getFileName().toString(),
              FileUtils.checksumCRC32(libraryPath.toFile())));
        } catch (IOException e) {
          LOGGER.warn("Unable to calculate interpreter library checksum", e);
        }
      }
    } catch (IOException e) {
      LOGGER.warn("Unable to list libraries for requested interpreter", e);
    }
    return metaDatas;
  }


  @Override
  public ByteBuffer getLibrary(String interpreter, String libraryName) throws TException {
    Optional<Path> library = resolveInterpreterRepository(interpreter)
        .flatMap(repository -> resolveLibrary(repository, libraryName));
    if (library.isEmpty()) {
      LOGGER.warn("Unable to resolve requested interpreter library");
      return null;
    }

    try {
      return ByteBuffer.wrap(Files.readAllBytes(library.get()));
    } catch (IOException e) {
      LOGGER.error("Unable to read requested interpreter library", e);
    }
    return null;
  }

  private Optional<Path> resolveInterpreterRepository(String interpreter) {
    if (interpreter == null || interpreter.isBlank()) {
      return Optional.empty();
    }

    try {
      InterpreterSetting interpreterSetting =
          interpreterSettingManager.getInterpreterSettingByName(interpreter);
      if (interpreterSetting == null || interpreterSetting.getId() == null) {
        return Optional.empty();
      }

      Path repositoryName = Path.of(interpreterSetting.getId());
      if (repositoryName.isAbsolute() || repositoryName.getNameCount() != 1) {
        return Optional.empty();
      }

      Path repositoryRoot = Path.of(
          zConf.getAbsoluteDir(ZeppelinConfiguration.ConfVars.ZEPPELIN_DEP_LOCALREPO))
          .toRealPath();
      Path interpreterRepository = repositoryRoot.resolve(repositoryName).normalize();
      if (!repositoryRoot.equals(interpreterRepository.getParent())
          || !Files.isDirectory(interpreterRepository, LinkOption.NOFOLLOW_LINKS)) {
        return Optional.empty();
      }

      Path realInterpreterRepository = interpreterRepository.toRealPath();
      if (!repositoryRoot.equals(realInterpreterRepository.getParent())) {
        return Optional.empty();
      }
      return Optional.of(realInterpreterRepository);
    } catch (IOException | InvalidPathException e) {
      LOGGER.debug("Unable to resolve interpreter repository", e);
      return Optional.empty();
    }
  }

  private Optional<Path> resolveLibrary(Path interpreterRepository, String libraryName) {
    if (libraryName == null || !libraryName.endsWith(".jar")) {
      return Optional.empty();
    }

    try {
      Path libraryPath = Path.of(libraryName);
      if (libraryPath.isAbsolute() || libraryPath.getNameCount() != 1) {
        return Optional.empty();
      }

      Path library = interpreterRepository.resolve(libraryPath).normalize();
      if (!interpreterRepository.equals(library.getParent())
          || !Files.isRegularFile(library, LinkOption.NOFOLLOW_LINKS)) {
        return Optional.empty();
      }

      Path realLibrary = library.toRealPath();
      if (!interpreterRepository.equals(realLibrary.getParent())) {
        return Optional.empty();
      }
      return Optional.of(realLibrary);
    } catch (IOException | InvalidPathException e) {
      LOGGER.debug("Unable to resolve interpreter library", e);
      return Optional.empty();
    }
  }

}
