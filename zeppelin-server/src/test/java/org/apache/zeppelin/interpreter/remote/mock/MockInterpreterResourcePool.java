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

package org.apache.zeppelin.interpreter.remote.mock;

import com.google.gson.Gson;
import org.apache.zeppelin.interpreter.Interpreter;
import org.apache.zeppelin.interpreter.InterpreterContext;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.interpreter.InterpreterResult.Code;
import org.apache.zeppelin.interpreter.InterpreterResultMessage;
import org.apache.zeppelin.interpreter.thrift.InterpreterCompletion;
import org.apache.zeppelin.resource.RemoteResourceResponseException;
import org.apache.zeppelin.resource.Resource;
import org.apache.zeppelin.resource.ResourcePool;
import org.apache.zeppelin.resource.ResourceResponseLimits;
import org.apache.zeppelin.tabledata.ColumnDef;
import org.apache.zeppelin.tabledata.InterpreterResultTableData;
import org.apache.zeppelin.tabledata.Row;
import org.apache.zeppelin.tabledata.TableDataProxy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

public class MockInterpreterResourcePool extends Interpreter {

  private static final Logger LOGGER = LoggerFactory.getLogger(MockInterpreterResourcePool.class);

  AtomicInteger numWatch = new AtomicInteger(0);

  public MockInterpreterResourcePool(Properties property) {
    super(property);
  }

  @Override
  public void open() {
  }

  @Override
  public void close() {

  }

  @Override
  public InterpreterResult interpret(String st, InterpreterContext context) {
    String[] stmt = st.split(" ");
    String cmd = stmt[0];
    String noteId = null;
    String paragraphId = null;
    String name = null;
    if (stmt.length >= 2) {
      String[] npn = stmt[1].split(":");
      if (npn.length >= 3) {
        noteId = npn[0];
        paragraphId = npn[1];
        name = npn[2];
      } else {
        name = stmt[1];
      }
    }
    String value = null;
    if (stmt.length >= 3) {
      value = stmt[2];
    }

    ResourcePool resourcePool = context.getResourcePool();
    Object ret = null;
    if (cmd.equals("put")) {
      resourcePool.put(noteId, paragraphId, name, value);
    } else if (cmd.equals("putArrayList")) {
      ArrayList<String> list = new ArrayList<>();
      list.add("forbidden");
      resourcePool.put(noteId, paragraphId, name, list);
    } else if (cmd.equals("putOversizedBytes")) {
      resourcePool.put(noteId, paragraphId, name,
          new byte[ResourceResponseLimits.MAX_MESSAGE_BYTES]);
    } else if (cmd.equals("putCallback")) {
      resourcePool.put(noteId, paragraphId, name, new CallbackValue(value));
    } else if (cmd.equals("putMethodTarget")) {
      resourcePool.put(noteId, paragraphId, name, new MethodTarget(value));
    } else if (cmd.equals("putTable")) {
      StringBuilder table = new StringBuilder("name\tcount\n");
      for (int index = 0; index < 64; index++) {
        table.append("row").append(index).append('\t').append(index).append('\n');
      }
      resourcePool.put(noteId, paragraphId, name, new InterpreterResultTableData(
          new InterpreterResultMessage(InterpreterResult.Type.TABLE, table.toString())));
    } else if (cmd.equals("putColumns")) {
      resourcePool.put(noteId, paragraphId, name, new ColumnDef[] {
          new ColumnDef("name", ColumnDef.TYPE.STRING),
          new ColumnDef("count", ColumnDef.TYPE.INT)
      });
    } else if (cmd.equals("putRow")) {
      resourcePool.put(noteId, paragraphId, name, new Row(new Object[] {"example", 7L}));
    } else if (cmd.equalsIgnoreCase("get")) {
      Resource resource = resourcePool.get(noteId, paragraphId, name);
      if (resource != null) {
        try {
          ret = resourcePool.get(noteId, paragraphId, name).get();
        } catch (RemoteResourceResponseException e) {
          return new InterpreterResult(Code.ERROR, e.getMessage());
        }
      } else {
        ret = "";
      }
    } else if (cmd.equals("remove")) {
      ret = resourcePool.remove(noteId, paragraphId, name);
    } else if (cmd.equals("getAll")) {
      ret = resourcePool.getAll();
    } else if (cmd.equals("invoke")) {
      Resource resource = resourcePool.get(noteId, paragraphId, name);
      LOGGER.info("Resource: " + resource);
      try {
        if (stmt.length >=4) {
          Resource res = resource.invokeMethod(value, stmt[3]);
          LOGGER.info("After invokeMethod: " + resource);
          ret = res.get();
        } else {
          ret = resource.invokeMethod(value);
          LOGGER.info("After invokeMethod: " + ret);
        }
      } catch (RemoteResourceResponseException e) {
        return new InterpreterResult(Code.ERROR, e.getMessage());
      }
    } else if (cmd.equals("readTable")) {
      try {
        TableDataProxy table = new TableDataProxy(resourcePool.get(noteId, paragraphId, name));
        ColumnDef[] columns = table.columns();
        Iterator<Row> rows = table.rows();
        Row firstRow = null;
        int rowCount = 0;
        while (rows.hasNext()) {
          Row row = rows.next();
          if (firstRow == null) {
            firstRow = row;
          }
          rowCount++;
        }
        boolean hasMoreRows = rows.hasNext();
        ret = columns[0].name() + ":" + columns[1].type() + ":" + rowCount + ":"
            + firstRow.get()[0] + ":" + firstRow.get()[1] + ":" + hasMoreRows;
      } catch (RemoteResourceResponseException e) {
        return new InterpreterResult(Code.ERROR, e.getMessage());
      }
    }

    try {
      Thread.sleep(500); // wait for watcher executed
    } catch (InterruptedException e) {
    }

    Gson gson = new Gson();
    return new InterpreterResult(Code.SUCCESS, gson.toJson(ret));
  }

  @Override
  public void cancel(InterpreterContext context) {
  }

  @Override
  public FormType getFormType() {
    return FormType.NATIVE;
  }

  @Override
  public int getProgress(InterpreterContext context) {
    return 0;
  }

  @Override
  public List<InterpreterCompletion> completion(String buf, int cursor,
                                                InterpreterContext interpreterContext) {
    return null;
  }

  public static final class MethodTarget implements Serializable {
    private static final long serialVersionUID = 1L;

    private final String markerDirectory;

    private MethodTarget(String markerDirectory) {
      this.markerDirectory = markerDirectory;
    }

    public ArrayList<String> forbiddenList() {
      ArrayList<String> list = new ArrayList<>();
      list.add("forbidden");
      return list;
    }

    public CallbackValue forbiddenCallback() {
      return new CallbackValue(markerDirectory);
    }
  }

  public static final class CallbackValue implements Serializable {
    private static final long serialVersionUID = 1L;

    private final String markerDirectory;

    private CallbackValue(String markerDirectory) {
      this.markerDirectory = markerDirectory;
    }

    private void writeObject(ObjectOutputStream output) throws IOException {
      Files.createDirectories(Paths.get(markerDirectory));
      Files.write(Paths.get(markerDirectory, "serialized"), new byte[] {1});
      output.defaultWriteObject();
    }

    private void readObject(ObjectInputStream input) throws IOException, ClassNotFoundException {
      input.defaultReadObject();
      Files.write(Paths.get(markerDirectory, "deserialized"), new byte[] {1});
    }
  }
}
