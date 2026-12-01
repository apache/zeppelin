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
import org.apache.thrift.transport.TTransportException;
import org.apache.zeppelin.interpreter.thrift.RemoteInterpreterEventService;

import java.io.InterruptedIOException;

/** Holds a central producer budget through serialization and the final transport flush. */
public final class ResourceResponseServerProcessor<
    I extends RemoteInterpreterEventService.Iface>
    extends RemoteInterpreterEventService.Processor<I> {
  private final I iface;
  private final long permitWaitMillis;

  public ResourceResponseServerProcessor(I iface) {
    this(iface, ResourceResponseLimits.PERMIT_WAIT_MILLIS);
  }

  ResourceResponseServerProcessor(I iface, long permitWaitMillis) {
    super(iface);
    this.iface = iface;
    this.permitWaitMillis = permitWaitMillis;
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
    try (ResourceResponseLimits.Permit ignored = permit) {
      function.process(message.seqid, input, output, iface);
    }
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
}
