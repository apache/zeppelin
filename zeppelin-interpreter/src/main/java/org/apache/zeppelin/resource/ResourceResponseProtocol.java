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
import org.apache.thrift.protocol.TMap;
import org.apache.thrift.protocol.TMessage;
import org.apache.thrift.protocol.TMessageType;
import org.apache.thrift.protocol.TProtocolException;
import org.apache.thrift.protocol.TSet;
import org.apache.thrift.protocol.TStruct;
import org.apache.thrift.protocol.TType;
import org.apache.thrift.transport.TSocket;
import org.apache.thrift.transport.TTransport;
import org.apache.thrift.transport.TTransportException;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Binary protocol for the four resource-response RPC methods.
 *
 * <p>Unlike libthrift's per-value limits, this protocol enforces one cumulative budget across the
 * complete response message. It also validates the exact generated result and exception schemas,
 * so generated readers never enter {@code TProtocolUtil.skip} for attacker-selected fields.
 */
final class ResourceResponseProtocol extends TBinaryProtocol {
  private static final int MAX_FIELDS = 64;
  private static final int MAX_METHOD_NAME_BYTES =
      ResourceResponseLimits.MAX_RESOURCE_RESPONSE_METHOD_NAME_BYTES;
  private static final int MAX_NESTING_DEPTH = 32;
  private static final int MAX_CONTAINER_ELEMENTS =
      ResourceResponseLimits.MAX_CONTAINER_ELEMENTS;

  private final BudgetTransport budgetTransport;
  private final Deque<StructFrame> structs = new ArrayDeque<>();
  private byte messageType;
  private int fields;
  private int containerElements;
  private int nestingDepth;
  private boolean readingMethodName;

  ResourceResponseProtocol(TTransport transport) {
    this(transport, ResourceResponseLimits.RPC_READ_TIMEOUT_MILLIS);
  }

  ResourceResponseProtocol(TTransport transport, int readDeadlineMillis) {
    this(new BudgetTransport(transport, readDeadlineMillis));
  }

  private ResourceResponseProtocol(BudgetTransport transport) {
    super(transport, ResourceResponseLimits.MAX_MESSAGE_BYTES,
        MAX_CONTAINER_ELEMENTS, false, true);
    this.budgetTransport = transport;
  }

  @Override
  public TMessage readMessageBegin() throws TException {
    budgetTransport.resetBudget();
    structs.clear();
    fields = 0;
    containerElements = 0;
    nestingDepth = 0;

    TMessage message;
    readingMethodName = true;
    try {
      message = super.readMessageBegin();
    } finally {
      readingMethodName = false;
    }
    if (!isResourceResponseMethod(message.name)) {
      throw invalid("Unexpected method on the resource-response channel");
    }
    if (message.type != TMessageType.REPLY && message.type != TMessageType.EXCEPTION) {
      throw invalid("Unexpected message type on the resource-response channel");
    }
    messageType = message.type;
    return message;
  }

  @Override
  public void readMessageEnd() throws TException {
    if (!structs.isEmpty() || nestingDepth != 0) {
      throw invalid("Unbalanced resource-response message");
    }
    super.readMessageEnd();
  }

  @Override
  public TStruct readStructBegin() throws TException {
    enterNesting();
    try {
      Schema schema;
      if (structs.isEmpty()) {
        schema = messageType == TMessageType.EXCEPTION
            ? Schema.APPLICATION_EXCEPTION : Schema.RESULT;
      } else {
        StructFrame parent = structs.peek();
        if (parent.schema != Schema.RESULT || parent.currentField == null
            || parent.currentField.id != 1 || parent.currentField.type != TType.STRUCT) {
          throw invalid("Unexpected nested struct in resource response");
        }
        schema = Schema.RPC_EXCEPTION;
      }
      TStruct struct = super.readStructBegin();
      structs.push(new StructFrame(schema));
      return struct;
    } catch (TException | RuntimeException e) {
      exitNesting();
      throw e;
    }
  }

  @Override
  public void readStructEnd() throws TException {
    if (structs.isEmpty()) {
      throw invalid("Resource-response struct stack underflow");
    }
    super.readStructEnd();
    structs.pop();
    exitNesting();
  }

  @Override
  public TField readFieldBegin() throws TException {
    if (structs.isEmpty()) {
      throw invalid("Field outside resource-response struct");
    }
    TField field = super.readFieldBegin();
    StructFrame frame = structs.peek();
    if (field.type == TType.STOP) {
      frame.currentField = null;
      return field;
    }
    if (++fields > MAX_FIELDS) {
      throw sizeLimit("Remote resource response exceeds the field limit");
    }
    if (!frame.seenFields.add(field.id)) {
      throw invalid("Duplicate field in remote resource response");
    }
    validateField(frame, field);
    frame.currentField = field;
    return field;
  }

  @Override
  public void readFieldEnd() throws TException {
    if (structs.isEmpty() || structs.peek().currentField == null) {
      throw invalid("Resource-response field stack underflow");
    }
    super.readFieldEnd();
    structs.peek().currentField = null;
  }

  @Override
  public TMap readMapBegin() throws TException {
    enterNesting();
    try {
      TMap map = super.readMapBegin();
      addContainerElements(2L * map.size);
      return map;
    } catch (TException | RuntimeException e) {
      exitNesting();
      throw e;
    }
  }

  @Override
  public void readMapEnd() throws TException {
    super.readMapEnd();
    exitNesting();
  }

  @Override
  public TList readListBegin() throws TException {
    enterNesting();
    try {
      TList list = super.readListBegin();
      addContainerElements(list.size);
      return list;
    } catch (TException | RuntimeException e) {
      exitNesting();
      throw e;
    }
  }

  @Override
  public void readListEnd() throws TException {
    super.readListEnd();
    exitNesting();
  }

  @Override
  public TSet readSetBegin() throws TException {
    enterNesting();
    try {
      TSet set = super.readSetBegin();
      addContainerElements(set.size);
      return set;
    } catch (TException | RuntimeException e) {
      exitNesting();
      throw e;
    }
  }

  @Override
  public void readSetEnd() throws TException {
    super.readSetEnd();
    exitNesting();
  }

  @Override
  public String readString() throws TException {
    return readStringBody(readI32());
  }

  @Override
  public String readStringBody(int size) throws TException {
    if (readingMethodName && size > MAX_METHOD_NAME_BYTES) {
      throw invalid("Unexpected method on the resource-response channel");
    }
    reservePayload(size);
    byte[] bytes = new byte[size];
    trans_.readAll(bytes, 0, size);
    return new String(bytes, StandardCharsets.UTF_8);
  }

  @Override
  public ByteBuffer readBinary() throws TException {
    int size = readI32();
    reservePayload(size);
    if (trans_.getBytesRemainingInBuffer() >= size) {
      ByteBuffer result = ByteBuffer.wrap(
          trans_.getBuffer(), trans_.getBufferPosition(), size);
      trans_.consumeBuffer(size);
      return result;
    }
    byte[] bytes = new byte[size];
    trans_.readAll(bytes, 0, size);
    return ByteBuffer.wrap(bytes);
  }

  private void validateField(StructFrame frame, TField field) throws TProtocolException {
    switch (frame.schema) {
      case RESULT:
        if (frame.resultFieldSeen) {
          throw invalid("Remote resource result contains multiple alternatives");
        }
        if (!((field.id == 0 && field.type == TType.STRING)
            || (field.id == 1 && field.type == TType.STRUCT))) {
          throw invalid("Unknown or mistyped remote resource result field");
        }
        frame.resultFieldSeen = true;
        return;
      case RPC_EXCEPTION:
        if (field.id != 1 || field.type != TType.STRING) {
          throw invalid("Unknown or mistyped resource RPC exception field");
        }
        return;
      case APPLICATION_EXCEPTION:
        if (!((field.id == 1 && field.type == TType.STRING)
            || (field.id == 2 && field.type == TType.I32))) {
          throw invalid("Unknown or mistyped Thrift application exception field");
        }
        return;
      default:
        throw invalid("Unknown resource-response schema");
    }
  }

  private void reservePayload(int size) throws TProtocolException {
    if (size < 0) {
      throw new TProtocolException(
          TProtocolException.NEGATIVE_SIZE, "Negative remote resource response length");
    }
    budgetTransport.reservePayload(size);
  }

  private void addContainerElements(long count) throws TProtocolException {
    if (count < 0 || count > MAX_CONTAINER_ELEMENTS - containerElements) {
      throw sizeLimit("Remote resource response exceeds the container element limit");
    }
    containerElements += (int) count;
  }

  private void enterNesting() throws TProtocolException {
    if (++nestingDepth > MAX_NESTING_DEPTH) {
      nestingDepth--;
      throw new TProtocolException(
          TProtocolException.DEPTH_LIMIT, "Remote resource response exceeds nesting depth");
    }
  }

  private void exitNesting() throws TProtocolException {
    if (nestingDepth <= 0) {
      throw invalid("Resource-response nesting stack underflow");
    }
    nestingDepth--;
  }

  private static boolean isResourceResponseMethod(String name) {
    return "resourceGet".equals(name) || "resourceInvokeMethod".equals(name)
        || "getResource".equals(name) || "invokeMethod".equals(name);
  }

  private static TProtocolException invalid(String message) {
    return new TProtocolException(TProtocolException.INVALID_DATA, message);
  }

  private static TProtocolException sizeLimit(String message) {
    return new TProtocolException(TProtocolException.SIZE_LIMIT, message);
  }

  private enum Schema {
    RESULT,
    RPC_EXCEPTION,
    APPLICATION_EXCEPTION
  }

  private static final class StructFrame {
    private final Schema schema;
    private final Set<Short> seenFields = new HashSet<>();
    private TField currentField;
    private boolean resultFieldSeen;

    private StructFrame(Schema schema) {
      this.schema = schema;
    }
  }

  private static final class BudgetTransport extends TTransport {
    private final TTransport delegate;
    private final int readDeadlineMillis;
    private int bytesConsumed;
    private int reservedPayloadBytes;
    private long readDeadlineNanos;

    private BudgetTransport(TTransport delegate, int readDeadlineMillis) {
      if (readDeadlineMillis <= 0) {
        throw new IllegalArgumentException("Read deadline must be positive");
      }
      this.delegate = delegate;
      this.readDeadlineMillis = readDeadlineMillis;
    }

    private void resetBudget() {
      bytesConsumed = 0;
      reservedPayloadBytes = 0;
      readDeadlineNanos = System.nanoTime()
          + TimeUnit.MILLISECONDS.toNanos(readDeadlineMillis);
    }

    private void reservePayload(int bytes) throws TProtocolException {
      if (reservedPayloadBytes != 0) {
        throw invalid("Nested remote resource payload reservation");
      }
      if (bytes < 0 || bytes > ResourceResponseLimits.MAX_MESSAGE_BYTES - bytesConsumed) {
        throw sizeLimit("Remote resource response exceeds the message byte limit");
      }
      bytesConsumed += bytes;
      reservedPayloadBytes = bytes;
    }

    private void consume(int bytes) throws TTransportException {
      if (bytes < 0) {
        throw new TTransportException(
            TTransportException.CORRUPTED_DATA,
            "Remote resource response exceeds the message byte limit");
      }
      int reserved = Math.min(bytes, reservedPayloadBytes);
      reservedPayloadBytes -= reserved;
      int unreserved = bytes - reserved;
      if (unreserved > ResourceResponseLimits.MAX_MESSAGE_BYTES - bytesConsumed) {
        throw new TTransportException(
            TTransportException.CORRUPTED_DATA,
            "Remote resource response exceeds the message byte limit");
      }
      bytesConsumed += unreserved;
    }

    @Override
    public boolean isOpen() {
      return delegate.isOpen();
    }

    @Override
    public void open() throws TTransportException {
      delegate.open();
    }

    @Override
    public void close() {
      delegate.close();
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws TTransportException {
      applyReadDeadline();
      int unreserved = Math.max(0, length - reservedPayloadBytes);
      if (unreserved > ResourceResponseLimits.MAX_MESSAGE_BYTES - bytesConsumed) {
        throw new TTransportException(
            TTransportException.CORRUPTED_DATA,
            "Remote resource response exceeds the message byte limit");
      }
      int count = delegate.read(buffer, offset, length);
      consume(count);
      return count;
    }

    private void applyReadDeadline() throws TTransportException {
      long remainingNanos = readDeadlineNanos - System.nanoTime();
      if (remainingNanos <= 0) {
        throw new TTransportException(
            TTransportException.TIMED_OUT,
            "Remote resource response exceeded the read deadline");
      }
      if (delegate instanceof TSocket) {
        long remainingMillis = TimeUnit.NANOSECONDS.toMillis(remainingNanos);
        if (remainingMillis <= 0) {
          remainingMillis = 1;
        }
        ((TSocket) delegate).setSocketTimeout(
            (int) Math.min(Integer.MAX_VALUE, remainingMillis));
      }
    }

    @Override
    public void write(byte[] buffer, int offset, int length) throws TTransportException {
      delegate.write(buffer, offset, length);
    }

    @Override
    public void flush() throws TTransportException {
      delegate.flush();
    }

    @Override
    public byte[] getBuffer() {
      return delegate.getBuffer();
    }

    @Override
    public int getBufferPosition() {
      return delegate.getBufferPosition();
    }

    @Override
    public int getBytesRemainingInBuffer() {
      return delegate.getBytesRemainingInBuffer();
    }

    @Override
    public void consumeBuffer(int length) {
      try {
        consume(length);
      } catch (TTransportException e) {
        throw new IllegalStateException(e);
      }
      delegate.consumeBuffer(length);
    }
  }
}
