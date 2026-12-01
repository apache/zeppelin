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

import org.apache.thrift.protocol.TBinaryProtocol;
import org.apache.thrift.protocol.TMessage;
import org.apache.thrift.protocol.TMessageType;
import org.apache.thrift.protocol.TProtocol;
import org.apache.thrift.transport.TMemoryBuffer;
import org.apache.thrift.transport.TMemoryInputTransport;
import org.apache.thrift.transport.TTransport;
import org.apache.thrift.transport.TTransportException;
import org.apache.zeppelin.interpreter.thrift.RemoteInterpreterEventService;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ResourceResponseServerProcessorTest {
  @Test
  void deadlineClosesIncompleteRequestsAndReleasesAllProducerPermits() throws Exception {
    AtomicInteger handlerCalls = new AtomicInteger();
    RemoteInterpreterEventService.Iface iface = mock(RemoteInterpreterEventService.Iface.class);
    when(iface.getResource(anyString())).thenAnswer(invocation -> {
      handlerCalls.incrementAndGet();
      return ByteBuffer.allocate(1);
    });
    ResourceResponseServerProcessor<RemoteInterpreterEventService.Iface> processor =
        new ResourceResponseServerProcessor<>(iface, 25, 1_000);

    CountDownLatch readsBlocked =
        new CountDownLatch(ResourceResponseLimits.MAX_CONCURRENT_RESPONSES);
    ExecutorService executor = Executors.newFixedThreadPool(
        ResourceResponseLimits.MAX_CONCURRENT_RESPONSES);
    Future<?>[] requests = new Future<?>[ResourceResponseLimits.MAX_CONCURRENT_RESPONSES];
    try {
      for (int index = 0; index < requests.length; index++) {
        requests[index] = executor.submit(() -> {
          processor.process(incompleteInputProtocol(readsBlocked),
              new TBinaryProtocol(new TMemoryBuffer(128)));
          return null;
        });
      }
      assertTrue(readsBlocked.await(5, TimeUnit.SECONDS));

      TTransportException timeout = assertThrows(TTransportException.class,
          () -> processor.process(inputProtocol(),
              new TBinaryProtocol(new TMemoryBuffer(128))));
      assertEquals(TTransportException.TIMED_OUT, timeout.getType());
      assertEquals(0, handlerCalls.get());

      assertDeadlineFailures(requests);
      processor.process(inputProtocol(), new TBinaryProtocol(new TMemoryBuffer(128)));
      assertEquals(1, handlerCalls.get());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void deadlineClosesLargeResponsesForPeersThatStopReadingAndReleasesPermits()
      throws Exception {
    AtomicInteger handlerCalls = new AtomicInteger();
    RemoteInterpreterEventService.Iface iface = mock(RemoteInterpreterEventService.Iface.class);
    when(iface.getResource(anyString())).thenAnswer(invocation -> {
      handlerCalls.incrementAndGet();
      return ByteBuffer.allocate(1024 * 1024);
    });
    ResourceResponseServerProcessor<RemoteInterpreterEventService.Iface> processor =
        new ResourceResponseServerProcessor<>(iface, 25, 1_000);

    CountDownLatch writesBlocked =
        new CountDownLatch(ResourceResponseLimits.MAX_CONCURRENT_RESPONSES);
    ExecutorService executor = Executors.newFixedThreadPool(
        ResourceResponseLimits.MAX_CONCURRENT_RESPONSES);
    Future<?>[] requests = new Future<?>[ResourceResponseLimits.MAX_CONCURRENT_RESPONSES];
    try {
      for (int index = 0; index < requests.length; index++) {
        requests[index] = executor.submit(() -> {
          processor.process(inputProtocol(),
              new TBinaryProtocol(new BlockingOutputTransport(writesBlocked, 1024)));
          return null;
        });
      }
      assertTrue(writesBlocked.await(5, TimeUnit.SECONDS));
      assertEquals(ResourceResponseLimits.MAX_CONCURRENT_RESPONSES, handlerCalls.get());

      TTransportException timeout = assertThrows(TTransportException.class,
          () -> processor.process(inputProtocol(),
              new TBinaryProtocol(new TMemoryBuffer(128))));
      assertEquals(TTransportException.TIMED_OUT, timeout.getType());
      assertEquals(ResourceResponseLimits.MAX_CONCURRENT_RESPONSES, handlerCalls.get());

      assertDeadlineFailures(requests);
      processor.process(inputProtocol(), new TBinaryProtocol(new TMemoryBuffer(128)));
      assertEquals(ResourceResponseLimits.MAX_CONCURRENT_RESPONSES + 1, handlerCalls.get());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void holdsProducerPermitsThroughGeneratedResponseFlushAndRecovers() throws Exception {
    AtomicInteger handlerCalls = new AtomicInteger();
    RemoteInterpreterEventService.Iface iface = mock(RemoteInterpreterEventService.Iface.class);
    when(iface.getResource(anyString())).thenAnswer(invocation -> {
      handlerCalls.incrementAndGet();
      return ByteBuffer.allocate(1024 * 1024);
    });
    ResourceResponseServerProcessor<RemoteInterpreterEventService.Iface> processor =
        new ResourceResponseServerProcessor<>(iface, 25);

    CountDownLatch flushesBlocked =
        new CountDownLatch(ResourceResponseLimits.MAX_CONCURRENT_RESPONSES);
    CountDownLatch releaseFlushes = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(
        ResourceResponseLimits.MAX_CONCURRENT_RESPONSES);
    Future<?>[] requests = new Future<?>[ResourceResponseLimits.MAX_CONCURRENT_RESPONSES];
    try {
      for (int index = 0; index < requests.length; index++) {
        requests[index] = executor.submit(() -> {
          processor.process(inputProtocol(),
              new TBinaryProtocol(new SlowOutputTransport(flushesBlocked, releaseFlushes)));
          return null;
        });
      }
      assertTrue(flushesBlocked.await(5, TimeUnit.SECONDS));
      assertEquals(ResourceResponseLimits.MAX_CONCURRENT_RESPONSES, handlerCalls.get());

      TTransportException timeout = assertThrows(TTransportException.class,
          () -> processor.process(inputProtocol(),
              new TBinaryProtocol(new TMemoryBuffer(128))));
      assertEquals(TTransportException.TIMED_OUT, timeout.getType());
      assertEquals(ResourceResponseLimits.MAX_CONCURRENT_RESPONSES, handlerCalls.get());

      releaseFlushes.countDown();
      for (Future<?> request : requests) {
        request.get(5, TimeUnit.SECONDS);
      }
      processor.process(inputProtocol(), new TBinaryProtocol(new TMemoryBuffer(128)));
      assertEquals(ResourceResponseLimits.MAX_CONCURRENT_RESPONSES + 1, handlerCalls.get());
    } finally {
      releaseFlushes.countDown();
      executor.shutdownNow();
    }
  }

  private static TProtocol inputProtocol() throws Exception {
    TMemoryBuffer request = new TMemoryBuffer(128);
    RemoteInterpreterEventService.Client client =
        new RemoteInterpreterEventService.Client(new TBinaryProtocol(request));
    client.send_getResource("resource");
    byte[] bytes = Arrays.copyOf(request.getArray(), request.length());
    return new TBinaryProtocol(new TMemoryInputTransport(bytes));
  }

  private static TProtocol incompleteInputProtocol(CountDownLatch readsBlocked) throws Exception {
    TMemoryBuffer request = new TMemoryBuffer(128);
    TBinaryProtocol protocol = new TBinaryProtocol(request);
    protocol.writeMessageBegin(new TMessage("getResource", TMessageType.CALL, 0));
    byte[] bytes = Arrays.copyOf(request.getArray(), request.length());
    return new TBinaryProtocol(new BlockingInputTransport(bytes, readsBlocked));
  }

  private static void assertDeadlineFailures(Future<?>[] requests) {
    for (Future<?> request : requests) {
      ExecutionException failure = assertThrows(ExecutionException.class,
          () -> request.get(5, TimeUnit.SECONDS));
      assertTrue(failure.getCause() instanceof TTransportException);
    }
  }

  private static final class BlockingInputTransport extends TTransport {
    private final byte[] bytes;
    private final CountDownLatch readsBlocked;
    private int position;
    private boolean open = true;
    private boolean blockReported;

    private BlockingInputTransport(byte[] bytes, CountDownLatch readsBlocked) {
      this.bytes = bytes;
      this.readsBlocked = readsBlocked;
    }

    @Override
    public synchronized boolean isOpen() {
      return open;
    }

    @Override
    public synchronized void open() {
      open = true;
    }

    @Override
    public synchronized void close() {
      open = false;
      notifyAll();
    }

    @Override
    public synchronized int read(byte[] buffer, int offset, int length)
        throws TTransportException {
      if (position < bytes.length) {
        int count = Math.min(length, bytes.length - position);
        System.arraycopy(bytes, position, buffer, offset, count);
        position += count;
        return count;
      }
      if (!blockReported) {
        blockReported = true;
        readsBlocked.countDown();
      }
      while (open) {
        try {
          wait();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new TTransportException(TTransportException.TIMED_OUT, e);
        }
      }
      throw new TTransportException(TTransportException.NOT_OPEN, "Request transport closed");
    }

    @Override
    public void write(byte[] buffer, int offset, int length) {
      throw new UnsupportedOperationException();
    }
  }

  private static final class BlockingOutputTransport extends TTransport {
    private final CountDownLatch writesBlocked;
    private final int blockAfterBytes;
    private int bytesWritten;
    private boolean open = true;
    private boolean blockReported;

    private BlockingOutputTransport(CountDownLatch writesBlocked, int blockAfterBytes) {
      this.writesBlocked = writesBlocked;
      this.blockAfterBytes = blockAfterBytes;
    }

    @Override
    public synchronized boolean isOpen() {
      return open;
    }

    @Override
    public synchronized void open() {
      open = true;
    }

    @Override
    public synchronized void close() {
      open = false;
      notifyAll();
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
      return 0;
    }

    @Override
    public synchronized void write(byte[] buffer, int offset, int length)
        throws TTransportException {
      if (bytesWritten + length < blockAfterBytes) {
        bytesWritten += length;
        return;
      }
      if (!blockReported) {
        blockReported = true;
        writesBlocked.countDown();
      }
      while (open) {
        try {
          wait();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new TTransportException(TTransportException.TIMED_OUT, e);
        }
      }
      throw new TTransportException(TTransportException.NOT_OPEN, "Response transport closed");
    }
  }

  private static final class SlowOutputTransport extends TTransport {
    private final CountDownLatch flushesBlocked;
    private final CountDownLatch releaseFlushes;

    private SlowOutputTransport(
        CountDownLatch flushesBlocked, CountDownLatch releaseFlushes) {
      this.flushesBlocked = flushesBlocked;
      this.releaseFlushes = releaseFlushes;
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
      return 0;
    }

    @Override
    public void write(byte[] buffer, int offset, int length) {
    }

    @Override
    public void flush() throws TTransportException {
      flushesBlocked.countDown();
      try {
        if (!releaseFlushes.await(5, TimeUnit.SECONDS)) {
          throw new TTransportException(
              TTransportException.TIMED_OUT, "Slow response flush was not released");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new TTransportException(TTransportException.TIMED_OUT, e);
      }
    }
  }
}
