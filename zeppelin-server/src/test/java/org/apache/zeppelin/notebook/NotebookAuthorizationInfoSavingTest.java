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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.junit.jupiter.api.Test;

class NotebookAuthorizationInfoSavingTest {

  @Test
  void snapshotDoesNotAliasMutableNotePermissions() {
    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    when(zConf.isUsernameForceLowerCase()).thenReturn(false);
    NoteAuth noteAuth = new NoteAuth("note-1", zConf);
    Set<String> readers = new HashSet<>(Set.of("alice"));
    noteAuth.setReaders(readers);
    noteAuth.setRunners(new HashSet<>(Set.of("runner")));
    noteAuth.setWriters(new HashSet<>(Set.of("writer")));
    noteAuth.setOwners(new HashSet<>(Set.of("owner")));
    Map<String, NoteAuth> source = new HashMap<>();
    source.put("note-1", noteAuth);

    NotebookAuthorizationInfoSaving snapshot =
        new NotebookAuthorizationInfoSaving(source);

    readers.add("mallory");
    noteAuth.setReaders(new HashSet<>(Set.of("bob")));
    noteAuth.getOwners().add("mallory");

    Map<String, Set<String>> saved = snapshot.getAuthInfo().get("note-1");
    assertEquals(Set.of("alice"), saved.get("readers"));
    assertEquals(Set.of("runner"), saved.get("runners"));
    assertEquals(Set.of("writer"), saved.get("writers"));
    assertEquals(Set.of("owner"), saved.get("owners"));
  }
}
