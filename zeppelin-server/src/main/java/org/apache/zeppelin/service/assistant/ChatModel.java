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

package org.apache.zeppelin.service.assistant;

import java.util.List;
import java.util.function.Consumer;

import org.apache.zeppelin.user.AuthenticationInfo;

public interface ChatModel extends AutoCloseable {

  interface Factory {
    /** Open a model for one message, including all of its tool calls. */
    ChatModel open(AuthenticationInfo user);
  }

  @Override
  default void close() {
  }

  void stream(
      String systemPrompt,
      List<Message> history,
      List<ToolSpec> tools,
      Consumer<AssistantEvent> consumer
  );
}
