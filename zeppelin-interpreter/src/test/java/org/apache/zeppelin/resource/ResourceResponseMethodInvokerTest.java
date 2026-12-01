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
import org.apache.zeppelin.tabledata.TableData;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

  @Test
  void invokesOnlyTheDeclaredTableDataOperations() throws Exception {
    Row row = new Row(new Object[] {"value"});
    TableData table = new TableData() {
      @Override
      public ColumnDef[] columns() {
        return new ColumnDef[] {new ColumnDef("value", ColumnDef.TYPE.STRING)};
      }

      @Override
      public Iterator<Row> rows() {
        return List.of(row).iterator();
      }
    };

    ColumnDef[] columns = (ColumnDef[]) ResourceResponseMethodInvoker.invoke(
        table, "columns", null, null);
    assertEquals("value", columns[0].name());
    Iterator<?> rows = (Iterator<?>) ResourceResponseMethodInvoker.invoke(
        table, "rows", null, null);
    assertSame(row, rows.next());
    assertThrows(NoSuchMethodException.class,
        () -> ResourceResponseMethodInvoker.invoke(table, "toString", null, null));
  }

  @Test
  void rejectsUnauthorizedTargetsMethodsAndParametersBeforeInvocation() {
    PublicMethodTarget target = new PublicMethodTarget();

    assertThrows(NoSuchMethodException.class,
        () -> ResourceResponseMethodInvoker.invoke(target, "run", null, null));
    assertFalse(target.invoked);
    assertThrows(NoSuchMethodException.class,
        () -> ResourceResponseMethodInvoker.invoke("value", "length", null, null));
    assertThrows(NoSuchMethodException.class,
        () -> ResourceResponseMethodInvoker.invoke(
            List.of().iterator(), "remove", null, null));
    assertThrows(NoSuchMethodException.class,
        () -> ResourceResponseMethodInvoker.invokeWithTypeNames(
            List.of().iterator(), "hasNext", new String[] {"java.lang.String"}, null));
    assertThrows(NoSuchMethodException.class,
        () -> ResourceResponseMethodInvoker.invoke(
            List.of().iterator(), "hasNext", null, new Object[] {"value"}));
  }

  @Test
  void acceptsOnlyTheExactDeclaredReturnResourceHandle() throws Exception {
    ResourceId target = ResourceId.fromJson(
        "{\"resourcePoolId\":\"pool\",\"noteId\":\"note\","
            + "\"paragraphId\":\"paragraph\",\"name\":\"target\"}");
    LocalResourcePool expectedPool = new LocalResourcePool("pool");
    expectedPool.put("note", "paragraph", "result", "value");
    Resource expected = expectedPool.get("note", "paragraph", "result");
    assertSame(expected, ResourceResponseMethodInvoker.requireExpectedReturnResource(
        expected, target, "result"));

    LocalResourcePool forgedPool = new LocalResourcePool("other-pool");
    forgedPool.put("note", "paragraph", "result", "value");
    Resource forged = forgedPool.get("note", "paragraph", "result");
    assertThrows(NoSuchMethodException.class,
        () -> ResourceResponseMethodInvoker.requireExpectedReturnResource(
            forged, target, "result"));

    LocalResourcePool wrongScopePool = new LocalResourcePool("pool");
    wrongScopePool.put("other-note", "paragraph", "result", "value");
    Resource wrongNote = wrongScopePool.get("other-note", "paragraph", "result");
    wrongScopePool.put("note", "other-paragraph", "result", "value");
    Resource wrongParagraph = wrongScopePool.get("note", "other-paragraph", "result");
    assertThrows(NoSuchMethodException.class,
        () -> ResourceResponseMethodInvoker.requireExpectedReturnResource(
            wrongNote, target, "result"));
    assertThrows(NoSuchMethodException.class,
        () -> ResourceResponseMethodInvoker.requireExpectedReturnResource(
            wrongParagraph, target, "result"));
    assertThrows(NoSuchMethodException.class,
        () -> ResourceResponseMethodInvoker.requireExpectedReturnResource(
            expected, target, "other-result"));
  }

  private static final class PublicMethodTarget {
    private boolean invoked;

    public void run() {
      invoked = true;
    }
  }
}
