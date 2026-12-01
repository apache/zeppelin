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

import org.apache.zeppelin.tabledata.ColumnDef;
import org.apache.zeppelin.tabledata.Row;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamConstants;
import java.io.Serializable;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResourceResponseDeserializerTest {
  // Serialized with the pre-patch Resource declaration shared by the frozen master
  // and 0.12 bases, using the Java 11 class-file ABI. Keep this independent of
  // Resource.serializeObject so a declaration change cannot silently regenerate it.
  private static final String PRE_PATCH_RESOURCE_FIXTURE =
      "rO0ABXNyACVvcmcuYXBhY2hlLnplcHBlbGluLnJlc291cmNlLlJlc291cmNl5QNbI3Mmr4gCAANaAAxz"
          + "ZXJpYWxpemFibGVMAAljbGFzc05hbWV0ABJMamF2YS9sYW5nL1N0cmluZztMAApyZXNvdXJjZUlkdAAp"
          + "TG9yZy9hcGFjaGUvemVwcGVsaW4vcmVzb3VyY2UvUmVzb3VyY2VJZDt4cAF0ABBqYXZhLmxhbmcuU3Ry"
          + "aW5nc3IAJ29yZy5hcGFjaGUuemVwcGVsaW4ucmVzb3VyY2UuUmVzb3VyY2VJZKPNww1TRgwIAgAETAAE"
          + "bmFtZXEAfgABTAAGbm90ZUlkcQB+AAFMAAtwYXJhZ3JhcGhJZHEAfgABTAAOcmVzb3VyY2VQb29sSWRx"
          + "AH4AAXhwdAAEbmFtZXQABG5vdGV0AAlwYXJhZ3JhcGh0AARwb29s";

  @Test
  void readsPrePatchJava11ResourceFixture() throws Exception {
    Object decoded = ResourceResponseDeserializer.deserializeResourceResponse(
        ByteBuffer.wrap(Base64.getDecoder().decode(PRE_PATCH_RESOURCE_FIXTURE)));

    assertTrue(decoded instanceof Resource);
    Resource resource = (Resource) decoded;
    assertTrue(resource.isSerializable());
    assertEquals("java.lang.String", resource.getClassName());
    assertEquals("pool", resource.getResourceId().getResourcePoolId());
    assertEquals("note", resource.getResourceId().getNoteId());
    assertEquals("paragraph", resource.getResourceId().getParagraphId());
    assertEquals("name", resource.getResourceId().getName());
  }

  @Test
  void acceptsTheDocumentedDataOnlyCompatibilityCorpus() throws Exception {
    assertNull(ResourceResponseDeserializer.deserializeResourceResponse(
        ResourceResponseSerializer.serializeResourceResponse(null)));
    assertEquals("text", roundTrip("text"));
    assertEquals(true, roundTrip(true));
    assertEquals('z', roundTrip('z'));
    assertEquals((byte) 1, roundTrip((byte) 1));
    assertEquals((short) 2, roundTrip((short) 2));
    assertEquals(3, roundTrip(3));
    assertEquals(4L, roundTrip(4L));
    assertEquals(5.0F, roundTrip(5.0F));
    assertEquals(6.0D, roundTrip(6.0D));
    assertEquals(ColumnDef.TYPE.STRING, roundTrip(ColumnDef.TYPE.STRING));

    assertArrayEquals(new int[] {1, 2, 3}, (int[]) roundTrip(new int[] {1, 2, 3}));
    assertArrayEquals(new String[] {"a", "b"},
        (String[]) roundTrip(new String[] {"a", "b"}));
    assertArrayEquals(new Object[] {"a", 1, true},
        (Object[]) roundTrip(new Object[] {"a", 1, true}));

    ColumnDef[] columns = new ColumnDef[] {
        new ColumnDef("name", ColumnDef.TYPE.STRING),
        new ColumnDef("count", ColumnDef.TYPE.INT)
    };
    ColumnDef[] copiedColumns = (ColumnDef[]) roundTrip(columns);
    assertNotSame(columns, copiedColumns);
    assertNotSame(columns[0], copiedColumns[0]);
    assertEquals("name", copiedColumns[0].name());
    assertEquals(ColumnDef.TYPE.INT, copiedColumns[1].type());

    Row row = new Row(new Object[] {"example", 7L});
    Row copiedRow = (Row) roundTrip(row);
    assertNotSame(row, copiedRow);
    assertNotSame(row.get(), copiedRow.get());
    assertArrayEquals(new Object[] {"example", 7L}, copiedRow.get());

    LocalResourcePool pool = new LocalResourcePool("pool");
    pool.put("note", "paragraph", "value", "text");
    Resource resource = pool.get("note", "paragraph", "value");
    Resource copiedResource = (Resource) roundTrip(resource);
    assertNotSame(resource, copiedResource);
    assertNotSame(resource.getResourceId(), copiedResource.getResourceId());
    assertEquals(resource.getResourceId(), copiedResource.getResourceId());
    assertEquals(resource.getClassName(), copiedResource.getClassName());
    assertEquals(resource.isSerializable(), copiedResource.isSerializable());
  }

  @Test
  void rejectsLegacyMissingResponsesInsteadOfTreatingThemAsNull() {
    assertThrows(IOException.class,
        () -> ResourceResponseDeserializer.deserializeResourceResponse(null));
    assertThrows(IOException.class,
        () -> ResourceResponseDeserializer.deserializeResourceResponse(ByteBuffer.allocate(0)));
  }

  @Test
  void acceptsLargePrimitiveArraysWithoutCountingElementsAsObjects() throws Exception {
    int length = ResourceResponseDeserializer.MAX_REFERENCE_ARRAY_LENGTH + 1;
    byte[] bytes = new byte[length];
    int[] integers = new int[length];
    long[] longs = new long[length];
    bytes[length - 1] = 1;
    integers[length - 1] = 2;
    longs[length - 1] = 3L;

    assertArrayEquals(bytes, (byte[]) roundTrip(bytes));
    assertArrayEquals(integers, (int[]) roundTrip(integers));
    assertArrayEquals(longs, (long[]) roundTrip(longs));
  }

  @Test
  void preservesSharedReferencesButDefensivelyCopiesMutableValues() throws Exception {
    Row shared = new Row(new Object[] {"value"});
    Object[] copied = (Object[]) roundTrip(new Object[] {shared, shared});

    assertSame(copied[0], copied[1]);
    assertNotSame(shared, copied[0]);
  }

  @Test
  void rejectsForbiddenValuesNestedInsideThePermittedSchema() throws Exception {
    assertRejected(new Object[] {"value", new UnknownValue()});
    assertRejected(new Row(new Object[] {"value", new UnknownValue()}));
    assertRejected(new Serializable[] {"value"});
  }

  @Test
  void rejectsCollectionImplementationsAndTheirImplementationFields() throws Exception {
    ArrayList<String> arrayList = new ArrayList<>();
    arrayList.add("value");
    LinkedList<String> linkedList = new LinkedList<>();
    linkedList.add("value");
    HashMap<String, String> hashMap = new HashMap<>();
    hashMap.put("key", "value");
    HashSet<String> hashSet = new HashSet<>();
    hashSet.add("value");
    TreeMap<String, String> treeMap = new TreeMap<>(new SerializableComparator());
    treeMap.put("key", "value");
    CustomList customList = new CustomList();
    customList.add("value");
    CustomMap customMap = new CustomMap();
    customMap.put("key", "value");
    CustomSet customSet = new CustomSet();
    customSet.add("value");

    for (Object value : new Object[] {
        arrayList, linkedList, hashMap, hashSet, treeMap,
        customList, customMap, customSet,
        List.of("value"), Map.of("key", "value"), Set.of("value")
    }) {
      assertRejected(value);
    }
  }

  @Test
  void rejectsComparatorsFunctionsProxiesLambdasClassesAndUnknownEnums() throws Exception {
    SerializableComparator comparator = new SerializableComparator();
    SerializableFunction function = value -> value;
    Object proxy = Proxy.newProxyInstance(
        getClass().getClassLoader(),
        new Class<?>[] {Runnable.class, Serializable.class},
        new SerializableInvocationHandler());

    for (Object value : new Object[] {
        comparator, function, proxy, String.class, UnknownValue.class, UnknownEnum.VALUE
    }) {
      assertRejected(value);
    }
  }

  @Test
  void rejectsUnknownClassesBeforeSerializationCallbacksCanRun() throws Exception {
    ReadObjectValue.readObjectCalled = false;
    assertRejected(new ReadObjectValue());
    assertFalse(ReadObjectValue.readObjectCalled);

    ReadResolveValue.readResolveCalled = false;
    assertRejected(new ReadResolveValue());
    assertFalse(ReadResolveValue.readResolveCalled);
  }

  @Test
  void senderRejectsUnsupportedValuesBeforeSerializationHooksOrAllocationsRun() {
    WriteReplaceString.writeReplaceCalled = false;
    assertThrows(IOException.class,
        () -> ResourceResponseSerializer.serializeResourceResponse(new WriteReplaceString()));
    assertFalse(WriteReplaceString.writeReplaceCalled);

    PreLimitAllocationValue.writeObjectCalled = false;
    PreLimitAllocationValue.allocated = null;
    assertThrows(IOException.class,
        () -> ResourceResponseSerializer.serializeResourceResponse(
            new PreLimitAllocationValue()));
    assertFalse(PreLimitAllocationValue.writeObjectCalled);
    assertNull(PreLimitAllocationValue.allocated);

    assertThrows(IOException.class,
        () -> ResourceResponseSerializer.serializeResourceResponse(
            new Object[] {"value", new UnknownValue()}));
    assertThrows(IOException.class,
        () -> ResourceResponseSerializer.serializeResourceResponse(
            new Serializable[] {"value"}));
  }

  @Test
  void senderBoundsTheEncodedStreamBeforeGrowingPastTheWireLimit() {
    byte[] primitivePayload =
        new byte[ResourceResponseDeserializer.MAX_TOTAL_PRIMITIVE_ARRAY_BYTES];
    String threeByteCharacters = "\u0800".repeat(
        ResourceResponseDeserializer.MAX_TOTAL_STRING_BYTES / 3);

    IOException failure = assertThrows(IOException.class,
        () -> ResourceResponseSerializer.serializeResourceResponse(
            new Object[] {primitivePayload, threeByteCharacters}));
    assertEquals("Remote resource response exceeds the byte limit", failure.getMessage());
  }

  @Test
  void senderReservesTheCompleteThriftResponseEnvelope() throws Exception {
    byte[] primitivePayload =
        new byte[ResourceResponseDeserializer.MAX_TOTAL_PRIMITIVE_ARRAY_BYTES];
    int maximumThreeByteCharacters =
        ResourceResponseDeserializer.MAX_TOTAL_STRING_BYTES / 3;
    String atLimit = "\u0800".repeat(maximumThreeByteCharacters - 39);
    ByteBuffer encoded = ResourceResponseSerializer.serializeResourceResponse(
        new Object[] {primitivePayload, atLimit});
    assertEquals(ResourceResponseLimits.MAX_SERIALIZED_RESPONSE_BYTES - 2,
        encoded.remaining());
    assertNotNull(ResourceResponseDeserializer.deserializeResourceResponse(encoded));

    String overLimit = "\u0800".repeat(maximumThreeByteCharacters - 38);
    IOException failure = assertThrows(IOException.class,
        () -> ResourceResponseSerializer.serializeResourceResponse(
            new Object[] {primitivePayload, overLimit}));
    assertEquals("Remote resource response exceeds the byte limit", failure.getMessage());
  }

  @Test
  void senderAndReceiverEnforceIndependentStandardAndModifiedUtfBudgets() throws Exception {
    String modifiedUtfAtLimit = "\0".repeat(
        ResourceResponseDeserializer.MAX_TOTAL_STRING_BYTES / 2);
    Object[] repeatedIdentity = new Object[] {modifiedUtfAtLimit, modifiedUtfAtLimit};
    Object[] copied = (Object[]) roundTrip(repeatedIdentity);
    assertEquals(modifiedUtfAtLimit, copied[0]);
    assertSame(copied[0], copied[1]);

    assertThrows(IOException.class,
        () -> ResourceResponseSerializer.serializeResourceResponse(modifiedUtfAtLimit + "\0"));

    String supplementary = "\ud83d\ude00";
    String supplementaryAtLimit = supplementary.repeat(
        ResourceResponseDeserializer.MAX_TOTAL_STRING_BYTES / 6);
    assertEquals(supplementaryAtLimit, roundTrip(supplementaryAtLimit));
    assertThrows(IOException.class,
        () -> ResourceResponseSerializer.serializeResourceResponse(
            supplementaryAtLimit + supplementary));
  }

  @Test
  void acceptsArraysAndWrappersAtTheExactGraphDepthLimit() throws Exception {
    for (Object leaf : new Object[] {
        "leaf", true, 'z', (byte) 1, (short) 2, 3, 4L, 5.0F, 6.0D,
        ColumnDef.TYPE.STRING, new byte[] {7}
    }) {
      assertNotNull(roundTrip(nestedObjectArrays(
          ResourceResponseDeserializer.MAX_DEPTH - 1, leaf)));
    }
  }

  @Test
  void rejectsArraysAndWrappersBeyondTheExactGraphDepthLimit() throws Exception {
    Object beyondLimit = nestedObjectArrays(ResourceResponseDeserializer.MAX_DEPTH, 3);

    IOException senderFailure = assertThrows(IOException.class,
        () -> ResourceResponseSerializer.serializeResourceResponse(beyondLimit));
    assertEquals("Remote resource response exceeds the depth limit", senderFailure.getMessage());
    assertRejected(beyondLimit);
  }

  @Test
  void acceptsRowsAtTheExactGraphDepthLimitAndRejectsTheNextLevel() throws Exception {
    Object rows = nestedRows((ResourceResponseDeserializer.MAX_DEPTH - 2) / 2, "leaf");
    Object atLimit = new Object[] {rows};
    assertNotNull(roundTrip(atLimit));

    Object beyondLimit = new Object[] {atLimit};
    IOException senderFailure = assertThrows(IOException.class,
        () -> ResourceResponseSerializer.serializeResourceResponse(beyondLimit));
    assertEquals("Remote resource response exceeds the depth limit", senderFailure.getMessage());
    assertRejected(beyondLimit);
  }

  @Test
  void senderRejectsSerializationReferenceOverheadThatTheReceiverWouldReject() {
    assertThrows(IOException.class,
        () -> ResourceResponseSerializer.serializeResourceResponse(
            new Object[ResourceResponseDeserializer.MAX_REFERENCE_ARRAY_LENGTH]));
  }

  @Test
  void rejectsCyclicDeepLargeAndReferenceHeavyGraphs() throws Exception {
    Object[] cycle = new Object[1];
    cycle[0] = cycle;
    assertRejected(cycle);

    Object deep = "leaf";
    for (int i = 0; i < ResourceResponseDeserializer.MAX_DEPTH + 2; i++) {
      deep = new Object[] {deep};
    }
    assertRejected(deep);

    assertRejected(new Object[ResourceResponseDeserializer.MAX_REFERENCE_ARRAY_LENGTH + 1]);

    Object[] references =
        new Object[ResourceResponseDeserializer.MAX_REFERENCE_ARRAY_LENGTH];
    for (int i = 0; i < references.length; i++) {
      references[i] = new String(Integer.toString(i));
    }
    assertRejected(references);
  }

  @Test
  void enforcesCumulativeTraversalAndStringBudgets() throws Exception {
    assertTrue(ResourceResponseDeserializer.MAX_REFERENCE_ARRAY_LENGTH
        <= ResourceResponseDeserializer.MAX_REFERENCES);

    int primitiveHalf = ResourceResponseDeserializer.MAX_TOTAL_PRIMITIVE_ARRAY_BYTES / 2 + 1;
    assertRejected(new byte[
        ResourceResponseDeserializer.MAX_TOTAL_PRIMITIVE_ARRAY_BYTES + 1]);
    assertRejected(new Object[] {new byte[primitiveHalf], new byte[primitiveHalf]});
    assertRejected(new byte[ResourceResponseDeserializer.MAX_BYTES]);

    Object[] edgeHeavy = new Object[ResourceResponseDeserializer.MAX_GRAPH_EDGES - 1];
    edgeHeavy[0] = new ResourceId("pool", "name");
    assertRejected(edgeHeavy);

    Object[] heapHeavy = new Object[32_000];
    for (int index = 0; index < heapHeavy.length; index++) {
      heapHeavy[index] = new String(Integer.toString(index));
    }
    assertRejected(heapHeavy);

    assertRejected("x".repeat(ResourceResponseDeserializer.MAX_TOTAL_STRING_BYTES + 1));
  }

  @Test
  void rejectsOversizedTruncatedMalformedAndTrailingStreams() throws Exception {
    assertThrows(IOException.class, () -> ResourceResponseDeserializer.deserializeResourceResponse(
        ByteBuffer.allocate(ResourceResponseDeserializer.MAX_BYTES + 1)));
    assertThrows(IOException.class, () -> ResourceResponseDeserializer.deserializeResourceResponse(
        ByteBuffer.wrap(new byte[] {1, 2, 3, 4})));

    ByteBuffer serialized = Resource.serializeObject("value");
    byte[] bytes = new byte[serialized.remaining() - 1];
    serialized.get(bytes);
    assertThrows(IOException.class,
        () -> ResourceResponseDeserializer.deserializeResourceResponse(ByteBuffer.wrap(bytes)));

    ByteArrayOutputStream output = new ByteArrayOutputStream();
    try (ObjectOutputStream objects = new ObjectOutputStream(output)) {
      objects.writeObject("first");
      objects.writeObject("second");
    }
    assertThrows(IOException.class,
        () -> ResourceResponseDeserializer.deserializeResourceResponse(
            ByteBuffer.wrap(output.toByteArray())));
  }

  @Test
  void rejectsDescriptorFieldAnnotationResetAndProxyBombsDuringPreflight() throws Exception {
    byte[] fieldBomb = Base64.getDecoder().decode(PRE_PATCH_RESOURCE_FIXTURE);
    int fieldCount = descriptorFieldCountOffset(fieldBomb, Resource.class.getName());
    fieldBomb[fieldCount] = 0x7f;
    fieldBomb[fieldCount + 1] = (byte) 0xff;
    assertRejectedBytes(fieldBomb);

    ByteBuffer serializedRow = Resource.serializeObject(new Row(new Object[] {"value"}));
    byte[] nestedFieldBomb = new byte[serializedRow.remaining()];
    serializedRow.get(nestedFieldBomb);
    int nestedFieldCount = descriptorFieldCountOffset(nestedFieldBomb, Row.class.getName());
    nestedFieldBomb[nestedFieldCount] = 0x7f;
    nestedFieldBomb[nestedFieldCount + 1] = (byte) 0xff;
    assertRejectedBytes(nestedFieldBomb);

    byte[] annotationBomb = Base64.getDecoder().decode(PRE_PATCH_RESOURCE_FIXTURE);
    int annotationEnd = descriptorAnnotationEndOffset(
        annotationBomb, Resource.class.getName());
    annotationBomb[annotationEnd] = ObjectStreamConstants.TC_BLOCKDATA;
    assertRejectedBytes(annotationBomb);

    byte[] proxyBomb = Base64.getDecoder().decode(PRE_PATCH_RESOURCE_FIXTURE);
    int descriptorName = indexOf(
        proxyBomb, Resource.class.getName().getBytes(StandardCharsets.UTF_8));
    proxyBomb[descriptorName - 3] = ObjectStreamConstants.TC_PROXYCLASSDESC;
    assertRejectedBytes(proxyBomb);

    ByteBuffer resetStream = Resource.serializeObject("value");
    byte[] resetBomb = new byte[resetStream.remaining()];
    resetStream.get(resetBomb);
    resetBomb[4] = ObjectStreamConstants.TC_RESET;
    assertRejectedBytes(resetBomb);
  }

  @Test
  void readsOnlyRemainingBytesWithoutChangingTheCallerBuffer() throws Exception {
    ByteBuffer serialized = Resource.serializeObject("value");
    ByteBuffer response = ByteBuffer.allocate(serialized.remaining() + 1);
    response.put((byte) 0).put(serialized).flip();
    response.position(1);

    assertEquals("value", ResourceResponseDeserializer.deserializeResourceResponse(response));
    assertEquals(1, response.position());
  }

  private Object roundTrip(Object value) throws Exception {
    return ResourceResponseDeserializer.deserializeResourceResponse(
        ResourceResponseSerializer.serializeResourceResponse(value));
  }

  private static Object nestedObjectArrays(int count, Object leaf) {
    Object value = leaf;
    for (int index = 0; index < count; index++) {
      value = new Object[] {value};
    }
    return value;
  }

  private static Object nestedRows(int count, Object leaf) {
    Object value = leaf;
    for (int index = 0; index < count; index++) {
      value = new Row(new Object[] {value});
    }
    return value;
  }

  private void assertRejected(Object value) throws Exception {
    ByteBuffer serialized = Resource.serializeObject(value);
    assertThrows(IOException.class,
        () -> ResourceResponseDeserializer.deserializeResourceResponse(serialized),
        () -> "Expected the wire value for " + value.getClass().getName() + " to be rejected");
  }

  private void assertRejectedBytes(byte[] value) {
    assertThrows(IOException.class,
        () -> ResourceResponseDeserializer.deserializeResourceResponse(ByteBuffer.wrap(value)));
  }

  private static int descriptorFieldCountOffset(byte[] stream, String className) {
    int name = indexOf(stream, className.getBytes(StandardCharsets.UTF_8));
    if (name < 3 || stream[name - 3] != ObjectStreamConstants.TC_CLASSDESC) {
      throw new AssertionError("Class descriptor not found: " + className);
    }
    return name + className.length() + Long.BYTES + 1;
  }

  private static int descriptorAnnotationEndOffset(byte[] stream, String className) {
    int fieldCountOffset = descriptorFieldCountOffset(stream, className);
    int fieldCount = ((stream[fieldCountOffset] & 0xff) << 8)
        | (stream[fieldCountOffset + 1] & 0xff);
    int position = fieldCountOffset + 2;
    for (int index = 0; index < fieldCount; index++) {
      int typeCode = stream[position++] & 0xff;
      int nameLength = ((stream[position] & 0xff) << 8) | (stream[position + 1] & 0xff);
      position += 2 + nameLength;
      if (typeCode == 'L' || typeCode == '[') {
        int token = stream[position++] & 0xff;
        if (token == ObjectStreamConstants.TC_STRING) {
          int typeLength = ((stream[position] & 0xff) << 8)
              | (stream[position + 1] & 0xff);
          position += 2 + typeLength;
        } else if (token == ObjectStreamConstants.TC_REFERENCE) {
          position += Integer.BYTES;
        } else {
          throw new AssertionError("Unexpected descriptor string token: " + token);
        }
      }
    }
    return position;
  }

  private static int indexOf(byte[] bytes, byte[] target) {
    outer:
    for (int index = 0; index <= bytes.length - target.length; index++) {
      for (int offset = 0; offset < target.length; offset++) {
        if (bytes[index + offset] != target[offset]) {
          continue outer;
        }
      }
      return index;
    }
    return -1;
  }

  private static class UnknownValue implements Serializable {
    private static final long serialVersionUID = 1L;
  }

  private enum UnknownEnum {
    VALUE
  }

  private static class CustomList extends ArrayList<String> {
    private static final long serialVersionUID = 1L;
  }

  private static class CustomMap extends HashMap<String, String> {
    private static final long serialVersionUID = 1L;
  }

  private static class CustomSet extends HashSet<String> {
    private static final long serialVersionUID = 1L;
  }

  private static class SerializableComparator implements Comparator<String>, Serializable {
    private static final long serialVersionUID = 1L;

    @Override
    public int compare(String left, String right) {
      return left.compareTo(right);
    }
  }

  private interface SerializableFunction extends Function<String, String>, Serializable {
  }

  private static class SerializableInvocationHandler
      implements InvocationHandler, Serializable {
    private static final long serialVersionUID = 1L;

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      return null;
    }
  }

  private static class ReadObjectValue implements Serializable {
    private static final long serialVersionUID = 1L;
    private static boolean readObjectCalled;

    private void readObject(ObjectInputStream input) throws IOException, ClassNotFoundException {
      readObjectCalled = true;
      input.defaultReadObject();
    }
  }

  private static class ReadResolveValue implements Serializable {
    private static final long serialVersionUID = 1L;
    private static boolean readResolveCalled;

    private Object readResolve() {
      readResolveCalled = true;
      return "resolved";
    }
  }

  private static class WriteReplaceString implements Serializable {
    private static final long serialVersionUID = 1L;
    private static boolean writeReplaceCalled;

    private Object writeReplace() {
      writeReplaceCalled = true;
      return "replacement";
    }
  }

  private static class PreLimitAllocationValue implements Serializable {
    private static final long serialVersionUID = 1L;
    private static boolean writeObjectCalled;
    private static byte[] allocated;

    private void writeObject(ObjectOutputStream output) throws IOException {
      writeObjectCalled = true;
      allocated = new byte[ResourceResponseLimits.MAX_MESSAGE_BYTES + 1];
      output.write(allocated);
    }
  }
}
