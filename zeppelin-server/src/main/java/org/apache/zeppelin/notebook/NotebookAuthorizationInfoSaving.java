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

package org.apache.zeppelin.notebook;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.apache.zeppelin.common.JsonSerializable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Only used for saving NotebookAuthorization info
 */
public class NotebookAuthorizationInfoSaving implements JsonSerializable {

  private static final Gson gson = new GsonBuilder().setPrettyPrinting().create();

  private final Map<String, Map<String, Set<String>>> authInfo;

  public NotebookAuthorizationInfoSaving(Map<String, NoteAuth> notesAuth) {
    this.authInfo = new ConcurrentHashMap<>();
    for (Map.Entry<String, NoteAuth> entry : notesAuth.entrySet()) {
      Map<String, Set<String>> permissions = new HashMap<>();
      for (Map.Entry<String, Set<String>> permission : entry.getValue().toMap().entrySet()) {
        permissions.put(permission.getKey(), new HashSet<>(permission.getValue()));
      }
      this.authInfo.put(entry.getKey(), permissions);
    }
  }

  public Map<String, Map<String, Set<String>>> getAuthInfo() {
    return authInfo;
  }

  @Override
  public String toJson() {
    return gson.toJson(this);
  }

  public static NotebookAuthorizationInfoSaving fromJson(String json) {
    return gson.fromJson(json, NotebookAuthorizationInfoSaving.class);
  }
}
