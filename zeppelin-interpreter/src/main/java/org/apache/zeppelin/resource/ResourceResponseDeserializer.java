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

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.InvalidObjectException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import java.io.ObjectStreamConstants;
import java.io.ObjectStreamField;
import java.io.Serializable;
import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Deserializes the data-only values supported by the distributed resource pool.
 *
 * <p>The complete schema is null, strings, primitive wrappers, {@link ColumnDef.TYPE}, primitive
 * arrays, and arrays whose declared leaf component is {@code Object} or one of those concrete
 * value classes (including {@link Resource}, {@link ResourceId}, {@link ColumnDef}, and
 * {@link Row}) and whose elements are in this schema. Interface arrays such as
 * {@code Serializable[]} are not part of the schema. Responses are limited to 8 MiB on the wire,
 * depth 32,
 * 50,000 references, 50,000 reference-array slots and graph edges, 100,000 visited decoded values,
 * 4 MiB of primitive-array payload, an independent 4 MiB limit for decoded string data measured
 * as standard UTF-8, a separate 4 MiB limit for Java serialization string payloads measured as
 * modified UTF-8, and a 16 MiB estimate for decoded values plus defensive copies. The two string
 * counters are independent: {@code U+0000} counts as two modified UTF-8 bytes instead of one
 * standard UTF-8 byte, and a supplementary character counts as six instead of four. Primitive
 * elements consume their byte budget, not decoded-value slots.
 */
public final class ResourceResponseDeserializer {
  static final int MAX_BYTES = ResourceResponseLimits.MAX_MESSAGE_BYTES;
  static final int MAX_DEPTH = 32;
  static final int MAX_REFERENCES = 50_000;
  static final int MAX_REFERENCE_ARRAY_LENGTH = 50_000;
  static final int MAX_DECODED_VALUES = 100_000;
  static final int MAX_GRAPH_EDGES = 50_000;
  static final int MAX_TOTAL_REFERENCE_ARRAY_ELEMENTS = 50_000;
  static final int MAX_TOTAL_PRIMITIVE_ARRAY_BYTES = 4 * 1024 * 1024;
  static final int MAX_TOTAL_STRING_BYTES = 4 * 1024 * 1024;
  static final long MAX_ESTIMATED_GRAPH_BYTES = 16L * 1024 * 1024;
  // Bounds implementation recursion independently of the public value-graph depth contract.
  private static final int MAX_PARSER_NESTING = 128;
  static final int MAX_CLASS_DESCRIPTORS = 64;
  static final int MAX_DESCRIPTOR_FIELDS = 128;
  static final int MAX_DESCRIPTOR_UTF_BYTES = 64 * 1024;

  private static final int REFERENCE_BYTES = 8;
  private static final int ARRAY_HEADER_BYTES = 32;
  private static final int IMMUTABLE_OBJECT_BYTES = 32;
  private static final int STRING_HEADER_BYTES = 48;
  private static final int RESOURCE_BYTES = 64;
  private static final int RESOURCE_ID_BYTES = 64;
  private static final int COLUMN_DEF_BYTES = 48;
  private static final int ROW_BYTES = 40;
  // Covers the decoded object, ObjectInputStream handle, and local identity-map entries.
  private static final int PER_OBJECT_BOOKKEEPING_BYTES = 512;

  /*
   * This is the complete wire schema, not a package or implementation allowlist.
   * Collection implementations are excluded because their callbacks, comparators,
   * implementation fields, and JDK-specific replacement classes are not data-only.
   */
  private static final Set<Class<?>> DESCRIPTOR_CLASSES = Set.of(
      String.class,
      Boolean.class,
      Character.class,
      Byte.class,
      Short.class,
      Integer.class,
      Long.class,
      Float.class,
      Double.class,
      Number.class,
      Enum.class,
      Resource.class,
      ResourceId.class,
      ColumnDef.class,
      ColumnDef.TYPE.class,
      Row.class);

  private static final Set<Class<?>> IMMUTABLE_VALUE_CLASSES = Set.of(
      String.class,
      Boolean.class,
      Character.class,
      Byte.class,
      Short.class,
      Integer.class,
      Long.class,
      Float.class,
      Double.class,
      ColumnDef.TYPE.class);

  private static final Set<Class<?>> ARRAY_LEAF_CLASSES = Set.of(
      Object.class,
      String.class,
      Boolean.class,
      Character.class,
      Byte.class,
      Short.class,
      Integer.class,
      Long.class,
      Float.class,
      Double.class,
      ColumnDef.TYPE.class,
      Resource.class,
      ResourceId.class,
      ColumnDef.class,
      Row.class);

  private ResourceResponseDeserializer() {
  }

  public static Object deserializeResourceResponse(ByteBuffer response)
      throws IOException, ClassNotFoundException {
    if (response == null || !response.hasRemaining()) {
      throw invalidObject("Remote resource response is missing");
    }
    if (response.remaining() > MAX_BYTES) {
      throw invalidObject("Remote resource response exceeds the byte limit");
    }

    ByteBuffer source = response.duplicate();
    validateSerializedResourceResponse(source);
    try (DataOnlyObjectInputStream input =
             new DataOnlyObjectInputStream(new ByteBufferInputStream(source))) {
      ObjectInputFilter configuredFilter = input.getObjectInputFilter();
      InputBudget inputBudget = new InputBudget();
      try {
        input.setObjectInputFilter(info -> mergeFilters(info, configuredFilter, inputBudget));
      } catch (RuntimeException e) {
        throw invalidObject("Unable to install remote resource response limits", e);
      }
      Object value = input.readObject();
      if (source.hasRemaining()) {
        throw invalidObject("Remote resource response contains trailing data");
      }
      return copyDataOnlyValue(value, new IdentityHashMap<>(),
          Collections.newSetFromMap(new IdentityHashMap<>()), new GraphBudget(), 1);
    } catch (EOFException e) {
      throw invalidObject("Remote resource response is truncated", e);
    } catch (RuntimeException e) {
      throw invalidObject("Remote resource response could not be validated", e);
    }
  }

  /**
   * Validates and defensively copies a response before Java serialization can inspect it.
   * Only the returned graph may be passed to {@link java.io.ObjectOutputStream}; it contains
   * exact data-schema classes and no caller-controlled serialization callbacks.
   */
  static Object copyResourceResponseForSerialization(Object value) throws InvalidObjectException {
    return copyDataOnlyValue(value, new IdentityHashMap<>(),
        Collections.newSetFromMap(new IdentityHashMap<>()), new GraphBudget(), 1);
  }

  /** Verifies that a trusted copied graph produced a stream accepted by the wire grammar. */
  static void validateSerializedResourceResponse(ByteBuffer response) throws IOException {
    SerializationStreamValidator.validate(response.duplicate());
  }

  private static ObjectInputFilter.Status mergeFilters(
      ObjectInputFilter.FilterInfo info, ObjectInputFilter configuredFilter,
      InputBudget inputBudget) {
    ObjectInputFilter.Status localStatus = inputBudget.checkInput(info);
    if (localStatus == ObjectInputFilter.Status.REJECTED) {
      return localStatus;
    }
    if (configuredFilter == null) {
      return localStatus;
    }

    ObjectInputFilter.Status configuredStatus = configuredFilter.checkInput(info);
    if (configuredStatus == ObjectInputFilter.Status.REJECTED) {
      return configuredStatus;
    }
    return localStatus == ObjectInputFilter.Status.UNDECIDED
        ? configuredStatus : localStatus;
  }

  private static boolean isAllowedDescriptorClass(Class<?> type) {
    if (!type.isArray()) {
      return DESCRIPTOR_CLASSES.contains(type);
    }
    while (type.isArray()) {
      type = type.getComponentType();
    }
    return type.isPrimitive() || ARRAY_LEAF_CLASSES.contains(type);
  }

  private static boolean isAllowedDescriptorName(String name) {
    if (!name.startsWith("[")) {
      for (Class<?> type : DESCRIPTOR_CLASSES) {
        if (type.getName().equals(name)) {
          return true;
        }
      }
      return false;
    }

    int componentStart = 0;
    while (componentStart < name.length() && name.charAt(componentStart) == '[') {
      componentStart++;
    }
    if (componentStart == name.length()) {
      return false;
    }
    char componentType = name.charAt(componentStart);
    if ("ZBCSIJFD".indexOf(componentType) >= 0) {
      return componentStart == name.length() - 1;
    }
    if (componentType != 'L' || !name.endsWith(";")) {
      return false;
    }
    String componentName = name.substring(componentStart + 1, name.length() - 1);
    for (Class<?> type : ARRAY_LEAF_CLASSES) {
      if (type.getName().equals(componentName)) {
        return true;
      }
    }
    return false;
  }

  private static Object copyDataOnlyValue(
      Object value, IdentityHashMap<Object, Object> copies, Set<Object> active,
      GraphBudget budget, int depth)
      throws InvalidObjectException {
    if (depth > MAX_DEPTH) {
      throw invalidObject("Remote resource response exceeds the depth limit");
    }
    boolean firstVisit = budget.visitValue(value);
    if (value == null) {
      return value;
    }
    if (IMMUTABLE_VALUE_CLASSES.contains(value.getClass())) {
      if (firstVisit) {
        budget.reserveImmutable(value);
      }
      return value;
    }

    if (active.contains(value)) {
      throw invalidObject("Remote resource response contains a cycle");
    }
    Object existingCopy = copies.get(value);
    if (existingCopy != null) {
      return existingCopy;
    }
    active.add(value);

    try {
      Class<?> type = value.getClass();
      if (type.isArray()) {
        if (!isAllowedDescriptorClass(type)) {
          throw invalidObject("Unsupported remote resource array: " + type.getName());
        }
        int length = Array.getLength(value);
        budget.reserveArray(type.getComponentType(), length);
        Object copy = Array.newInstance(type.getComponentType(), length);
        copies.put(value, copy);
        if (type.getComponentType().isPrimitive()) {
          System.arraycopy(value, 0, copy, 0, length);
        } else {
          for (int index = 0; index < length; index++) {
            budget.visitEdge();
            Array.set(copy, index,
                copyDataOnlyValue(Array.get(value, index), copies, active, budget, depth + 1));
          }
        }
        return copy;
      }
      if (type == ResourceId.class) {
        budget.reserveMutableObject(RESOURCE_ID_BYTES);
        ResourceId id = (ResourceId) value;
        requireNonNull(id.getResourcePoolId(), "resource pool id");
        requireNonNull(id.getName(), "resource name");
        String resourcePoolId = (String) copyChild(
            id.getResourcePoolId(), copies, active, budget, depth);
        String noteId = (String) copyChild(id.getNoteId(), copies, active, budget, depth);
        String paragraphId = (String) copyChild(
            id.getParagraphId(), copies, active, budget, depth);
        String name = (String) copyChild(id.getName(), copies, active, budget, depth);
        ResourceId copy = new ResourceId(
            resourcePoolId, noteId, paragraphId, name);
        copies.put(value, copy);
        return copy;
      }
      if (type == Resource.class) {
        budget.reserveMutableObject(RESOURCE_BYTES);
        Resource resource = (Resource) value;
        requireNonNull(resource.getResourceId(), "resource id");
        requireNonNull(resource.getClassName(), "resource class name");
        ResourceId id = (ResourceId) copyChild(
            resource.getResourceId(), copies, active, budget, depth);
        String className = (String) copyChild(
            resource.getClassName(), copies, active, budget, depth);
        Resource copy = new Resource(null, id, resource.isSerializable(), className);
        copies.put(value, copy);
        return copy;
      }
      if (type == ColumnDef.class) {
        budget.reserveMutableObject(COLUMN_DEF_BYTES);
        ColumnDef column = (ColumnDef) value;
        requireNonNull(column.name(), "column name");
        requireNonNull(column.type(), "column type");
        String name = (String) copyChild(column.name(), copies, active, budget, depth);
        ColumnDef.TYPE columnType = (ColumnDef.TYPE) copyChild(
            column.type(), copies, active, budget, depth);
        ColumnDef copy = new ColumnDef(name, columnType);
        copies.put(value, copy);
        return copy;
      }
      if (type == Row.class) {
        budget.reserveMutableObject(ROW_BYTES);
        Row row = (Row) value;
        requireNonNull(row.get(), "row data");
        Row copy = new Row((Object[]) copyChild(row.get(), copies, active, budget, depth));
        copies.put(value, copy);
        return copy;
      }
      throw invalidObject("Unsupported remote resource value: " + type.getName());
    } finally {
      active.remove(value);
    }
  }

  private static Object copyChild(
      Object value, IdentityHashMap<Object, Object> copies, Set<Object> active,
      GraphBudget budget, int parentDepth) throws InvalidObjectException {
    budget.visitEdge();
    return copyDataOnlyValue(value, copies, active, budget, parentDepth + 1);
  }

  private static void requireNonNull(Object value, String field) throws InvalidObjectException {
    if (value == null) {
      throw invalidObject("Remote resource response has no " + field);
    }
  }

  private static InvalidObjectException invalidObject(String message) {
    return new InvalidObjectException(message);
  }

  private static InvalidObjectException invalidObject(String message, Exception cause) {
    InvalidObjectException exception = invalidObject(message);
    exception.initCause(cause);
    return exception;
  }

  /**
   * Parses the Java serialization grammar before ObjectInputStream sees it. This pass allocates
   * only bounded descriptor text and a bounded handle table. It verifies exact trusted class
   * signatures, array lengths, object/reference counts, and requires empty class annotations.
   * Consequently ObjectInputStream never parses an attacker-selected descriptor shape and the
   * response validation does not depend on a JDK filter factory preserving our stateful filter.
   */
  private static final class SerializationStreamValidator {
    private static final int BASE_WIRE_HANDLE = ObjectStreamConstants.baseWireHandle;
    private static final Object CONTENT_HANDLE = new Object();

    private final ByteBuffer input;
    private final List<Object> handles = new ArrayList<>();
    private int referenceEvents;
    private int decodedValues;
    private int graphEdges;
    private int descriptorCount;
    private int descriptorFields;
    private int descriptorUtfBytes;
    private int totalReferenceArrayElements;
    private long totalPrimitiveArrayBytes;
    private long estimatedArrayBytes;
    private long totalModifiedUtfStringBytes;

    private SerializationStreamValidator(ByteBuffer input) {
      this.input = input;
    }

    private static void validate(ByteBuffer input) throws IOException {
      SerializationStreamValidator validator = new SerializationStreamValidator(input);
      if (validator.readUnsignedShort() != (ObjectStreamConstants.STREAM_MAGIC & 0xffff)
          || validator.readUnsignedShort() != ObjectStreamConstants.STREAM_VERSION) {
        throw invalidObject("Remote resource response has an invalid stream header");
      }
      validator.readContent(1, 1);
      if (validator.input.hasRemaining()) {
        throw invalidObject("Remote resource response contains trailing data");
      }
    }

    private void readContent(int graphDepth, int parserDepth) throws IOException {
      requireGraphDepth(graphDepth);
      requireParserDepth(parserDepth);
      recordReferenceEvent();
      decodedValues = GraphBudget.addWithinLimit(
          decodedValues, 1, MAX_DECODED_VALUES, "decoded value");
      int token = readUnsignedByte();
      switch (token) {
        case ObjectStreamConstants.TC_NULL:
          return;
        case ObjectStreamConstants.TC_REFERENCE:
          readContentHandle();
          return;
        case ObjectStreamConstants.TC_STRING:
          readNewString(false);
          return;
        case ObjectStreamConstants.TC_LONGSTRING:
          readNewString(true);
          return;
        case ObjectStreamConstants.TC_OBJECT:
          readNewObject(graphDepth, parserDepth + 1);
          return;
        case ObjectStreamConstants.TC_ARRAY:
          readNewArray(graphDepth, parserDepth + 1);
          return;
        case ObjectStreamConstants.TC_ENUM:
          readNewEnum(parserDepth + 1);
          return;
        case ObjectStreamConstants.TC_PROXYCLASSDESC:
          throw invalidObject("Proxy descriptors are not remote resource data");
        case ObjectStreamConstants.TC_RESET:
          throw invalidObject("Serialization resets are not remote resource data");
        case ObjectStreamConstants.TC_CLASS:
        case ObjectStreamConstants.TC_EXCEPTION:
        case ObjectStreamConstants.TC_BLOCKDATA:
        case ObjectStreamConstants.TC_BLOCKDATALONG:
          throw invalidObject("Unsupported token in remote resource response: " + token);
        default:
          throw invalidObject("Unknown token in remote resource response: " + token);
      }
    }

    private void readNewObject(int graphDepth, int parserDepth) throws IOException {
      requireParserDepth(parserDepth);
      Descriptor descriptor = readClassDesc(parserDepth + 1);
      if (descriptor == null || descriptor.type.isArray() || descriptor.type.isEnum()
          || descriptor.type == Enum.class) {
        throw invalidObject("Object token has an incompatible class descriptor");
      }
      addHandle(CONTENT_HANDLE);
      readClassData(descriptor, graphDepth, parserDepth + 1);
    }

    private void readClassData(Descriptor descriptor, int graphDepth, int parserDepth)
        throws IOException {
      requireParserDepth(parserDepth);
      if (descriptor.superDescriptor != null) {
        readClassData(descriptor.superDescriptor, graphDepth, parserDepth + 1);
      }
      for (ExpectedField field : descriptor.fields) {
        switch (field.typeCode) {
          case 'Z':
          case 'B':
            skip(1);
            break;
          case 'C':
          case 'S':
            skip(2);
            break;
          case 'I':
          case 'F':
            skip(4);
            break;
          case 'J':
          case 'D':
            skip(8);
            break;
          case 'L':
          case '[':
            visitEdge();
            readContent(graphDepth + 1, parserDepth + 1);
            break;
          default:
            throw invalidObject("Invalid field type in trusted resource descriptor");
        }
      }
    }

    private void readNewArray(int graphDepth, int parserDepth) throws IOException {
      requireParserDepth(parserDepth);
      Descriptor descriptor = readClassDesc(parserDepth + 1);
      if (descriptor == null || !descriptor.type.isArray()) {
        throw invalidObject("Array token has an incompatible class descriptor");
      }
      addHandle(CONTENT_HANDLE);
      int length = readInt();
      if (length < 0) {
        throw invalidObject("Remote resource response has a negative array length");
      }
      Class<?> componentType = descriptor.type.getComponentType();
      long payloadBytes = (long) length * elementBytes(componentType);
      if (payloadBytes < 0) {
        throw invalidObject("Remote resource response array length overflows its budget");
      }
      if (componentType.isPrimitive()) {
        if (payloadBytes > MAX_TOTAL_PRIMITIVE_ARRAY_BYTES - totalPrimitiveArrayBytes) {
          throw invalidObject("Remote resource response exceeds the primitive array byte limit");
        }
        totalPrimitiveArrayBytes += payloadBytes;
      } else {
        totalReferenceArrayElements = GraphBudget.addWithinLimit(
            totalReferenceArrayElements, length, MAX_TOTAL_REFERENCE_ARRAY_ELEMENTS,
            "reference array element");
      }
      long decodedAndCopyBytes = 2L * (ARRAY_HEADER_BYTES + payloadBytes);
      if (decodedAndCopyBytes < 0
          || estimatedArrayBytes > MAX_ESTIMATED_GRAPH_BYTES - decodedAndCopyBytes) {
        throw invalidObject("Remote resource response exceeds the estimated graph byte limit");
      }
      estimatedArrayBytes += decodedAndCopyBytes;

      if (componentType.isPrimitive()) {
        skip(payloadBytes);
      } else {
        for (int index = 0; index < length; index++) {
          visitEdge();
          readContent(graphDepth + 1, parserDepth + 1);
        }
      }
    }

    private void readNewEnum(int parserDepth) throws IOException {
      requireParserDepth(parserDepth);
      Descriptor descriptor = readClassDesc(parserDepth + 1);
      if (descriptor == null || !descriptor.type.isEnum()) {
        throw invalidObject("Enum token has an incompatible class descriptor");
      }
      addHandle(CONTENT_HANDLE);
      readStringObject(256);
    }

    private Descriptor readClassDesc(int parserDepth) throws IOException {
      requireParserDepth(parserDepth);
      recordReferenceEvent();
      int token = readUnsignedByte();
      switch (token) {
        case ObjectStreamConstants.TC_NULL:
          return null;
        case ObjectStreamConstants.TC_REFERENCE:
          return readHandle(Descriptor.class);
        case ObjectStreamConstants.TC_PROXYCLASSDESC:
          throw invalidObject("Proxy descriptors are not remote resource data");
        case ObjectStreamConstants.TC_CLASSDESC:
          return readNewClassDesc(parserDepth + 1);
        case ObjectStreamConstants.TC_RESET:
          throw invalidObject("Serialization resets are not remote resource data");
        default:
          throw invalidObject("Expected a class descriptor in remote resource response");
      }
    }

    private Descriptor readNewClassDesc(int parserDepth) throws IOException {
      requireParserDepth(parserDepth);
      descriptorCount = GraphBudget.addWithinLimit(
          descriptorCount, 1, MAX_CLASS_DESCRIPTORS, "class descriptor");
      String name = readDescriptorUtf(1024);
      Class<?> type = trustedDescriptorClass(name);
      ObjectStreamClass expected = ObjectStreamClass.lookup(type);
      if (expected == null) {
        throw invalidObject("No trusted serialization descriptor for " + name);
      }

      long serialVersionUid = readLong();
      int flags = readUnsignedByte();
      int expectedFlags = type.isEnum() || type == Enum.class
          ? ObjectStreamConstants.SC_SERIALIZABLE | ObjectStreamConstants.SC_ENUM
          : ObjectStreamConstants.SC_SERIALIZABLE;
      if (serialVersionUid != expected.getSerialVersionUID() || flags != expectedFlags) {
        throw invalidObject("Remote resource descriptor does not match " + name);
      }

      ObjectStreamField[] expectedStreamFields = expected.getFields();
      int fieldCount = readUnsignedShort();
      if (fieldCount != expectedStreamFields.length) {
        throw invalidObject("Remote resource descriptor has unexpected fields for " + name);
      }
      descriptorFields = GraphBudget.addWithinLimit(
          descriptorFields, fieldCount, MAX_DESCRIPTOR_FIELDS, "descriptor field");

      Descriptor descriptor = new Descriptor(type);
      addHandle(descriptor);
      for (ObjectStreamField expectedField : expectedStreamFields) {
        char typeCode = (char) readUnsignedByte();
        String fieldName = readDescriptorUtf(1024);
        String typeString = null;
        if (typeCode == 'L' || typeCode == '[') {
          typeString = readStringObject(1024);
        }
        if (typeCode != expectedField.getTypeCode()
            || !fieldName.equals(expectedField.getName())
            || !equal(typeString, expectedField.getTypeString())) {
          throw invalidObject("Remote resource descriptor field does not match " + name);
        }
        descriptor.fields.add(new ExpectedField(typeCode));
      }

      // ObjectOutputStream emits no class annotations for the data-only schema. Requiring the
      // immediate terminator prevents annotation and block-data bombs before ObjectInputStream.
      if (readUnsignedByte() != ObjectStreamConstants.TC_ENDBLOCKDATA) {
        throw invalidObject("Remote resource descriptor annotations are not permitted");
      }
      descriptor.superDescriptor = readClassDesc(parserDepth + 1);
      Class<?> expectedSuper = serializableSuper(type);
      Class<?> actualSuper = descriptor.superDescriptor == null
          ? null : descriptor.superDescriptor.type;
      if (actualSuper != expectedSuper) {
        throw invalidObject("Remote resource descriptor hierarchy does not match " + name);
      }
      return descriptor;
    }

    private String readStringObject(int maxBytes) throws IOException {
      recordReferenceEvent();
      decodedValues = GraphBudget.addWithinLimit(
          decodedValues, 1, MAX_DECODED_VALUES, "decoded value");
      int token = readUnsignedByte();
      StringHandle handle;
      switch (token) {
        case ObjectStreamConstants.TC_STRING:
          handle = readNewString(false);
          break;
        case ObjectStreamConstants.TC_LONGSTRING:
          handle = readNewString(true);
          break;
        case ObjectStreamConstants.TC_REFERENCE:
          handle = readHandle(StringHandle.class);
          break;
        default:
          throw invalidObject("Expected a descriptor string in remote resource response");
      }
      if (handle.length > maxBytes) {
        throw invalidObject("Remote resource descriptor string exceeds its byte limit");
      }
      descriptorUtfBytes = GraphBudget.addWithinLimit(
          descriptorUtfBytes, handle.length, MAX_DESCRIPTOR_UTF_BYTES, "descriptor UTF byte");
      return decodeModifiedUtf(handle.offset, handle.length);
    }

    private StringHandle readNewString(boolean longString) throws IOException {
      // Stream lengths count modified UTF-8 bytes. GraphBudget applies the independent standard
      // UTF-8 limit after decoding.
      long length = longString ? readLong() : readUnsignedShort();
      if (length < 0 || length > MAX_TOTAL_STRING_BYTES
          || totalModifiedUtfStringBytes > MAX_TOTAL_STRING_BYTES - length) {
        throw invalidObject(
            "Remote resource response exceeds the modified UTF-8 string byte limit");
      }
      totalModifiedUtfStringBytes += length;
      requireRemaining(length);
      StringHandle handle = new StringHandle(input.position(), (int) length);
      addHandle(handle);
      input.position(input.position() + (int) length);
      return handle;
    }

    private String readDescriptorUtf(int maxBytes) throws IOException {
      int length = readUnsignedShort();
      if (length > maxBytes) {
        throw invalidObject("Remote resource descriptor text exceeds its byte limit");
      }
      descriptorUtfBytes = GraphBudget.addWithinLimit(
          descriptorUtfBytes, length, MAX_DESCRIPTOR_UTF_BYTES, "descriptor UTF byte");
      requireRemaining(length);
      int offset = input.position();
      input.position(offset + length);
      return decodeModifiedUtf(offset, length);
    }

    private String decodeModifiedUtf(int offset, int length) throws IOException {
      byte[] encoded = new byte[length + 2];
      encoded[0] = (byte) (length >>> 8);
      encoded[1] = (byte) length;
      ByteBuffer bytes = input.duplicate();
      bytes.position(offset);
      bytes.get(encoded, 2, length);
      try (DataInputStream data =
               new DataInputStream(new ByteArrayInputStream(encoded))) {
        return data.readUTF();
      }
    }

    private Class<?> trustedDescriptorClass(String name) throws InvalidObjectException {
      if (!isAllowedDescriptorName(name)) {
        throw invalidObject("Not part of the remote resource data schema: " + name);
      }
      if (!name.startsWith("[")) {
        for (Class<?> type : DESCRIPTOR_CLASSES) {
          if (type.getName().equals(name)) {
            return type;
          }
        }
        throw invalidObject("Not part of the remote resource data schema: " + name);
      }
      try {
        return Class.forName(name, false, ResourceResponseDeserializer.class.getClassLoader());
      } catch (ClassNotFoundException e) {
        throw invalidObject("Unavailable remote resource array descriptor: " + name, e);
      }
    }

    private static Class<?> serializableSuper(Class<?> type) {
      Class<?> candidate = type.getSuperclass();
      while (candidate != null) {
        if (Serializable.class.isAssignableFrom(candidate)
            && ObjectStreamClass.lookup(candidate) != null) {
          return candidate;
        }
        candidate = candidate.getSuperclass();
      }
      return null;
    }

    private void addHandle(Object value) throws InvalidObjectException {
      if (handles.size() >= MAX_REFERENCES) {
        throw invalidObject("Remote resource response exceeds the reference limit");
      }
      handles.add(value);
    }

    private <T> T readHandle(Class<T> expectedType) throws IOException {
      Object handle = readRawHandle();
      if (!expectedType.isInstance(handle)) {
        throw invalidObject("Remote resource response contains a reference of the wrong kind");
      }
      return expectedType.cast(handle);
    }

    private void readContentHandle() throws IOException {
      Object handle = readRawHandle();
      if (handle instanceof Descriptor) {
        throw invalidObject("Remote resource response contains a descriptor as object data");
      }
    }

    private Object readRawHandle() throws IOException {
      int wireHandle = readInt();
      long index = (long) wireHandle - BASE_WIRE_HANDLE;
      if (index < 0 || index >= handles.size()) {
        throw invalidObject("Remote resource response contains an invalid reference");
      }
      return handles.get((int) index);
    }

    private void recordReferenceEvent() throws InvalidObjectException {
      referenceEvents = GraphBudget.addWithinLimit(
          referenceEvents, 1, MAX_REFERENCES, "reference");
    }

    private void visitEdge() throws InvalidObjectException {
      graphEdges = GraphBudget.addWithinLimit(
          graphEdges, 1, MAX_GRAPH_EDGES, "graph edge");
    }

    private void requireGraphDepth(int graphDepth) throws InvalidObjectException {
      if (graphDepth > MAX_DEPTH) {
        throw invalidObject("Remote resource response exceeds the depth limit");
      }
    }

    private void requireParserDepth(int parserDepth) throws InvalidObjectException {
      if (parserDepth > MAX_PARSER_NESTING) {
        throw invalidObject("Remote resource response exceeds the parser nesting limit");
      }
    }

    private int readUnsignedByte() throws IOException {
      requireRemaining(1);
      return input.get() & 0xff;
    }

    private int readUnsignedShort() throws IOException {
      requireRemaining(2);
      return input.getShort() & 0xffff;
    }

    private int readInt() throws IOException {
      requireRemaining(4);
      return input.getInt();
    }

    private long readLong() throws IOException {
      requireRemaining(8);
      return input.getLong();
    }

    private void skip(long bytes) throws IOException {
      requireRemaining(bytes);
      input.position(input.position() + (int) bytes);
    }

    private void requireRemaining(long bytes) throws EOFException {
      if (bytes < 0 || bytes > input.remaining()) {
        throw new EOFException("Remote resource response is truncated");
      }
    }

    private static boolean equal(Object left, Object right) {
      return left == null ? right == null : left.equals(right);
    }

    private static final class Descriptor {
      private final Class<?> type;
      private final List<ExpectedField> fields = new ArrayList<>();
      private Descriptor superDescriptor;

      private Descriptor(Class<?> type) {
        this.type = type;
      }
    }

    private static final class ExpectedField {
      private final char typeCode;

      private ExpectedField(char typeCode) {
        this.typeCode = typeCode;
      }
    }

    private static final class StringHandle {
      private final int offset;
      private final int length;

      private StringHandle(int offset, int length) {
        this.offset = offset;
        this.length = length;
      }
    }
  }

  /** Stateful pre-allocation checks invoked by ObjectInputStream before each array allocation. */
  private static final class InputBudget {
    private int totalReferenceArrayElements;
    private long totalPrimitiveArrayBytes;
    private long estimatedArrayBytes;

    private ObjectInputFilter.Status checkInput(ObjectInputFilter.FilterInfo info) {
      if (info.depth() > MAX_PARSER_NESTING || info.references() > MAX_REFERENCES
          || info.streamBytes() > MAX_BYTES) {
        return ObjectInputFilter.Status.REJECTED;
      }

      Class<?> type = info.serialClass();
      if (type != null && type.isArray() && info.arrayLength() >= 0) {
        long length = info.arrayLength();
        Class<?> componentType = type.getComponentType();
        long payloadBytes = length * elementBytes(componentType);
        if (payloadBytes < 0) {
          return ObjectInputFilter.Status.REJECTED;
        }
        if (componentType.isPrimitive()) {
          if (payloadBytes > MAX_TOTAL_PRIMITIVE_ARRAY_BYTES - totalPrimitiveArrayBytes) {
            return ObjectInputFilter.Status.REJECTED;
          }
        } else {
          if (length > MAX_REFERENCE_ARRAY_LENGTH
              || length > MAX_TOTAL_REFERENCE_ARRAY_ELEMENTS
                  - totalReferenceArrayElements) {
            return ObjectInputFilter.Status.REJECTED;
          }
        }
        long bytes = ARRAY_HEADER_BYTES + payloadBytes;
        long decodedAndCopyBytes = bytes * 2;
        if (bytes < 0 || decodedAndCopyBytes < 0
            || estimatedArrayBytes > MAX_ESTIMATED_GRAPH_BYTES - decodedAndCopyBytes) {
          return ObjectInputFilter.Status.REJECTED;
        }
        if (componentType.isPrimitive()) {
          totalPrimitiveArrayBytes += payloadBytes;
        } else {
          totalReferenceArrayElements += (int) length;
        }
        estimatedArrayBytes += decodedAndCopyBytes;
      }

      // A null class is a structural reference/depth/byte update, not a new type.
      // Every actual descriptor is also checked before ObjectInputStream resolves it.
      if (type == null) {
        return ObjectInputFilter.Status.ALLOWED;
      }
      return isAllowedDescriptorClass(type)
          ? ObjectInputFilter.Status.ALLOWED : ObjectInputFilter.Status.REJECTED;
    }
  }

  /** Explicit post-decode budget; it does not depend on filter callback frequency. */
  private static final class GraphBudget {
    private final Set<Object> accountedObjects =
        Collections.newSetFromMap(new IdentityHashMap<>());
    private int decodedValues;
    private int graphEdges;
    private int totalReferenceArrayElements;
    private long totalPrimitiveArrayBytes;
    // Decoded string data measured as standard UTF-8, independently of the wire counter above.
    private int totalStringBytes;
    private int totalModifiedUtfStringBytes;
    private long estimatedGraphBytes;

    private boolean visitValue(Object value) throws InvalidObjectException {
      decodedValues = addWithinLimit(
          decodedValues, 1, MAX_DECODED_VALUES, "decoded value");
      boolean firstVisit = value != null && accountedObjects.add(value);
      if (firstVisit) {
        reserveHeap(PER_OBJECT_BOOKKEEPING_BYTES);
      }
      return firstVisit;
    }

    private void visitEdge() throws InvalidObjectException {
      graphEdges = addWithinLimit(graphEdges, 1, MAX_GRAPH_EDGES, "graph edge");
    }

    private void reserveImmutable(Object value) throws InvalidObjectException {
      if (value instanceof String) {
        String string = (String) value;
        totalStringBytes = addWithinLimit(
            totalStringBytes, utf8Length(string), MAX_TOTAL_STRING_BYTES, "string byte");
        totalModifiedUtfStringBytes = addWithinLimit(
            totalModifiedUtfStringBytes, modifiedUtf8Length(string), MAX_TOTAL_STRING_BYTES,
            "modified UTF-8 string byte");
        reserveHeap(STRING_HEADER_BYTES + 2L * string.length());
      } else {
        reserveHeap(IMMUTABLE_OBJECT_BYTES);
      }
    }

    private void reserveArray(Class<?> componentType, int length)
        throws InvalidObjectException {
      if (componentType.isPrimitive()) {
        long payloadBytes = (long) length * elementBytes(componentType);
        if (payloadBytes < 0
            || totalPrimitiveArrayBytes > MAX_TOTAL_PRIMITIVE_ARRAY_BYTES - payloadBytes) {
          throw invalidObject("Remote resource response exceeds the primitive array byte limit");
        }
        totalPrimitiveArrayBytes += payloadBytes;
      } else {
        totalReferenceArrayElements = addWithinLimit(
            totalReferenceArrayElements, length, MAX_TOTAL_REFERENCE_ARRAY_ELEMENTS,
            "reference array element");
      }
      long arrayBytes = ARRAY_HEADER_BYTES + (long) length * elementBytes(componentType);
      // ObjectInputStream allocated the decoded array and the defensive copy allocates another.
      reserveHeap(arrayBytes * 2);
    }

    private void reserveMutableObject(int objectBytes) throws InvalidObjectException {
      // Account for the decoded object and its defensive copy.
      reserveHeap(2L * objectBytes);
    }

    private void reserveHeap(long bytes) throws InvalidObjectException {
      if (bytes < 0 || estimatedGraphBytes > MAX_ESTIMATED_GRAPH_BYTES - bytes) {
        throw invalidObject("Remote resource response exceeds the estimated graph byte limit");
      }
      estimatedGraphBytes += bytes;
    }

    private static int addWithinLimit(int current, int amount, int limit, String unit)
        throws InvalidObjectException {
      if (amount < 0 || current > limit - amount) {
        throw invalidObject("Remote resource response exceeds the " + unit + " limit");
      }
      return current + amount;
    }

    private static int utf8Length(String value) throws InvalidObjectException {
      long bytes = 0;
      for (int index = 0; index < value.length(); index++) {
        char current = value.charAt(index);
        if (current <= 0x7f) {
          bytes++;
        } else if (current <= 0x7ff) {
          bytes += 2;
        } else if (Character.isHighSurrogate(current)
            && index + 1 < value.length()
            && Character.isLowSurrogate(value.charAt(index + 1))) {
          bytes += 4;
          index++;
        } else {
          bytes += 3;
        }
        if (bytes > MAX_TOTAL_STRING_BYTES) {
          throw invalidObject("Remote resource response exceeds the string byte limit");
        }
      }
      return (int) bytes;
    }

    private static int modifiedUtf8Length(String value) throws InvalidObjectException {
      long bytes = 0;
      for (int index = 0; index < value.length(); index++) {
        char current = value.charAt(index);
        if (current == 0) {
          bytes += 2;
        } else if (current <= 0x7f) {
          bytes++;
        } else if (current <= 0x7ff) {
          bytes += 2;
        } else {
          // Java modified UTF-8 encodes each UTF-16 code unit independently, so a
          // supplementary character's surrogate pair consumes six bytes.
          bytes += 3;
        }
        if (bytes > MAX_TOTAL_STRING_BYTES) {
          throw invalidObject(
              "Remote resource response exceeds the modified UTF-8 string byte limit");
        }
      }
      return (int) bytes;
    }
  }

  private static int elementBytes(Class<?> componentType) {
    if (!componentType.isPrimitive()) {
      return REFERENCE_BYTES;
    }
    if (componentType == boolean.class || componentType == byte.class) {
      return 1;
    }
    if (componentType == char.class || componentType == short.class) {
      return 2;
    }
    if (componentType == int.class || componentType == float.class) {
      return 4;
    }
    return 8;
  }

  private static final class DataOnlyObjectInputStream extends ObjectInputStream {
    private DataOnlyObjectInputStream(ByteBufferInputStream input) throws IOException {
      super(input);
    }

    @Override
    protected Class<?> resolveClass(ObjectStreamClass descriptor)
        throws IOException, ClassNotFoundException {
      if (!isAllowedDescriptorName(descriptor.getName())) {
        throw new InvalidClassException(
            descriptor.getName(), "Not part of the remote resource data schema");
      }
      return super.resolveClass(descriptor);
    }

    @Override
    protected Class<?> resolveProxyClass(String[] interfaces) throws InvalidClassException {
      throw new InvalidClassException("Proxy classes are not remote resource data");
    }
  }
}
