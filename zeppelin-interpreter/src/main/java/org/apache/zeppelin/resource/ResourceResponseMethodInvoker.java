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

import org.apache.zeppelin.tabledata.TableData;

import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.Objects;

/** Invokes the explicit, parameter-free operations exposed by remote data resources. */
public final class ResourceResponseMethodInvoker {
  private ResourceResponseMethodInvoker() {
  }

  public static Object invoke(
      Object target, String methodName, Class<?>[] parameterTypes, Object[] parameters)
      throws ReflectiveOperationException {
    int parameterCount = parameterTypes == null ? 0 : parameterTypes.length;
    return invoke(target, methodName, parameterCount, parameters);
  }

  public static Object invokeWithTypeNames(
      Object target, String methodName, String[] parameterTypeNames, Object[] parameters)
      throws ReflectiveOperationException {
    int parameterCount = parameterTypeNames == null ? 0 : parameterTypeNames.length;
    return invoke(target, methodName, parameterCount, parameters);
  }

  /** Requires a resource-returning operation to return only its exact declared result handle. */
  public static Resource requireExpectedReturnResource(
      Resource returned, ResourceId target, String returnResourceName)
      throws NoSuchMethodException {
    if (returned == null || returned.getResourceId() == null || target == null
        || returnResourceName == null) {
      throw new NoSuchMethodException("Unexpected remote resource result handle");
    }
    ResourceId actual = returned.getResourceId();
    if (!Objects.equals(target.getResourcePoolId(), actual.getResourcePoolId())
        || !Objects.equals(target.getNoteId(), actual.getNoteId())
        || !Objects.equals(target.getParagraphId(), actual.getParagraphId())
        || !Objects.equals(returnResourceName, actual.getName())) {
      throw new NoSuchMethodException("Unexpected remote resource result handle");
    }
    return returned;
  }

  private static Object invoke(
      Object target, String methodName, int parameterCount, Object[] parameters)
      throws ReflectiveOperationException {
    if (target == null || methodName == null
        || parameterCount != 0
        || (parameters != null && parameters.length != 0)) {
      throw new NoSuchMethodException("Unsupported remote resource operation");
    }
    Method method = resolve(target, methodName);
    return method.invoke(target);
  }

  private static Method resolve(Object target, String methodName)
      throws NoSuchMethodException {
    if (target instanceof TableData) {
      if ("columns".equals(methodName) || "rows".equals(methodName)) {
        return TableData.class.getMethod(methodName);
      }
    }
    if (target instanceof Iterator) {
      if ("hasNext".equals(methodName) || "next".equals(methodName)) {
        return Iterator.class.getMethod(methodName);
      }
    }
    throw new NoSuchMethodException("Unsupported remote resource operation");
  }
}
