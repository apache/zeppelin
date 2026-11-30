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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;

/** Invokes a remote resource method through an accessible public declaration. */
public final class ResourceResponseMethodInvoker {
  private ResourceResponseMethodInvoker() {
  }

  public static Object invoke(
      Object target, String methodName, Class<?>[] parameterTypes, Object[] parameters)
      throws ReflectiveOperationException {
    Class<?>[] types = parameterTypes == null ? new Class<?>[0] : parameterTypes;
    Method method = resolve(target.getClass(), methodName, types);
    return method.invoke(target, parameters);
  }

  private static Method resolve(Class<?> targetClass, String methodName, Class<?>[] parameterTypes)
      throws NoSuchMethodException {
    Method targetMethod = targetClass.getMethod(methodName, parameterTypes);
    if (hasPublicDeclaration(targetMethod)) {
      return targetMethod;
    }

    for (Class<?> type = targetClass.getSuperclass(); type != null; type = type.getSuperclass()) {
      if (!Modifier.isPublic(type.getModifiers())) {
        continue;
      }
      try {
        Method method = type.getMethod(methodName, parameterTypes);
        if (hasPublicDeclaration(method)) {
          return method;
        }
      } catch (NoSuchMethodException ignored) {
        // Continue with the public interface graph.
      }
    }

    Method interfaceMethod = findPublicInterfaceMethod(
        targetClass, methodName, parameterTypes, new HashSet<>());
    if (interfaceMethod != null) {
      return interfaceMethod;
    }
    throw new NoSuchMethodException("No callable public resource method");
  }

  private static Method findPublicInterfaceMethod(
      Class<?> type, String methodName, Class<?>[] parameterTypes, Set<Class<?>> visited) {
    for (Class<?> interfaceType : type.getInterfaces()) {
      if (!visited.add(interfaceType)) {
        continue;
      }
      if (Modifier.isPublic(interfaceType.getModifiers())) {
        try {
          Method method = interfaceType.getMethod(methodName, parameterTypes);
          if (hasPublicDeclaration(method)) {
            return method;
          }
        } catch (NoSuchMethodException ignored) {
          // Search inherited interfaces below.
        }
      }
      Method inherited = findPublicInterfaceMethod(
          interfaceType, methodName, parameterTypes, visited);
      if (inherited != null) {
        return inherited;
      }
    }
    Class<?> superclass = type.getSuperclass();
    return superclass == null ? null : findPublicInterfaceMethod(
        superclass, methodName, parameterTypes, visited);
  }

  private static boolean hasPublicDeclaration(Method method) {
    return Modifier.isPublic(method.getModifiers())
        && Modifier.isPublic(method.getDeclaringClass().getModifiers());
  }
}
