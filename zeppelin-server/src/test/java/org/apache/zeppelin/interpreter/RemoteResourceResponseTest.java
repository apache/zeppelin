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
package org.apache.zeppelin.interpreter;

import org.apache.thrift.protocol.TBinaryProtocol;
import org.apache.thrift.protocol.TField;
import org.apache.thrift.protocol.TMessage;
import org.apache.thrift.protocol.TMessageType;
import org.apache.thrift.protocol.TProtocol;
import org.apache.thrift.protocol.TProtocolUtil;
import org.apache.thrift.protocol.TStruct;
import org.apache.thrift.protocol.TType;
import org.apache.thrift.transport.TMemoryBuffer;
import org.apache.thrift.transport.TSocket;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.conf.ZeppelinConfiguration.ConfVars;
import org.apache.zeppelin.interpreter.remote.InvokeResourceMethodEventMessage;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterProcess;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreterRunningProcess;
import org.apache.zeppelin.interpreter.thrift.InterpreterRPCException;
import org.apache.zeppelin.resource.LocalResourcePool;
import org.apache.zeppelin.resource.Resource;
import org.apache.zeppelin.resource.ResourceId;
import org.apache.zeppelin.resource.ResourcePool;
import org.apache.zeppelin.resource.ResourceResponseDeserializer;
import org.apache.zeppelin.resource.ResourceResponseErrors;
import org.apache.zeppelin.resource.ResourceResponseSerializer;
import org.apache.zeppelin.tabledata.ColumnDef;
import org.apache.zeppelin.tabledata.Row;
import org.apache.zeppelin.tabledata.TableData;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RemoteResourceResponseTest {
  private static final ResourceId RESOURCE_ID =
      ResourceId.fromJson("{\"resourcePoolId\":\"pool\",\"name\":\"name\"}");

  @Test
  void resourceCallbacksReturnSupportedValues() throws Exception {
    Object[] value = new Object[] {"text", 7, true};
    ByteBuffer response = Resource.serializeObject(value);
    for (ByteBuffer result : callResourceCallbacks(response)) {
      assertArrayEquals(value,
          (Object[]) ResourceResponseDeserializer.deserializeResourceResponse(result));
    }
  }

  @Test
  void resourceCallbacksRejectUnknownClassesInsideAllowedContainers() throws Exception {
    Object[] value = new Object[] {"text", new UnknownValue()};
    ByteBuffer response = Resource.serializeObject(value);
    assertResourceCallbacksRejected(response);
  }

  @Test
  void resourceCallbacksReturnAnEncodedNullResponse() throws Exception {
    ByteBuffer response = ResourceResponseSerializer.serializeResourceResponse(null);
    for (ByteBuffer result : callResourceCallbacks(response)) {
      assertNull(ResourceResponseDeserializer.deserializeResourceResponse(result));
      assertTrue(result.hasRemaining());
    }
  }

  @Test
  void resourceCallbacksRejectLegacyMissingResponses() throws Exception {
    assertResourceCallbacksRejected(null);
    assertResourceCallbacksRejected(ByteBuffer.allocate(0));
  }

  @Test
  void resourceCallbacksUseOneGenericWireErrorWithoutLocalDetails() throws Exception {
    RemoteInterpreterEventServer server = createFailingServer(
        new RuntimeException("owner-secret-detail"));
    InterpreterRPCException getFailure = assertThrows(
        InterpreterRPCException.class, () -> server.getResource(RESOURCE_ID.toJson()));
    InterpreterRPCException invokeFailure = assertThrows(
        InterpreterRPCException.class,
        () -> server.invokeMethod("requesting-group", invocation().toJson()));

    assertEquals(ResourceResponseErrors.UNAVAILABLE_MESSAGE, getFailure.getErrorMessage());
    assertEquals(ResourceResponseErrors.UNAVAILABLE_MESSAGE, invokeFailure.getErrorMessage());
  }

  @Test
  void localResourceInvocationRejectsAMismatchedResolvedTarget() throws Exception {
    TrackingTableData.columnsCalled = false;
    LocalResourcePool resources = new LocalResourcePool("pool");
    resources.put("other-note", "paragraph", "table", new TrackingTableData());
    Resource mismatched = resources.get("other-note", "paragraph", "table");

    ResourcePool pool = mock(ResourcePool.class);
    when(pool.id()).thenReturn("pool");
    when(pool.get("note", "paragraph", "table")).thenReturn(mismatched);
    InterpreterSettingManager manager = mock(InterpreterSettingManager.class);
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    when(manager.getInterpreterGroupById("pool")).thenReturn(group);
    when(group.getResourcePool()).thenReturn(pool);
    RemoteInterpreterEventServer server =
        new RemoteInterpreterEventServer(outputConfiguration(), manager);
    ResourceId requested = ResourceId.fromJson(
        "{\"resourcePoolId\":\"pool\",\"name\":\"table\","
            + "\"noteId\":\"note\",\"paragraphId\":\"paragraph\"}");
    InvokeResourceMethodEventMessage invocation = new InvokeResourceMethodEventMessage(
        requested, "columns", null, null, null);

    InterpreterRPCException failure = assertThrows(
        InterpreterRPCException.class,
        () -> server.invokeMethod("requesting-group", invocation.toJson()));
    assertEquals(ResourceResponseErrors.UNAVAILABLE_MESSAGE, failure.getErrorMessage());
    assertFalse(TrackingTableData.columnsCalled);
  }

  @Test
  void localResourceReadWorksWithoutARemoteProcess() throws Exception {
    LocalResourcePool resources = new LocalResourcePool("pool");
    resources.put(null, null, "name", "local-value");
    InterpreterSettingManager manager = mock(InterpreterSettingManager.class);
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    when(manager.getInterpreterGroupById("pool")).thenReturn(group);
    when(group.getResourcePool()).thenReturn(resources);
    RemoteInterpreterEventServer server =
        new RemoteInterpreterEventServer(outputConfiguration(), manager);

    ByteBuffer response = server.getResource(RESOURCE_ID.toJson());
    assertEquals("local-value",
        ResourceResponseDeserializer.deserializeResourceResponse(response));
  }

  @Test
  void resourceReturningInvocationRejectsAForgedAlternateHandle() throws Exception {
    InvokeResourceMethodEventMessage invocation = new InvokeResourceMethodEventMessage(
        RESOURCE_ID, "rows", null, null, "result");

    LocalResourcePool expectedPool = new LocalResourcePool("pool");
    expectedPool.put(null, null, "result", "value");
    RemoteInterpreterEventServer expectedServer = createServer(
        ResourceResponseSerializer.serializeResourceResponse(
            expectedPool.get(null, null, "result")));
    Resource returned = (Resource) ResourceResponseDeserializer.deserializeResourceResponse(
        expectedServer.invokeMethod("requesting-group", invocation.toJson()));
    assertEquals("result", returned.getResourceId().getName());

    LocalResourcePool forgedPool = new LocalResourcePool("other-pool");
    forgedPool.put(null, null, "result", "value");
    RemoteInterpreterEventServer forgedServer = createServer(
        ResourceResponseSerializer.serializeResourceResponse(
            forgedPool.get(null, null, "result")));
    InterpreterRPCException failure = assertThrows(InterpreterRPCException.class,
        () -> forgedServer.invokeMethod("requesting-group", invocation.toJson()));
    assertEquals(ResourceResponseErrors.UNAVAILABLE_MESSAGE, failure.getErrorMessage());
  }

  @Test
  void resourceCallbacksRejectMalformedResponses() throws Exception {
    assertResourceCallbacksRejected(ByteBuffer.wrap(new byte[] {1, 2, 3, 4}));
  }

  @Test
  void resourceCallbackUsesTheProductionBoundedConnection() throws Exception {
    byte[] ownerResponse = thriftResponse(
        "resourceGet", Resource.serializeObject("production-value"));
    try (RawResponseServer rawServer = new RawResponseServer(ownerResponse, false);
         RemoteInterpreterRunningProcess process = new RemoteInterpreterRunningProcess(
             "test", RESOURCE_ID.getResourcePoolId(), 1_000, 1,
             "localhost", 0, "localhost", rawServer.getPort(), false)) {
      RemoteInterpreterEventServer server = createServer(process);
      ByteBuffer requesterResponse = server.getResource(RESOURCE_ID.toJson());

      assertEquals("production-value",
          ResourceResponseDeserializer.deserializeResourceResponse(requesterResponse));
    }
  }

  @Test
  void productionResourceCallbackReturnsAnExplicitEncodedNull() throws Exception {
    byte[] ownerResponse = thriftResponse(
        "resourceGet", ResourceResponseSerializer.serializeResourceResponse(null));
    try (RawResponseServer rawServer = new RawResponseServer(ownerResponse, false);
         RemoteInterpreterRunningProcess process = new RemoteInterpreterRunningProcess(
             "test", RESOURCE_ID.getResourcePoolId(), 1_000, 1,
             "localhost", 0, "localhost", rawServer.getPort(), false)) {
      RemoteInterpreterEventServer server = createServer(process);
      ByteBuffer requesterResponse = server.getResource(RESOURCE_ID.toJson());

      assertTrue(requesterResponse.hasRemaining());
      assertNull(ResourceResponseDeserializer.deserializeResourceResponse(requesterResponse));
    }
  }

  @Test
  void resourceMethodCallbackUsesTheProductionBoundedConnection() throws Exception {
    byte[] ownerResponse = thriftResponse(
        "resourceInvokeMethod", Resource.serializeObject("production-method-value"));
    try (RawResponseServer rawServer = new RawResponseServer(ownerResponse, true);
         RemoteInterpreterRunningProcess process = new RemoteInterpreterRunningProcess(
             "test", RESOURCE_ID.getResourcePoolId(), 1_000, 1,
             "localhost", 0, "localhost", rawServer.getPort(), false)) {
      RemoteInterpreterEventServer server = createServer(process);
      ByteBuffer requesterResponse =
          server.invokeMethod("requesting-group", invocation().toJson());

      assertEquals("production-method-value",
          ResourceResponseDeserializer.deserializeResourceResponse(requesterResponse));
    }
  }

  @Test
  void productionClientDiscardsQueuedTrailingResponseWithTheConnection() throws Exception {
    byte[] first = thriftResponse(
        "resourceGet", Resource.serializeObject("first"), 1);
    byte[] queued = thriftResponse(
        "resourceGet", Resource.serializeObject("poisoned"), 2);
    byte[] second = thriftResponse(
        "resourceGet", Resource.serializeObject("second"), 1);
    try (QueuedResponseServer rawServer = new QueuedResponseServer(first, queued, second);
         RemoteInterpreterRunningProcess process = new RemoteInterpreterRunningProcess(
             "test", RESOURCE_ID.getResourcePoolId(), 1_000, 1,
             "localhost", 0, "localhost", rawServer.getPort(), false)) {
      RemoteInterpreterEventServer server = createServer(process);

      assertEquals("first", ResourceResponseDeserializer.deserializeResourceResponse(
          server.getResource(RESOURCE_ID.toJson())));
      assertEquals("second", ResourceResponseDeserializer.deserializeResourceResponse(
          server.getResource(RESOURCE_ID.toJson())));
    }
  }

  private List<ByteBuffer> callResourceCallbacks(ByteBuffer response) throws Exception {
    RemoteInterpreterEventServer server = createServer(response);
    InvokeResourceMethodEventMessage invocation = invocation();
    return Arrays.asList(server.getResource(RESOURCE_ID.toJson()),
        server.invokeMethod("requesting-group", invocation.toJson()));
  }

  private void assertResourceCallbacksRejected(ByteBuffer response) throws Exception {
    RemoteInterpreterEventServer server = createServer(response);
    InvokeResourceMethodEventMessage invocation = invocation();
    assertThrows(InterpreterRPCException.class,
        () -> server.getResource(RESOURCE_ID.toJson()));
    assertThrows(InterpreterRPCException.class,
        () -> server.invokeMethod("requesting-group", invocation.toJson()));
  }

  private RemoteInterpreterEventServer createServer(ByteBuffer response) {
    InterpreterSettingManager manager = mock(InterpreterSettingManager.class);
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    RemoteInterpreterProcess process = mock(RemoteInterpreterProcess.class);
    when(manager.getInterpreterGroupById(RESOURCE_ID.getResourcePoolId())).thenReturn(group);
    when(group.getRemoteInterpreterProcess()).thenReturn(process);
    when(process.isRunning()).thenReturn(true);
    doReturn(response).when(process).callResourceResponseFunction(any());
    return new RemoteInterpreterEventServer(outputConfiguration(), manager);
  }

  private RemoteInterpreterEventServer createServer(RemoteInterpreterProcess process) {
    InterpreterSettingManager manager = mock(InterpreterSettingManager.class);
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    when(manager.getInterpreterGroupById(RESOURCE_ID.getResourcePoolId())).thenReturn(group);
    when(group.getRemoteInterpreterProcess()).thenReturn(process);
    return new RemoteInterpreterEventServer(outputConfiguration(), manager);
  }

  private RemoteInterpreterEventServer createFailingServer(RuntimeException failure) {
    InterpreterSettingManager manager = mock(InterpreterSettingManager.class);
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    RemoteInterpreterProcess process = mock(RemoteInterpreterProcess.class);
    when(manager.getInterpreterGroupById(RESOURCE_ID.getResourcePoolId())).thenReturn(group);
    when(group.getRemoteInterpreterProcess()).thenReturn(process);
    when(process.isRunning()).thenReturn(true);
    doThrow(failure).when(process).callResourceResponseFunction(any());
    return new RemoteInterpreterEventServer(outputConfiguration(), manager);
  }

  private ZeppelinConfiguration outputConfiguration() {
    ZeppelinConfiguration zConf = mock(ZeppelinConfiguration.class);
    when(zConf.getInt(ConfVars.ZEPPELIN_INTERPRETER_OUTPUT_WORKER_COUNT))
        .thenReturn(ConfVars.ZEPPELIN_INTERPRETER_OUTPUT_WORKER_COUNT.getIntValue());
    when(zConf.getInt(ConfVars.ZEPPELIN_INTERPRETER_OUTPUT_EVENTS_PER_BATCH))
        .thenReturn(ConfVars.ZEPPELIN_INTERPRETER_OUTPUT_EVENTS_PER_BATCH.getIntValue());
    return zConf;
  }

  private InvokeResourceMethodEventMessage invocation() {
    return new InvokeResourceMethodEventMessage(RESOURCE_ID, "method", null, null, null);
  }

  private static final class TrackingTableData implements TableData {
    private static boolean columnsCalled;

    @Override
    public ColumnDef[] columns() {
      columnsCalled = true;
      return new ColumnDef[] {new ColumnDef("value", ColumnDef.TYPE.STRING)};
    }

    @Override
    public Iterator<Row> rows() {
      return List.<Row>of().iterator();
    }
  }

  private byte[] thriftResponse(String method, ByteBuffer value) throws Exception {
    return thriftResponse(method, value, 1);
  }

  private byte[] thriftResponse(String method, ByteBuffer value, int sequenceId) throws Exception {
    TMemoryBuffer memory = new TMemoryBuffer(128);
    TProtocol output = new TBinaryProtocol(memory);
    output.writeMessageBegin(new TMessage(method, TMessageType.REPLY, sequenceId));
    output.writeStructBegin(new TStruct(method + "_result"));
    output.writeFieldBegin(new TField("success", TType.STRING, (short) 0));
    output.writeBinary(value);
    output.writeFieldEnd();
    output.writeFieldStop();
    output.writeStructEnd();
    output.writeMessageEnd();
    return Arrays.copyOf(memory.getArray(), memory.length());
  }

  private static void readRequest(Socket connection) throws Exception {
    TProtocol input = new TBinaryProtocol(new TSocket(connection));
    input.readMessageBegin();
    TProtocolUtil.skip(input, TType.STRUCT);
    input.readMessageEnd();
  }

  private static final class QueuedResponseServer implements AutoCloseable {
    private final ServerSocket socket;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private QueuedResponseServer(byte[] first, byte[] queued, byte[] second) throws Exception {
      socket = new ServerSocket(0);
      executor.submit(() -> {
        try (Socket firstConnection = socket.accept()) {
          readRequest(firstConnection);
          firstConnection.getOutputStream().write(first);
          firstConnection.getOutputStream().write(queued);
          firstConnection.getOutputStream().flush();
        }
        try (Socket secondConnection = socket.accept()) {
          readRequest(secondConnection);
          secondConnection.getOutputStream().write(second);
          secondConnection.getOutputStream().flush();
        }
        return null;
      });
    }

    private int getPort() {
      return socket.getLocalPort();
    }

    @Override
    public void close() throws Exception {
      socket.close();
      executor.shutdownNow();
    }
  }

  private static final class RawResponseServer implements AutoCloseable {
    private final ServerSocket socket;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private RawResponseServer(byte[] response, boolean expectProbe) throws Exception {
      socket = new ServerSocket(0);
      executor.submit(() -> {
        if (expectProbe) {
          try (Socket probe = socket.accept()) {
            // invokeResourceMethod checks that the owner process is running before the RPC.
          }
        }
        try (Socket rpc = socket.accept()) {
          readRequest(rpc);
          rpc.getOutputStream().write(response);
          rpc.getOutputStream().flush();
        }
        return null;
      });
    }

    private int getPort() {
      return socket.getLocalPort();
    }

    @Override
    public void close() throws Exception {
      socket.close();
      executor.shutdownNow();
    }
  }

  private static class UnknownValue implements Serializable {
    private static final long serialVersionUID = 1L;
  }
}
