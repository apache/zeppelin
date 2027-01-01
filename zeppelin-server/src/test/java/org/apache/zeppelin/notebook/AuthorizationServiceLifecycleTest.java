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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.storage.ConfigStorage;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.Test;

class AuthorizationServiceLifecycleTest {

  @Test
  void permissionGettersReturnDetachedMutableCopies() throws Exception {
    NoteManager noteManager = mock(NoteManager.class);
    when(noteManager.getNotesInfo()).thenReturn(Collections.emptyMap());
    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    when(zConf.isUsernameForceLowerCase()).thenReturn(false);
    ConfigStorage storage = mock(ConfigStorage.class);
    when(storage.loadNotebookAuthorization()).thenReturn(null);
    AuthorizationService authorizationService =
        new AuthorizationService(noteManager, zConf, storage);
    String noteId = "private-note";
    authorizationService.createNoteAuth(noteId, AuthenticationInfo.ANONYMOUS);
    authorizationService.updatePermissions(
        noteId, Set.of("reader"), Set.of("runner"), Set.of("writer"), Set.of("owner"));

    Set<String> readers = authorizationService.getReaders(noteId);
    Set<String> owners = authorizationService.getOwners(noteId);
    readers.add("caller-only");
    owners.clear();

    assertEquals(Set.of("reader"), authorizationService.getReaders(noteId));
    assertEquals(Set.of("owner"), authorizationService.getOwners(noteId));
  }

  @Test
  void missingAndDeletedNotesFailClosedAcrossRecreation() throws Exception {
    NoteManager noteManager = mock(NoteManager.class);
    when(noteManager.getNotesInfo()).thenReturn(Collections.emptyMap());
    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    when(zConf.isAnonymousAllowed()).thenReturn(false);
    when(zConf.isUsernameForceLowerCase()).thenReturn(false);
    ConfigStorage storage = mock(ConfigStorage.class);
    when(storage.loadNotebookAuthorization()).thenReturn(null);
    AuthorizationService authorizationService =
        new AuthorizationService(noteManager, zConf, storage);
    String noteId = "deleted-note";
    AtomicBoolean actionRan = new AtomicBoolean();

    assertFalse(authorizationService.runIfReader(Set.of("alice"), noteId, () -> {
      actionRan.set(true);
      return true;
    }));
    assertFalse(actionRan.get());
    assertFalse(authorizationService.isReaderForDelivery(noteId, Set.of("alice")));

    Set<String> unrelated = Set.of("unrelated");
    authorizationService.createNoteAuth(noteId, AuthenticationInfo.ANONYMOUS);
    authorizationService.updatePermissions(
        noteId, Set.of("alice"), unrelated, unrelated, unrelated);
    assertTrue(authorizationService.runIfReader(Set.of("alice"), noteId, () -> true));
    assertTrue(authorizationService.isReaderForDelivery(noteId, Set.of("alice")));
    long beforeDelete = authorizationService.getPermissionGeneration();

    authorizationService.removeNoteAuth(noteId);

    assertTrue(authorizationService.getPermissionGeneration() > beforeDelete);
    assertFalse(authorizationService.runIfReader(Set.of("alice"), noteId, () -> true));
    assertFalse(authorizationService.isReaderForDelivery(noteId, Set.of("alice")));
    long afterDelete = authorizationService.getPermissionGeneration();

    authorizationService.createNoteAuth(noteId, AuthenticationInfo.ANONYMOUS);
    authorizationService.updatePermissions(
        noteId, Set.of("bob"), unrelated, unrelated, unrelated);

    assertTrue(authorizationService.getPermissionGeneration() > afterDelete);
    assertFalse(authorizationService.runIfReader(Set.of("alice"), noteId, () -> true));
    assertTrue(authorizationService.runIfReader(Set.of("bob"), noteId, () -> true));
  }

  @Test
  void permissionRevocationWaitsForTheFinalAuthorizedEnqueue() throws Exception {
    NoteManager noteManager = mock(NoteManager.class);
    when(noteManager.getNotesInfo()).thenReturn(Collections.emptyMap());
    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    when(zConf.isAnonymousAllowed()).thenReturn(false);
    when(zConf.isUsernameForceLowerCase()).thenReturn(false);
    ConfigStorage storage = mock(ConfigStorage.class);
    when(storage.loadNotebookAuthorization()).thenReturn(null);
    AuthorizationService authorizationService =
        new AuthorizationService(noteManager, zConf, storage);
    String noteId = "private-note";
    Set<String> unrelated = Set.of("unrelated");
    authorizationService.createNoteAuth(noteId, AuthenticationInfo.ANONYMOUS);
    authorizationService.updatePermissions(
        noteId, Set.of("alice"), unrelated, unrelated, unrelated);

    CountDownLatch enqueueStarted = new CountDownLatch(1);
    CountDownLatch releaseEnqueue = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    Future<Boolean> delivery = executor.submit(() -> authorizationService.runIfReader(
        Set.of("alice"), noteId, () -> {
          enqueueStarted.countDown();
          if (!releaseEnqueue.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Timed out waiting to finish the enqueue");
          }
          return true;
        }));
    try {
      assertTrue(enqueueStarted.await(5, TimeUnit.SECONDS));
      Future<?> revoke = executor.submit(() -> {
        authorizationService.updatePermissions(
            noteId, Set.of("mallory"), unrelated, unrelated, unrelated);
        return null;
      });

      assertThrows(TimeoutException.class, () -> revoke.get(100, TimeUnit.MILLISECONDS));

      releaseEnqueue.countDown();
      assertTrue(delivery.get(5, TimeUnit.SECONDS));
      revoke.get(5, TimeUnit.SECONDS);

      AtomicBoolean staleActionRan = new AtomicBoolean();
      assertFalse(authorizationService.runIfReader(
          Set.of("alice"), noteId, () -> {
            staleActionRan.set(true);
            return true;
          }));
      assertFalse(staleActionRan.get());
    } finally {
      releaseEnqueue.countDown();
      executor.shutdownNow();
    }
  }
}
