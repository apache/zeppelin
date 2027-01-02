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

import org.apache.thrift.protocol.TProtocol;
import org.apache.thrift.transport.TSocket;
import org.apache.thrift.transport.TTransport;
import org.apache.thrift.transport.TTransportException;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Allocation limits shared by the two remote-resource response channels. */
public final class ResourceResponseLimits {
  public static final int MAX_MESSAGE_BYTES = 8 * 1024 * 1024;
  static final int MAX_RESOURCE_RESPONSE_METHOD_NAME_BYTES =
      "resourceInvokeMethod".length();
  /**
   * Maximum strict-binary success-envelope bytes outside the serialized payload. This uses the
   * longest allowed response method and includes version/type, method length and name, sequence
   * id, result field header, binary length, and the final STOP byte. Exception responses contain
   * no serialized payload, and shorter method names remain below this conservative reservation.
   */
  public static final int MAX_THRIFT_SUCCESS_ENVELOPE_BYTES =
      4 + 4 + MAX_RESOURCE_RESPONSE_METHOD_NAME_BYTES + 4 + 3 + 4 + 1;
  public static final int MAX_SERIALIZED_RESPONSE_BYTES =
      MAX_MESSAGE_BYTES - MAX_THRIFT_SUCCESS_ENVELOPE_BYTES;
  public static final int MAX_CONTAINER_ELEMENTS = 50_000;
  public static final int MAX_CONCURRENT_RESPONSES = 4;
  public static final int PERMIT_WAIT_MILLIS = 5_000;
  public static final int RPC_CONNECT_TIMEOUT_MILLIS = 5_000;
  public static final int RPC_READ_TIMEOUT_MILLIS = 10_000;
  public static final int RPC_SERVER_RESPONSE_TIMEOUT_MILLIS = 10_000;
  public static final long MAX_IN_FLIGHT_MESSAGE_BYTES =
      (long) MAX_MESSAGE_BYTES * MAX_CONCURRENT_RESPONSES;

  private static final Semaphore IN_FLIGHT_RESPONSES =
      new Semaphore(MAX_CONCURRENT_RESPONSES, true);
  private static final Semaphore IN_FLIGHT_PRODUCER_RESPONSES =
      new Semaphore(MAX_CONCURRENT_RESPONSES, true);

  private ResourceResponseLimits() {
  }

  /**
   * Creates the protocol used only for RPCs whose result is a serialized resource response.
   * Libthrift checks these declared lengths before allocating its result byte array.
   */
  public static TProtocol newBoundedProtocol(TTransport transport) {
    return newBoundedProtocol(transport, RPC_READ_TIMEOUT_MILLIS);
  }

  static TProtocol newBoundedProtocol(TTransport transport, int readDeadlineMillis) {
    return new ResourceResponseProtocol(transport, readDeadlineMillis);
  }

  public static void configureSocket(TSocket socket) {
    configureSocket(socket, RPC_CONNECT_TIMEOUT_MILLIS, RPC_READ_TIMEOUT_MILLIS);
  }

  static void configureSocket(TSocket socket, int connectTimeoutMillis, int readTimeoutMillis) {
    socket.setConnectTimeout(connectTimeoutMillis);
    socket.setSocketTimeout(readTimeoutMillis);
  }

  /** Opens a configured socket and closes it if connection establishment fails. */
  public static void openSocket(TSocket socket) throws IOException {
    try {
      socket.open();
    } catch (TTransportException | RuntimeException e) {
      socket.close();
      throw new IOException("Unable to open remote resource response socket", e);
    }
  }

  /**
   * Reserves one complete response operation, from the Thrift read through defensive copying.
   * The per-message cap therefore also establishes a 32 MiB process-wide in-flight cap.
   */
  public static Permit acquire() throws InterruptedIOException {
    return acquire(IN_FLIGHT_RESPONSES, PERMIT_WAIT_MILLIS);
  }

  static Permit acquire(long timeoutMillis) throws InterruptedIOException {
    return acquire(IN_FLIGHT_RESPONSES, timeoutMillis);
  }

  /** Reserves one central server response through handler serialization and transport flush. */
  public static Permit acquireProducer() throws InterruptedIOException {
    return acquireProducer(PERMIT_WAIT_MILLIS);
  }

  static Permit acquireProducer(long timeoutMillis) throws InterruptedIOException {
    return acquire(IN_FLIGHT_PRODUCER_RESPONSES, timeoutMillis);
  }

  private static Permit acquire(Semaphore semaphore, long timeoutMillis)
      throws InterruptedIOException {
    try {
      if (semaphore.tryAcquire(timeoutMillis, TimeUnit.MILLISECONDS)) {
        return new Permit(semaphore);
      }
      throw new SocketTimeoutException("Timed out waiting for a remote resource response slot");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      InterruptedIOException interrupted =
          new InterruptedIOException("Interrupted while waiting for a remote resource response");
      interrupted.initCause(e);
      throw interrupted;
    }
  }

  public static final class Permit implements AutoCloseable {
    private final Semaphore semaphore;
    private boolean released;

    private Permit(Semaphore semaphore) {
      this.semaphore = semaphore;
    }

    @Override
    public void close() {
      if (!released) {
        released = true;
        semaphore.release();
      }
    }
  }
}
