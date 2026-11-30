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

import org.apache.zeppelin.tabledata.Row;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

class ResourceResponseMethodInvokerTest {
  @Test
  void invokesIteratorMethodsThroughTheirPublicInterface() throws Exception {
    Row row = new Row(new Object[] {"value"});
    List<Row> values = new LinkedList<>();
    values.add(row);
    Iterator<Row> iterator = values.iterator();
    assertFalse(Modifier.isPublic(iterator.getClass().getModifiers()));

    assertEquals(Boolean.TRUE,
        ResourceResponseMethodInvoker.invoke(iterator, "hasNext", null, null));
    assertSame(row, ResourceResponseMethodInvoker.invoke(iterator, "next", null, null));
    assertEquals(Boolean.FALSE,
        ResourceResponseMethodInvoker.invoke(iterator, "hasNext", null, null));
  }
}
