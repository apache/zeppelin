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

package org.apache.zeppelin.notebook.repo;

import java.io.IOException;

/**
 * Reports that a repository mutation was rejected before it changed repository state.
 *
 * <p>Callers may use this signal to roll back unpublished in-memory metadata. A plain
 * {@link IOException} has an unknown storage outcome and must not trigger an unconditional delete.
 */
public class NotebookRepoOperationNotAppliedException extends IOException {
  private static final long serialVersionUID = 1L;

  public NotebookRepoOperationNotAppliedException(String message) {
    super(message);
  }

  public NotebookRepoOperationNotAppliedException(String message, Throwable cause) {
    super(message, cause);
  }
}
