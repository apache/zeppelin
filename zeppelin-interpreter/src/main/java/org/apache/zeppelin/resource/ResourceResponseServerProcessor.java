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

import org.apache.thrift.ProcessFunction;
import org.apache.thrift.TApplicationException;
import org.apache.thrift.TBase;
import org.apache.thrift.TException;
import org.apache.thrift.protocol.TMessage;
import org.apache.thrift.protocol.TMessageType;
import org.apache.thrift.protocol.TProtocol;
import org.apache.thrift.protocol.TProtocolUtil;
import org.apache.thrift.protocol.TType;
import org.apache.thrift.transport.TSocket;
import org.apache.thrift.transport.TTransport;
import org.apache.thrift.transport.TTransportException;
import org.apache.zeppelin.interpreter.thrift.RemoteInterpreterEventService;

import java.io.InterruptedIOException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Holds a central producer budget through request decoding and the final response flush. */
public final class ResourceResponseServerProcessor<
    I extends RemoteInterpreterEventService.Iface>
    extends RemoteInterpreterEventService.Processor<I> {
  private static final ScheduledThreadPoolExecutor DEADLINE_EXECUTOR = createDeadlineExecutor();

  private final I iface;
  private final long permitWaitMillis;
  private final long responseDeadlineMillis;

  public ResourceResponseServerProcessor(I iface) {
    this(iface, ResourceResponseLimits.PERMIT_WAIT_MILLIS,
        ResourceResponseLimits.RPC_SERVER_RESPONSE_TIMEOUT_MILLIS);
  }

  ResourceResponseServerProcessor(I iface, long permitWaitMillis) {
    this(iface, permitWaitMillis, ResourceResponseLimits.RPC_SERVER_RESPONSE_TIMEOUT_MILLIS);
  }

  ResourceResponseServerProcessor(
      I iface, long permitWaitMillis, long responseDeadlineMillis) {
    super(iface);
    if (responseDeadlineMillis <= 0) {
      throw new IllegalArgumentException("Response deadline must be positive");
    }
    this.iface = iface;
    this.permitWaitMillis = permitWaitMillis;
    this.responseDeadlineMillis = responseDeadlineMillis;
  }

  @Override
  public void process(TProtocol input, TProtocol output) throws TException {
    TMessage message = input.readMessageBegin();
    ProcessFunction<I, ? extends TBase> function = getProcessMapView().get(message.name);
    if (function == null) {
      rejectUnknownMethod(input, output, message);
      return;
    }

    if (!isResourceResponseMethod(message.name)) {
      function.process(message.seqid, input, output, iface);
      return;
    }

    ResourceResponseLimits.Permit permit;
    try {
      permit = ResourceResponseLimits.acquireProducer(permitWaitMillis);
    } catch (InterruptedIOException e) {
      throw new TTransportException(
          TTransportException.TIMED_OUT,
          "Remote resource response producer slot unavailable", e);
    }
    // Resources close in reverse order, so the one-shot transport closes before permit release.
    try (ResourceResponseLimits.Permit permitScope = permit;
         ProducerDeadline deadlineScope = new ProducerDeadline(
             input.getTransport(), output.getTransport(), responseDeadlineMillis)) {
      function.process(message.seqid, input, output, iface);
    }
  }

  private static ScheduledThreadPoolExecutor createDeadlineExecutor() {
    ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
      Thread thread = new Thread(runnable, "resource-response-deadline");
      thread.setDaemon(true);
      return thread;
    });
    executor.setRemoveOnCancelPolicy(true);
    return executor;
  }

  private static boolean isResourceResponseMethod(String methodName) {
    return "getResource".equals(methodName) || "invokeMethod".equals(methodName);
  }

  private static void rejectUnknownMethod(
      TProtocol input, TProtocol output, TMessage message) throws TException {
    TProtocolUtil.skip(input, TType.STRUCT);
    input.readMessageEnd();
    TApplicationException exception = new TApplicationException(
        TApplicationException.UNKNOWN_METHOD, "Invalid method name");
    output.writeMessageBegin(
        new TMessage(message.name, TMessageType.EXCEPTION, message.seqid));
    exception.write(output);
    output.writeMessageEnd();
    output.getTransport().flush();
  }

  /**
   * Closes both sides of the one-shot call when its absolute deadline expires. Closing an accepted
   * socket interrupts both incomplete argument reads and writes to a peer that stopped reading.
   * Normal completion also closes the transports, but only after the generated final flush.
   */
  private static final class ProducerDeadline implements AutoCloseable {
    private final TTransport input;
    private final TTransport output;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ScheduledFuture<?> deadline;

    private ProducerDeadline(TTransport input, TTransport output, long deadlineMillis) {
      this.input = input;
      this.output = output;
      if (input instanceof TSocket) {
        ((TSocket) input).setSocketTimeout(
            (int) Math.min(Integer.MAX_VALUE, deadlineMillis));
      }
      this.deadline = DEADLINE_EXECUTOR.schedule(
          this::closeTransports, deadlineMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
      deadline.cancel(false);
      closeTransports();
    }

    private void closeTransports() {
      if (closed.compareAndSet(false, true)) {
        input.close();
        if (output != input) {
          output.close();
        }
      }
    }
  }
}
