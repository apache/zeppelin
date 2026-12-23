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

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/** Serializer for the remote resource response wire contract. */
public final class ResourceResponseSerializer {
  private ResourceResponseSerializer() {
  }

  /**
   * Serializes every supported value, including null, as a complete bounded stream.
   * The caller's graph is validated and copied before ObjectOutputStream is constructed, so an
   * unsupported value cannot run serialization callbacks or make the writer grow without bound.
   */
  public static ByteBuffer serializeResourceResponse(Object value) throws IOException {
    Object dataOnlyValue =
        ResourceResponseDeserializer.copyResourceResponseForSerialization(value);
    BoundedByteArrayOutputStream output =
        new BoundedByteArrayOutputStream(ResourceResponseLimits.MAX_SERIALIZED_RESPONSE_BYTES);
    try (ObjectOutputStream objectOutput = new ObjectOutputStream(output)) {
      objectOutput.writeObject(dataOnlyValue);
    }
    ByteBuffer response = output.toByteBuffer();
    ResourceResponseDeserializer.validateSerializedResourceResponse(response);
    return response;
  }

  private static final class BoundedByteArrayOutputStream extends OutputStream {
    private static final int INITIAL_CAPACITY = 256;

    private final int limit;
    private byte[] buffer;
    private int count;

    private BoundedByteArrayOutputStream(int limit) {
      this.limit = limit;
      this.buffer = new byte[Math.min(INITIAL_CAPACITY, limit)];
    }

    @Override
    public void write(int value) throws IOException {
      ensureCapacity(1);
      buffer[count++] = (byte) value;
    }

    @Override
    public void write(byte[] values, int offset, int length) throws IOException {
      if (values == null) {
        throw new NullPointerException("values");
      }
      if (offset < 0 || length < 0 || offset > values.length - length) {
        throw new IndexOutOfBoundsException();
      }
      ensureCapacity(length);
      System.arraycopy(values, offset, buffer, count, length);
      count += length;
    }

    private void ensureCapacity(int additionalBytes) throws IOException {
      if (additionalBytes < 0 || count > limit - additionalBytes) {
        throw new IOException("Remote resource response exceeds the byte limit");
      }
      int required = count + additionalBytes;
      if (required <= buffer.length) {
        return;
      }
      int doubled = buffer.length > limit / 2 ? limit : buffer.length * 2;
      int capacity = Math.max(required, doubled);
      byte[] replacement = new byte[capacity];
      System.arraycopy(buffer, 0, replacement, 0, count);
      buffer = replacement;
    }

    private ByteBuffer toByteBuffer() {
      return ByteBuffer.wrap(buffer, 0, count).slice();
    }
  }
}
