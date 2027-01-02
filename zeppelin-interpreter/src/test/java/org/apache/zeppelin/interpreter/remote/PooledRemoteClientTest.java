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
package org.apache.zeppelin.interpreter.remote;

import org.apache.thrift.TServiceClient;
import org.apache.thrift.protocol.TBinaryProtocol;
import org.apache.thrift.transport.TTransport;
import org.apache.thrift.transport.TTransportException;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PooledRemoteClientTest {

  @Test
  void oneShotSuccessInvalidatesTheConnectionBeforeTheNextCall() {
    AtomicInteger created = new AtomicInteger();
    AtomicInteger closed = new AtomicInteger();
    try (PooledRemoteClient<FakeClient> pool = new PooledRemoteClient<>(() -> {
      created.incrementAndGet();
      return new FakeClient(new CountingTransport(closed));
    }, 1)) {
      assertEquals("first", pool.callRemoteFunctionOnce(client -> "first"));
      int closesAfterFirst = closed.get();
      assertTrue(closesAfterFirst > 0);
      assertEquals("second", pool.callRemoteFunctionOnce(client -> "second"));
      assertEquals(2, created.get());
      assertTrue(closed.get() > closesAfterFirst);
    }
  }

  @Test
  void oneShotTimeoutInvalidatesTheConnectionBeforeTheNextCall() {
    AtomicInteger created = new AtomicInteger();
    AtomicInteger closed = new AtomicInteger();
    try (PooledRemoteClient<FakeClient> pool = new PooledRemoteClient<>(() -> {
      created.incrementAndGet();
      return new FakeClient(new CountingTransport(closed));
    }, 1)) {
      assertThrows(RuntimeException.class, () -> pool.callRemoteFunctionOnce(client -> {
        throw new TTransportException(TTransportException.TIMED_OUT, "timed out");
      }));

      assertTrue(closed.get() > 0);
      assertEquals("recovered", pool.callRemoteFunctionOnce(client -> "recovered"));
      assertEquals(2, created.get());
    }
  }

  private static final class FakeClient extends TServiceClient {
    private FakeClient(TTransport transport) {
      super(new TBinaryProtocol(transport));
    }
  }

  private static final class CountingTransport extends TTransport {
    private final AtomicInteger closed;
    private boolean open = true;

    private CountingTransport(AtomicInteger closed) {
      this.closed = closed;
    }

    @Override
    public boolean isOpen() {
      return open;
    }

    @Override
    public void open() {
      open = true;
    }

    @Override
    public void close() {
      open = false;
      closed.incrementAndGet();
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
      return 0;
    }

    @Override
    public void write(byte[] buffer, int offset, int length) {
    }
  }
}
