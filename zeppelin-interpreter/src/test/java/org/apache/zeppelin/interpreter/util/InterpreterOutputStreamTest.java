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

package org.apache.zeppelin.interpreter.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;

import org.apache.zeppelin.interpreter.InterpreterOutput;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class InterpreterOutputStreamTest {

  @Test
  void testWriteWithOffset() throws IOException {
    InterpreterOutput interpreterOutput = new InterpreterOutput();
    try (InterpreterOutputStream stream =
        new InterpreterOutputStream(LoggerFactory.getLogger(InterpreterOutputStreamTest.class))) {
      stream.setInterpreterOutput(interpreterOutput);
      stream.write("xxabcdef\n".getBytes(), 2, 7);
      assertEquals("abcdef\n", new String(interpreterOutput.toByteArray()));
    }
  }
}
