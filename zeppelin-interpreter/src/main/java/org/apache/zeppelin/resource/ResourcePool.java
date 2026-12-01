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

/**
 * Interface for ResourcePool.
 *
 * <p>A local pool can store any non-null object and returns that same object locally. A value
 * crossing an interpreter-process boundary uses the data-only remote response contract: null,
 * strings, primitive wrappers, {@code ColumnDef.TYPE}, primitive arrays, and arrays whose declared
 * leaf component is {@code Object} or one of those concrete supported value classes and whose
 * elements are also supported, plus {@code Resource}/{@code ResourceId} handles,
 * {@code ColumnDef}, and {@code Row}. Arrays declared with another interface or superclass (for
 * example, {@code Serializable[]}) are not supported even when their current elements would be.
 * Collection implementations and other {@link java.io.Serializable} classes are not remote
 * response types. A non-serializable, unsupported, failed, timed-out, or over-limit remote
 * response fails with
 * {@link RemoteResourceResponseException}; it is not returned as a successful null value.
 * Remote method dispatch is limited to the parameter-free {@code columns} and {@code rows}
 * operations declared by {@link org.apache.zeppelin.tabledata.TableData}, and {@code hasNext}
 * and {@code next} declared by {@link java.util.Iterator}. Other methods remain available only
 * when the resource is local to the caller.
 */
public interface ResourcePool {
  /**
   * Get unique id of the resource pool
   * @return
   */
  String id();

  /**
   * Get resource from name
   * @param name Resource name
   * @return null if resource not found
   */
  Resource get(String name);

  /**
   * Get resource from name
   * @param noteId
   * @param paragraphId
   * @param name Resource name
   * @return null if resource not found
   */
  Resource get(String noteId, String paragraphId, String name);

  /**
   * Get all resources
   * @return
   */
  ResourceSet getAll();

  /**
   * Put an object into the resource pool. Any non-null object is valid for local use; values read
   * from another interpreter process must satisfy the class-level remote response contract.
   * @param name
   * @param object
   */
  void put(String name, Object object);

  /**
   * Put an object into the resource pool.
   * Given noteId and paragraphId is identifying resource along with name.
   * Object will be automatically removed on related note or paragraph removal.
   * Any non-null object is valid for local use; values read from another interpreter process must
   * satisfy the class-level remote response contract.
   *
   * @param noteId
   * @param paragraphId
   * @param name
   * @param object
   */
  void put(String noteId, String paragraphId, String name, Object object);

  /**
   * Remove object
   * @param name Resource name to remove
   * @return removed Resource. null if resource not found
   */
  Resource remove(String name);

  /**
   * Remove object
   * @param noteId
   * @param paragraphId
   * @param name Resource name to remove
   * @return removed Resource. null if resource not found
   */
  Resource remove(String noteId, String paragraphId, String name);
}
