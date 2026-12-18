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

import org.apache.thrift.TException;
import org.apache.thrift.protocol.TBinaryProtocol;
import org.apache.thrift.protocol.TField;
import org.apache.thrift.protocol.TList;
import org.apache.thrift.protocol.TMessage;
import org.apache.thrift.protocol.TMessageType;
import org.apache.thrift.protocol.TProtocol;
import org.apache.thrift.protocol.TProtocolException;
import org.apache.thrift.protocol.TStruct;
import org.apache.thrift.protocol.TType;
import org.apache.thrift.transport.TMemoryBuffer;
import org.apache.thrift.transport.TMemoryInputTransport;
import org.apache.thrift.transport.TSocket;
import org.apache.thrift.transport.TTransport;
import org.apache.thrift.transport.TTransportException;
import org.apache.zeppelin.interpreter.thrift.RemoteInterpreterService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResourceResponseLimitsTest {
  private static final TStruct RESULT = new TStruct("resourceGet_result");
  private static final TField SUCCESS = new TField("success", TType.STRING, (short) 0);

  @Test
  void generatedReaderRejectsForgedBinaryLengthBeforePayloadAllocation() throws Exception {
    byte[] response = response(output -> {
      output.writeFieldBegin(SUCCESS);
      output.writeI32(ResourceResponseLimits.MAX_MESSAGE_BYTES);
    });

    assertGeneratedResponseRejected(response);
  }

  @Test
  void generatedReaderRejectsActuallyPresentOversizedResponse() throws Exception {
    byte[] response = response(output -> {
      output.writeFieldBegin(SUCCESS);
      output.writeBinary(ByteBuffer.allocate(ResourceResponseLimits.MAX_MESSAGE_BYTES));
      output.writeFieldEnd();
      output.writeFieldStop();
      output.writeStructEnd();
      output.writeMessageEnd();
    });

    assertGeneratedResponseRejected(response);
  }

  @Test
  void generatedReaderRejectsDuplicateResultFields() throws Exception {
    byte[] response = response(output -> {
      for (int index = 0; index < 2; index++) {
        output.writeFieldBegin(SUCCESS);
        output.writeBinary(ByteBuffer.wrap(new byte[] {(byte) index}));
        output.writeFieldEnd();
      }
      output.writeFieldStop();
      output.writeStructEnd();
      output.writeMessageEnd();
    });

    assertGeneratedResponseRejected(response);
  }

  @Test
  void generatedReaderRejectsUnknownDeepFieldBeforeEnteringSkip() throws Exception {
    byte[] response = response(output -> {
      output.writeFieldBegin(new TField("unknown", TType.STRUCT, (short) 99));
      // No nested payload is required: the schema-aware field read must reject before the
      // generated code can call TProtocolUtil.skip and recurse into attacker-controlled data.
    });

    assertGeneratedResponseRejected(response);
  }

  @Test
  void generatedReaderRejectsUnknownContainerBeforeReadingItsDeclaredElements() throws Exception {
    byte[] response = response(output -> {
      output.writeFieldBegin(new TField("unknown", TType.LIST, (short) 99));
      output.writeListBegin(new TList(TType.STRING,
          ResourceResponseLimits.MAX_CONTAINER_ELEMENTS));
    });

    assertGeneratedResponseRejected(response);
  }

  @Test
  void protocolCountsContainerElementsAcrossTheWholeEnvelope() throws Exception {
    TMemoryBuffer memory = new TMemoryBuffer(64);
    TProtocol output = new TBinaryProtocol(memory);
    output.writeMessageBegin(new TMessage("resourceGet", TMessageType.REPLY, 0));
    output.writeListBegin(new TList(TType.BYTE, 30_000));
    output.writeListEnd();
    output.writeListBegin(new TList(TType.BYTE, 30_000));

    TProtocol input = ResourceResponseLimits.newBoundedProtocol(
        new TMemoryInputTransport(Arrays.copyOf(memory.getArray(), memory.length())));
    input.readMessageBegin();
    input.readListBegin();
    input.readListEnd();
    assertThrows(TProtocolException.class, input::readListBegin);
  }

  @Test
  void generatedReaderAcceptsAFragmentedValidResponse() throws Exception {
    ByteBuffer serialized = Resource.serializeObject("value");
    byte[] response = response(output -> {
      output.writeFieldBegin(SUCCESS);
      output.writeBinary(serialized);
      output.writeFieldEnd();
      output.writeFieldStop();
      output.writeStructEnd();
      output.writeMessageEnd();
    });
    TProtocol protocol = ResourceResponseLimits.newBoundedProtocol(
        new FragmentedInputTransport(response, 3));
    ByteBuffer result = new RemoteInterpreterService.Client(protocol).recv_resourceGet();

    assertEquals("value", ResourceResponseDeserializer.deserializeResourceResponse(result));
  }

  @Test
  void completeMessageLimitIncludesTheLongestResourceResponseEnvelope() throws Exception {
    byte[] response = response("resourceInvokeMethod", output -> {
      output.writeFieldBegin(SUCCESS);
      output.writeBinary(ByteBuffer.allocate(
          ResourceResponseLimits.MAX_SERIALIZED_RESPONSE_BYTES));
      output.writeFieldEnd();
      output.writeFieldStop();
      output.writeStructEnd();
      output.writeMessageEnd();
    });
    assertEquals(ResourceResponseLimits.MAX_MESSAGE_BYTES, response.length);
    TProtocol protocol = ResourceResponseLimits.newBoundedProtocol(
        new TMemoryInputTransport(response));
    ByteBuffer result =
        new RemoteInterpreterService.Client(protocol).recv_resourceInvokeMethod();
    assertEquals(ResourceResponseLimits.MAX_SERIALIZED_RESPONSE_BYTES, result.remaining());

    byte[] oversized = response("resourceInvokeMethod", output -> {
      output.writeFieldBegin(SUCCESS);
      output.writeBinary(ByteBuffer.allocate(
          ResourceResponseLimits.MAX_SERIALIZED_RESPONSE_BYTES + 1));
      output.writeFieldEnd();
      output.writeFieldStop();
      output.writeStructEnd();
      output.writeMessageEnd();
    });
    assertEquals(ResourceResponseLimits.MAX_MESSAGE_BYTES + 1, oversized.length);
    TProtocol oversizedProtocol = ResourceResponseLimits.newBoundedProtocol(
        new TMemoryInputTransport(oversized));
    RemoteInterpreterService.Client oversizedClient =
        new RemoteInterpreterService.Client(oversizedProtocol);
    IllegalStateException failure = assertThrows(
        IllegalStateException.class, oversizedClient::recv_resourceInvokeMethod);
    assertTrue(failure.getCause() instanceof TTransportException);
  }

  @Test
  void reentrantFifthResponseTimesOutAndPermitsRecover() throws Exception {
    ResourceResponseLimits.Permit[] permits =
        new ResourceResponseLimits.Permit[ResourceResponseLimits.MAX_CONCURRENT_RESPONSES];
    try {
      for (int index = 0; index < permits.length; index++) {
        permits[index] = ResourceResponseLimits.acquire();
      }
      assertThrows(SocketTimeoutException.class, () -> ResourceResponseLimits.acquire(25));
      permits[0].close();
      permits[0] = null;
      try (ResourceResponseLimits.Permit ignored = ResourceResponseLimits.acquire(25)) {
        assertEquals(
            (long) ResourceResponseLimits.MAX_MESSAGE_BYTES
                * ResourceResponseLimits.MAX_CONCURRENT_RESPONSES,
            ResourceResponseLimits.MAX_IN_FLIGHT_MESSAGE_BYTES);
      }
    } finally {
      for (ResourceResponseLimits.Permit permit : permits) {
        if (permit != null) {
          permit.close();
        }
      }
    }
  }

  @Test
  void resourceResponseSocketHasAReadTimeout() throws Exception {
    Socket socket = new Socket();
    TSocket transport = new TSocket(socket);
    ResourceResponseLimits.configureSocket(transport);
    assertEquals(ResourceResponseLimits.RPC_READ_TIMEOUT_MILLIS, socket.getSoTimeout());
  }

  @Test
  void resourceResponseSocketHasConnectAndReadDeadlines() throws Exception {
    RecordingSocket transport = new RecordingSocket();
    ResourceResponseLimits.configureSocket(transport);

    assertEquals(ResourceResponseLimits.RPC_CONNECT_TIMEOUT_MILLIS, transport.connectTimeout);
    assertEquals(ResourceResponseLimits.RPC_READ_TIMEOUT_MILLIS, transport.readTimeout);
  }

  @Test
  void failedSocketOpenClosesTransportAndReleasesPermit() throws Exception {
    FailingSocket transport = new FailingSocket();
    assertThrows(IOException.class, () -> {
      try (ResourceResponseLimits.Permit ignored = ResourceResponseLimits.acquire(25)) {
        ResourceResponseLimits.configureSocket(transport);
        ResourceResponseLimits.openSocket(transport);
      }
    });
    assertTrue(transport.closed);

    ResourceResponseLimits.Permit[] permits =
        new ResourceResponseLimits.Permit[ResourceResponseLimits.MAX_CONCURRENT_RESPONSES];
    try {
      for (int index = 0; index < permits.length; index++) {
        permits[index] = ResourceResponseLimits.acquire(25);
      }
    } finally {
      for (ResourceResponseLimits.Permit permit : permits) {
        if (permit != null) {
          permit.close();
        }
      }
    }
  }

  @Test
  void silentResourceResponseSocketTimesOut() throws Exception {
    CountDownLatch releaseServer = new CountDownLatch(1);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (ServerSocket server = new ServerSocket(0)) {
      executor.submit(() -> {
        try (Socket peer = server.accept()) {
          releaseServer.await();
        }
        return null;
      });
      TSocket transport = new TSocket("localhost", server.getLocalPort());
      ResourceResponseLimits.configureSocket(transport, 25, 25);
      transport.open();
      try {
        RemoteInterpreterService.Client client = new RemoteInterpreterService.Client(
            ResourceResponseLimits.newBoundedProtocol(transport));
        assertThrows(TTransportException.class,
            () -> client.resourceGet("note", "paragraph", "resource"));
      } finally {
        transport.close();
        releaseServer.countDown();
      }
    } finally {
      releaseServer.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void trickledResourceResponseCannotExtendTheAbsoluteReadDeadline() throws Exception {
    ByteBuffer serialized = Resource.serializeObject("value");
    byte[] response = response(output -> {
      output.writeFieldBegin(SUCCESS);
      output.writeBinary(serialized);
      output.writeFieldEnd();
      output.writeFieldStop();
      output.writeStructEnd();
      output.writeMessageEnd();
    });
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (ServerSocket server = new ServerSocket(0)) {
      executor.submit(() -> {
        try (Socket peer = server.accept()) {
          for (byte value : response) {
            peer.getOutputStream().write(value);
            peer.getOutputStream().flush();
            Thread.sleep(10);
          }
        } catch (IOException ignored) {
          // The client closes the one-shot connection when its absolute deadline expires.
        }
        return null;
      });
      TSocket transport = new TSocket("localhost", server.getLocalPort());
      ResourceResponseLimits.configureSocket(transport, 1_000, 1_000);
      transport.open();
      long started = System.nanoTime();
      try {
        RemoteInterpreterService.Client client = new RemoteInterpreterService.Client(
            ResourceResponseLimits.newBoundedProtocol(transport, 50));
        assertThrows(TTransportException.class,
            () -> client.resourceGet("note", "paragraph", "resource"));
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertTrue(elapsedMillis < 500, "absolute read deadline was not enforced");
      } finally {
        transport.close();
      }
    } finally {
      executor.shutdownNow();
    }
  }

  private byte[] response(ProtocolWriter writer) throws Exception {
    return response("resourceGet", writer);
  }

  private byte[] response(String methodName, ProtocolWriter writer) throws Exception {
    TMemoryBuffer memory = new TMemoryBuffer(128);
    TProtocol output = new TBinaryProtocol(memory);
    output.writeMessageBegin(new TMessage(methodName, TMessageType.REPLY, 0));
    output.writeStructBegin(RESULT);
    writer.write(output);
    return Arrays.copyOf(memory.getArray(), memory.length());
  }

  private void assertGeneratedResponseRejected(byte[] response) {
    TProtocol protocol = ResourceResponseLimits.newBoundedProtocol(
        new TMemoryInputTransport(response));
    RemoteInterpreterService.Client client = new RemoteInterpreterService.Client(protocol);
    assertThrows(TException.class, client::recv_resourceGet);
  }

  private interface ProtocolWriter {
    void write(TProtocol protocol) throws Exception;
  }

  private static class RecordingSocket extends TSocket {
    int connectTimeout;
    int readTimeout;
    boolean closed;

    private RecordingSocket() throws TTransportException {
      super(new Socket());
    }

    @Override
    public void setConnectTimeout(int timeout) {
      connectTimeout = timeout;
    }

    @Override
    public void setSocketTimeout(int timeout) {
      readTimeout = timeout;
    }

    @Override
    public void close() {
      closed = true;
      super.close();
    }
  }

  private static final class FailingSocket extends RecordingSocket {
    private FailingSocket() throws TTransportException {
    }

    @Override
    public void open() throws TTransportException {
      throw new TTransportException(TTransportException.NOT_OPEN, "connect failed");
    }
  }

  private static final class FragmentedInputTransport extends TTransport {
    private final byte[] bytes;
    private final int fragmentSize;
    private int position;

    private FragmentedInputTransport(byte[] bytes, int fragmentSize) {
      this.bytes = bytes;
      this.fragmentSize = fragmentSize;
    }

    @Override
    public boolean isOpen() {
      return true;
    }

    @Override
    public void open() {
    }

    @Override
    public void close() {
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
      if (position == bytes.length) {
        return 0;
      }
      int count = Math.min(Math.min(length, fragmentSize), bytes.length - position);
      System.arraycopy(bytes, position, buffer, offset, count);
      position += count;
      return count;
    }

    @Override
    public void write(byte[] buffer, int offset, int length) throws TTransportException {
      throw new TTransportException(TTransportException.NOT_OPEN, "read only");
    }
  }
}
