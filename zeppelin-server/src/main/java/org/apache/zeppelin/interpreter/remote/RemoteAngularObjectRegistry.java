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

package org.apache.zeppelin.interpreter.remote;

import com.google.gson.Gson;
import org.apache.zeppelin.display.AngularObject;
import org.apache.zeppelin.display.AngularObjectRegistry;
import org.apache.zeppelin.display.AngularObjectRegistryListener;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import java.util.List;

/**
 * Proxy for AngularObjectRegistry that exists in remote interpreter process
 */
public class RemoteAngularObjectRegistry extends AngularObjectRegistry {
  private static final Gson GSON = new Gson();

  private ManagedInterpreterGroup interpreterGroup;

  public RemoteAngularObjectRegistry(String interpreterId,
                                     AngularObjectRegistryListener listener,
                                     ManagedInterpreterGroup interpreterGroup) {
    super(interpreterId, listener);
    this.interpreterGroup = interpreterGroup;
  }

  private RemoteInterpreterProcess getRemoteInterpreterProcess() {
    return interpreterGroup.getRemoteInterpreterProcess();
  }

  /**
   * When ZeppelinServer side code want to add angularObject to the registry,
   * this method should be used instead of add()
   * @param name
   * @param o
   * @param noteId
   * @return
   */
  public AngularObject addAndNotifyRemoteProcess(final String name,
                                                 final Object o,
                                                 final String noteId,
                                                 final String paragraphId) {

    return addAndNotifyRemoteProcess(name, o, noteId, paragraphId, true, false);
  }

  public AngularObject addAndNotifyRemoteProcess(final String name,
                                                 final Object o,
                                                 final String noteId,
                                                 final String paragraphId,
                                                 final boolean emit,
                                                 final boolean requireRunningProcess) {

    RemoteInterpreterProcess remoteInterpreterProcess = getRemoteInterpreterProcess();
    if (null == remoteInterpreterProcess || !remoteInterpreterProcess.isRunning()) {
      if (requireRunningProcess) {
        throw new IllegalStateException("Interpreter process is not running");
      }
      return super.add(name, o, noteId, paragraphId, emit);
    }

    remoteInterpreterProcess.callRemoteFunction(client -> {
      client.angularObjectAdd(name, noteId, paragraphId, GSON.toJson(o));
      return null;
    });

    return super.add(name, o, noteId, paragraphId, emit);

  }

  /**
   * When ZeppelinServer side code want to remove angularObject from the registry,
   * this method should be used instead of remove()
   * @param name
   * @param noteId
   * @param paragraphId
   * @return
   */
  public AngularObject removeAndNotifyRemoteProcess(final String name,
                                                    final String noteId,
                                                    final String paragraphId) {
    return removeAndNotifyRemoteProcess(name, noteId, paragraphId, true, false);
  }

  public AngularObject removeAndNotifyRemoteProcess(final String name,
                                                    final String noteId,
                                                    final String paragraphId,
                                                    final boolean emit,
                                                    final boolean requireRunningProcess) {
    RemoteInterpreterProcess remoteInterpreterProcess = getRemoteInterpreterProcess();
    if (remoteInterpreterProcess == null || !remoteInterpreterProcess.isRunning()) {
      if (requireRunningProcess) {
        throw new IllegalStateException("Interpreter process is not running");
      }
      return super.remove(name, noteId, paragraphId, emit);
    }
    remoteInterpreterProcess.callRemoteFunction(client -> {
      client.angularObjectRemove(name, noteId, paragraphId);
      return null;
    });

    return super.remove(name, noteId, paragraphId, emit);
  }

  /**
   * Update the remote value before changing the server mirror. A failed or stopped process cannot
   * leave the local registry and note mirror claiming a value that was never sent.
   */
  public AngularObject updateAndNotifyRemoteProcess(AngularObject angularObject, Object value) {
    if (!(angularObject instanceof RemoteAngularObject)) {
      throw new IllegalArgumentException("Angular object is not owned by the remote registry");
    }
    RemoteInterpreterProcess remoteInterpreterProcess = getRemoteInterpreterProcess();
    if (remoteInterpreterProcess == null || !remoteInterpreterProcess.isRunning()) {
      throw new IllegalStateException("Interpreter process is not running");
    }
    remoteInterpreterProcess.updateRemoteAngularObject(
        angularObject.getName(), angularObject.getNoteId(), angularObject.getParagraphId(), value);
    if (!updateIfCurrent(angularObject, value, false)) {
      throw new IllegalStateException("Angular object changed during remote update");
    }
    return angularObject;
  }

  @Override
  protected void setLocalValue(AngularObject angularObject, Object value, boolean emit) {
    ((RemoteAngularObject) angularObject).set(value, emit, false);
  }

  public void removeAllAndNotifyRemoteProcess(String noteId, String paragraphId) {
    List<AngularObject> all = getAll(noteId, paragraphId);
    for (AngularObject ao : all) {
      removeAndNotifyRemoteProcess(ao.getName(), noteId, paragraphId);
    }
  }

  @Override
  protected AngularObject createNewAngularObject(String name, Object o, String noteId, String
          paragraphId) {
    return new RemoteAngularObject(name, o, noteId, paragraphId, interpreterGroup,
        getAngularObjectListener());
  }
}
