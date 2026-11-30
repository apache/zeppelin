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

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BinaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ResourceResponseFilterForkedJvmTest {

  @Test
  void restrictiveGlobalFilterCannotBeWeakenedByTheResourcePolicy() throws Exception {
    runProbe(List.of("-Djdk.serialFilter=!java.lang.Integer;*"), "reject-integer");
  }

  @Test
  void permissiveGlobalFilterCannotOverrideTheDescriptorSchema() throws Exception {
    runProbe(List.of("-Djdk.serialFilter=*"), "reject-unknown");
  }

  @Test
  void restrictiveFilterFactoryCannotBeWeakenedByTheResourcePolicy() throws Exception {
    // jdk.serialFilterFactory was added after Java 11. Keep the source Java 11-compatible,
    // and exercise factory composition when the test JVM provides that facility.
    assumeTrue(Runtime.version().feature() >= 17);
    runProbe(List.of("-Djdk.serialFilterFactory=" + RejectIntegerFilterFactory.class.getName()),
        "factory");
  }

  @Test
  void requestedFilterIgnoringFactoryCannotBypassPreflightBudgets() throws Exception {
    assumeTrue(Runtime.version().feature() >= 17);
    runProbe(List.of(
        "-Djdk.serialFilterFactory=" + RequestedFilterIgnoringFactory.class.getName()),
        "factory-independent-preflight");
  }

  @Test
  void currentOnlyFilterFactoryCannotBypassPreflightBudgets() throws Exception {
    assumeTrue(Runtime.version().feature() >= 17);
    runProbe(List.of(
        "-Djdk.serialFilter=maxdepth=100000;maxrefs=100000;maxarray=100000;maxbytes=100000000;*",
        "-Djdk.serialFilterFactory=" + CurrentOnlyFilterFactory.class.getName()),
        "factory-independent-preflight");
  }

  @Test
  void permissiveFilterFactoryCannotBypassPreflightBudgets() throws Exception {
    assumeTrue(Runtime.version().feature() >= 17);
    runProbe(List.of(
        "-Djdk.serialFilterFactory=" + PermissiveFilterFactory.class.getName()),
        "factory-independent-preflight");
  }

  private void runProbe(List<String> jvmArguments, String mode) throws Exception {
    List<String> command = new ArrayList<>();
    command.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
    command.addAll(jvmArguments);
    command.add("-cp");
    command.add(System.getProperty("java.class.path"));
    command.add(Probe.class.getName());
    command.add(mode);

    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    boolean finished = process.waitFor(30, TimeUnit.SECONDS);
    if (!finished) {
      process.destroyForcibly();
      process.waitFor();
    }
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertTrue(finished, () -> "Forked filter probe timed out: " + output);
    assertEquals(0, process.exitValue(), output);
  }

  public static final class RejectIntegerFilterFactory
      implements BinaryOperator<ObjectInputFilter> {
    public RejectIntegerFilterFactory() {
    }

    @Override
    public ObjectInputFilter apply(ObjectInputFilter current, ObjectInputFilter requested) {
      return info -> {
        if (info.serialClass() == Integer.class) {
          return ObjectInputFilter.Status.REJECTED;
        }
        ObjectInputFilter.Status currentStatus = check(current, info);
        ObjectInputFilter.Status requestedStatus = check(requested, info);
        if (currentStatus == ObjectInputFilter.Status.REJECTED
            || requestedStatus == ObjectInputFilter.Status.REJECTED) {
          return ObjectInputFilter.Status.REJECTED;
        }
        if (currentStatus == ObjectInputFilter.Status.ALLOWED
            || requestedStatus == ObjectInputFilter.Status.ALLOWED) {
          return ObjectInputFilter.Status.ALLOWED;
        }
        return ObjectInputFilter.Status.UNDECIDED;
      };
    }

    private static ObjectInputFilter.Status check(
        ObjectInputFilter filter, ObjectInputFilter.FilterInfo info) {
      return filter == null
          ? ObjectInputFilter.Status.UNDECIDED : filter.checkInput(info);
    }
  }

  public static final class RequestedFilterIgnoringFactory
      implements BinaryOperator<ObjectInputFilter> {
    public RequestedFilterIgnoringFactory() {
    }

    @Override
    public ObjectInputFilter apply(ObjectInputFilter current, ObjectInputFilter requested) {
      return info -> ObjectInputFilter.Status.UNDECIDED;
    }
  }

  public static final class CurrentOnlyFilterFactory
      implements BinaryOperator<ObjectInputFilter> {
    public CurrentOnlyFilterFactory() {
    }

    @Override
    public ObjectInputFilter apply(ObjectInputFilter current, ObjectInputFilter requested) {
      return current == null ? requested : current;
    }
  }

  public static final class PermissiveFilterFactory
      implements BinaryOperator<ObjectInputFilter> {
    public PermissiveFilterFactory() {
    }

    @Override
    public ObjectInputFilter apply(ObjectInputFilter current, ObjectInputFilter requested) {
      return info -> ObjectInputFilter.Status.ALLOWED;
    }
  }

  public static final class Probe {
    private Probe() {
    }

    public static void main(String[] args) throws Exception {
      switch (args[0]) {
        case "reject-integer":
          assertRejected(7);
          break;
        case "reject-unknown":
          assertRejected(new UnknownValue());
          break;
        case "factory":
          assertRejected(7);
          Object value = ResourceResponseDeserializer.deserializeResourceResponse(
              Resource.serializeObject("allowed"));
          if (!"allowed".equals(value)) {
            throw new AssertionError("Filter factory corrupted an allowed value");
          }
          break;
        case "factory-independent-preflight":
          Object allowed = ResourceResponseDeserializer.deserializeResourceResponse(
              Resource.serializeObject("allowed"));
          if (!"allowed".equals(allowed)) {
            throw new AssertionError("Filter factory corrupted an allowed value");
          }
          assertRejected(new UnknownValue());
          assertRejected(new byte[
              ResourceResponseDeserializer.MAX_TOTAL_PRIMITIVE_ARRAY_BYTES + 1]);
          break;
        default:
          throw new AssertionError("Unknown probe mode: " + args[0]);
      }
    }

    private static void assertRejected(Object value) throws Exception {
      try {
        ResourceResponseDeserializer.deserializeResourceResponse(Resource.serializeObject(value));
      } catch (IOException expected) {
        return;
      }
      throw new AssertionError("Expected response to be rejected");
    }
  }

  private static final class UnknownValue implements Serializable {
    private static final long serialVersionUID = 1L;
  }
}
