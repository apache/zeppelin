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
import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Level;
import org.apache.log4j.spi.LoggingEvent;
import org.apache.zeppelin.interpreter.AbstractInterpreterTest;
import org.apache.zeppelin.interpreter.InterpreterContext;
import org.apache.zeppelin.interpreter.InterpreterException;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.remote.PooledRemoteClient;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreter;
import org.apache.zeppelin.tabledata.ColumnDef;
import org.apache.zeppelin.tabledata.Row;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.apache.zeppelin.interpreter.InterpreterOption.ISOLATED;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unittest for DistributedResourcePool
 */
class DistributedResourcePoolTest extends AbstractInterpreterTest {

  private RemoteInterpreter intp1;
  private RemoteInterpreter intp2;
  private InterpreterContext context;

  private String note1Id;
  private String note2Id;


  @Override
  @BeforeEach
  public void setUp() throws Exception {
    super.setUp();
    note1Id = notebook.createNote("/note_1", AuthenticationInfo.ANONYMOUS);
    note2Id = notebook.createNote("/note_2", AuthenticationInfo.ANONYMOUS);

    InterpreterSetting interpreterSetting = interpreterSettingManager.getByName("mock_resource_pool");
    interpreterSetting.getOption().setPerNote(ISOLATED);
    intp1 = (RemoteInterpreter) interpreterSetting.getInterpreter("user1", note1Id, "mock_resource_pool");
    intp2 = (RemoteInterpreter) interpreterSetting.getInterpreter("user2", note2Id, "mock_resource_pool");

    context = InterpreterContext.builder()
        .setNoteId("note")
        .setParagraphId("id")
        .build();

    intp1.open();
    intp2.open();
  }

  @Override
  @AfterEach
  public void tearDown() throws Exception {
    interpreterSettingManager.close();
  }

  @Test
  void testDataOnlyGetAcrossSeparateInterpreterProcesses() throws InterpreterException {
    Gson gson = new Gson();
    InterpreterResult ret;
    intp1.interpret("put key1 value1", context);
    intp2.interpret("put key2 value2", context);

    ret = intp1.interpret("getAll", context);
    assertEquals(2, ResourceSet.fromJson(ret.message().get(0).getData()).size());

    ret = intp2.interpret("getAll", context);
    assertEquals(2, ResourceSet.fromJson(ret.message().get(0).getData()).size());

    ret = intp1.interpret("get key1", context);
    assertEquals("value1", gson.fromJson(ret.message().get(0).getData(), String.class));

    ret = intp1.interpret("get key2", context);
    assertEquals("value2", gson.fromJson(ret.message().get(0).getData(), String.class));
  }

  @Test
  void testResourceResponsePolicyAcrossServerOwnerAndRequesterProcesses() throws Exception {
    // This is a real server/owner/requester JVM test. Rebuild and copy
    // zeppelin-interpreter-shaded after changing zeppelin-interpreter before running it.
    Gson gson = new Gson();

    intp1.interpret("putArrayList forbiddenList", context);
    InterpreterResult listResult = intp2.interpret("get forbiddenList", context);
    assertEquals(InterpreterResult.Code.ERROR, listResult.code());

    intp1.interpret("putOversizedBytes oversizedBytes", context);
    InterpreterResult oversizedResult = intp2.interpret("get oversizedBytes", context);
    assertEquals(InterpreterResult.Code.ERROR, oversizedResult.code());

    Path markerDirectory = Files.createTempDirectory("resource-response-callback");
    Path serializedMarker = markerDirectory.resolve("serialized");
    Path deserializedMarker = markerDirectory.resolve("deserialized");
    intp1.interpret("putCallback forbiddenCallback " + markerDirectory, context);
    InterpreterResult callbackResult = intp2.interpret("get forbiddenCallback", context);
    assertEquals(InterpreterResult.Code.ERROR, callbackResult.code());
    assertTrue(Files.exists(serializedMarker));
    assertFalse(Files.exists(deserializedMarker));

    Path directInvokeMarkerDirectory =
        Files.createTempDirectory("resource-response-direct-invoke");
    intp1.interpret("putMethodTarget directInvokeTarget " + directInvokeMarkerDirectory, context);
    InterpreterResult invokedListResult =
        intp2.interpret("invoke directInvokeTarget forbiddenList", context);
    assertEquals(InterpreterResult.Code.ERROR, invokedListResult.code());
    InterpreterResult invokedCallbackResult =
        intp2.interpret("invoke directInvokeTarget forbiddenCallback", context);
    assertEquals(InterpreterResult.Code.ERROR, invokedCallbackResult.code());
    assertTrue(Files.exists(directInvokeMarkerDirectory.resolve("serialized")));
    assertFalse(Files.exists(directInvokeMarkerDirectory.resolve("deserialized")));

    Path resourceInvokeMarkerDirectory =
        Files.createTempDirectory("resource-response-resource-invoke");
    intp1.interpret("putMethodTarget resourceInvokeTarget " + resourceInvokeMarkerDirectory,
        context);
    InterpreterResult invokedResourceResult = intp2.interpret(
        "invoke resourceInvokeTarget forbiddenCallback forbiddenReturn", context);
    assertEquals(InterpreterResult.Code.ERROR, invokedResourceResult.code());
    assertTrue(Files.exists(resourceInvokeMarkerDirectory.resolve("serialized")));
    assertFalse(Files.exists(resourceInvokeMarkerDirectory.resolve("deserialized")));

    intp1.interpret("putColumns allowedColumns", context);
    InterpreterResult columnsResult = intp2.interpret("get allowedColumns", context);
    ColumnDef[] columns = gson.fromJson(
        columnsResult.message().get(0).getData(), ColumnDef[].class);
    assertEquals("name", columns[0].name());
    assertEquals(ColumnDef.TYPE.INT, columns[1].type());

    intp1.interpret("putRow allowedRow", context);
    InterpreterResult rowResult = intp2.interpret("get allowedRow", context);
    Row row = gson.fromJson(rowResult.message().get(0).getData(), Row.class);
    assertArrayEquals(new Object[] {"example", 7.0D}, row.get());

    intp1.interpret("put documentedString shared", context);
    InterpreterResult stringResult = intp2.interpret("get documentedString", context);
    assertEquals(InterpreterResult.Code.SUCCESS, stringResult.code());
    assertEquals("shared", gson.fromJson(stringResult.message().get(0).getData(), String.class));

    WarningAppender appender = new WarningAppender();
    org.apache.log4j.Logger pooledClientLogger =
        org.apache.log4j.Logger.getLogger(PooledRemoteClient.class);
    Level previousLevel = pooledClientLogger.getLevel();
    boolean previousAdditivity = pooledClientLogger.getAdditivity();
    pooledClientLogger.setLevel(Level.WARN);
    pooledClientLogger.setAdditivity(false);
    pooledClientLogger.addAppender(appender);
    try {
      intp1.interpret("putTable documentedTable", context);
      InterpreterResult tableResult = intp2.interpret("readTable documentedTable", context);
      assertEquals(InterpreterResult.Code.SUCCESS, tableResult.code());
      assertEquals("name:STRING:64:row0:0:false",
          gson.fromJson(tableResult.message().get(0).getData(), String.class));
      assertEquals(0, appender.warningCount());
    } finally {
      pooledClientLogger.removeAppender(appender);
      pooledClientLogger.setLevel(previousLevel);
      pooledClientLogger.setAdditivity(previousAdditivity);
      appender.close();
    }
  }

  @Test
  void testDistributedResourcePool() {
    final LocalResourcePool pool2 = new LocalResourcePool("pool2");
    final LocalResourcePool pool3 = new LocalResourcePool("pool3");

    DistributedResourcePool pool1 = new DistributedResourcePool("pool1", new ResourcePoolConnector() {
      @Override
      public ResourceSet getAllResources() {
        ResourceSet set = pool2.getAll();
        set.addAll(pool3.getAll());

        ResourceSet remoteSet = new ResourceSet();
        for (Resource s : set) {
          RemoteResource remoteResource = RemoteResource.fromJson(s.toJson());
          remoteResource.setResourcePoolConnector(this);
          remoteSet.add(remoteResource);
        }
        return remoteSet;
      }

      @Override
      public Object readResource(ResourceId id) {
        if (id.getResourcePoolId().equals(pool2.id())) {
          return pool2.get(id.getName()).get();
        }
        if (id.getResourcePoolId().equals(pool3.id())) {
          return pool3.get(id.getName()).get();
        }
        return null;
      }

      @Override
      public Object invokeMethod(ResourceId id, String methodName, Class[] paramTypes, Object[] params) {
        return null;
      }

      @Override
      public Resource invokeMethod(ResourceId id, String methodName, Class[] paramTypes, Object[]
          params, String returnResourceName) {
        return null;
      }
    });

    assertEquals(0, pool1.getAll().size());


    // test get() can get from pool
    pool2.put("object1", "value2");
    assertEquals(1, pool1.getAll().size());
    assertTrue(pool1.get("object1").isRemote());
    assertEquals("value2", pool1.get("object1").get());

    // test get() is locality aware
    pool1.put("object1", "value1");
    assertEquals(1, pool2.getAll().size());
    assertEquals("value1", pool1.get("object1").get());

    // test getAll() is locality aware
    assertEquals("value1", pool1.getAll().get(0).get());
    assertEquals("value2", pool1.getAll().get(1).get());
  }

  private static final class WarningAppender extends AppenderSkeleton {
    private final List<LoggingEvent> events = new CopyOnWriteArrayList<>();

    @Override
    protected void append(LoggingEvent event) {
      events.add(event);
    }

    private long warningCount() {
      return events.stream()
          .filter(event -> event.getLevel().isGreaterOrEqual(Level.WARN))
          .count();
    }

    @Override
    public void close() {
    }

    @Override
    public boolean requiresLayout() {
      return false;
    }
  }

  @Test
  void testResourcePoolUtils() throws InterpreterException {
    Gson gson = new Gson();

    // when create some resources
    intp1.interpret("put " + note1Id + ":paragraph1:key1 value1", context);
    intp1.interpret("put " + note1Id + ":paragraph2:key1 value2", context);
    intp2.interpret("put " + note2Id + ":paragraph1:key1 value1", context);
    intp2.interpret("put " + note2Id + ":paragraph2:key2 value2", context);


    // then get all resources.
    assertEquals(4, interpreterSettingManager.getAllResources().size());

    // when remove all resources from note1
    interpreterSettingManager.removeResourcesBelongsToNote(note1Id);

    // then resources should be removed.
    assertEquals(2, interpreterSettingManager.getAllResources().size());
    assertEquals("", gson.fromJson(
        intp1.interpret("get note1:paragraph1:key1", context).message().get(0).getData(),
        String.class));
    assertEquals("", gson.fromJson(
        intp1.interpret("get note1:paragraph2:key1", context).message().get(0).getData(),
        String.class));


    // when remove all resources from note2:paragraph1
    interpreterSettingManager.removeResourcesBelongsToParagraph(note2Id, "paragraph1");

    // then 1
    assertEquals(1, interpreterSettingManager.getAllResources().size());
    assertEquals("value2", gson.fromJson(
        intp1.interpret("get " + note2Id + ":paragraph2:key2", context).message().get(0).getData(),
        String.class));

  }

  @Test
  void testDataOnlyInvokeAcrossSeparateInterpreterProcesses() throws InterpreterException {
    Gson gson = new Gson();
    InterpreterResult ret;
    intp1.interpret("put key1 hey", context);
    intp2.interpret("put key2 world", context);

    // invoke method in local resource pool
    ret = intp1.interpret("invoke key1 length", context);
    assertEquals("3", ret.message().get(0).getData());

    // invoke method in remote resource pool
    ret = intp1.interpret("invoke key2 length", context);
    assertEquals("5", ret.message().get(0).getData());

    // make sure no resources are automatically created
    ret = intp1.interpret("getAll", context);
    assertEquals(2, ResourceSet.fromJson(ret.message().get(0).getData()).size());

    // invoke method in local resource pool and save result
    ret = intp1.interpret("invoke key1 length ret1", context);
    assertEquals("3", ret.message().get(0).getData());

    ret = intp1.interpret("getAll", context);
    assertEquals(3, ResourceSet.fromJson(ret.message().get(0).getData()).size());

    ret = intp1.interpret("get ret1", context);
    assertEquals("3", gson.fromJson(ret.message().get(0).getData(), String.class));

    // invoke method in remote resource pool and save result
    ret = intp1.interpret("invoke key2 length ret2", context);
    assertEquals("5", ret.message().get(0).getData());

    ret = intp1.interpret("getAll", context);
    assertEquals(4, ResourceSet.fromJson(ret.message().get(0).getData()).size());

    ret = intp1.interpret("get ret2", context);
    assertEquals("5", gson.fromJson(ret.message().get(0).getData(), String.class));
  }
}
