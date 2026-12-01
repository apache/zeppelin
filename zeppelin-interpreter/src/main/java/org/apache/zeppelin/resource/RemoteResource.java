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
package org.apache.zeppelin.resource;

import com.google.gson.Gson;
import java.io.Serializable;
import org.apache.zeppelin.common.JsonSerializable;

/** Resource handle that retrieves data from another interpreter process. */
public class RemoteResource extends Resource implements JsonSerializable, Serializable {
  private static final Gson gson = new Gson();

  transient ResourcePoolConnector resourcePoolConnector;

  RemoteResource(ResourceId resourceId, Object r) {
    super(null, resourceId, r);
  }

  RemoteResource(ResourceId resourceId, boolean serializable, String className) {
    super(null, resourceId, serializable, className);
  }

  /**
   * @return a value from the data-only contract in {@link ResourcePool}, or null when the owner
   *         reports an actual null value
   * @throws RemoteResourceResponseException when the response type or size is unsupported
   */
  @Override
  public Object get() {
    if (isSerializable()) {
      Object o = resourcePoolConnector.readResource(getResourceId());
      return o;
    } else {
      throw new RemoteResourceResponseException(ResourceResponseErrors.UNAVAILABLE_MESSAGE);
    }
  }

  @Override
  public boolean isLocal() {
    return false;
  }

  public ResourcePoolConnector getResourcePoolConnector() {
    return resourcePoolConnector;
  }

  public void setResourcePoolConnector(ResourcePoolConnector resourcePoolConnector) {
    this.resourcePoolConnector = resourcePoolConnector;
  }

  /**
   * Call one of the parameter-free remote table operations documented by {@link ResourcePool}.
   * @param methodName {@code columns}, {@code rows}, {@code hasNext}, or {@code next}
   * @param paramTypes must be null or empty
   * @param params must be null or empty
   * @return a data-only return value, or null when the return value is null
   * @throws RemoteResourceResponseException when the response type or size is unsupported
   */
  @Override
  public Object invokeMethod(
      String methodName, Class [] paramTypes, Object [] params) {
    ResourceId resourceId = getResourceId();
    return resourcePoolConnector.invokeMethod(
        resourceId,
        methodName,
        paramTypes,
        params);
  }

  /**
   * Call one of the parameter-free remote table operations documented by {@link ResourcePool}
   * and save its return value as a resource.
   * @param methodName {@code columns}, {@code rows}, {@code hasNext}, or {@code next}
   * @param paramTypes must be null or empty
   * @param params must be null or empty
   * @param returnResourceName name of resource that return value will be saved
   * @return Resource that holds the return value
   * @throws RemoteResourceResponseException when the returned handle is invalid or unsupported
   */
  @Override
  public Resource invokeMethod(
      String methodName, Class [] paramTypes, Object [] params, String returnResourceName) {
    ResourceId resourceId = getResourceId();
    Resource resource = resourcePoolConnector.invokeMethod(
        resourceId,
        methodName,
        paramTypes,
        params,
        returnResourceName);
    try {
      return ResourceResponseMethodInvoker.requireExpectedReturnResource(
          resource, resourceId, returnResourceName);
    } catch (NoSuchMethodException e) {
      throw new RemoteResourceResponseException(ResourceResponseErrors.UNAVAILABLE_MESSAGE);
    }
  }

  public String toJson() {
    return gson.toJson(this);
  }

  public static RemoteResource fromJson(String json) {
    return gson.fromJson(json, RemoteResource.class);
  }
}
