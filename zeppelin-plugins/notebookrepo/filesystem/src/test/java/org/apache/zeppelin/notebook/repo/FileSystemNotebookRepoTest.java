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

package org.apache.zeppelin.notebook.repo;


import org.apache.commons.io.FileUtils;
import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.fs.FileSystem;
import org.apache.hadoop.fs.Path;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.notebook.GsonNoteParser;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteInfo;
import org.apache.zeppelin.notebook.NoteParser;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FileSystemNotebookRepoTest {

  private ZeppelinConfiguration zConf;
  private Configuration hadoopConf;
  private FileSystem fs;
  private FileSystemNotebookRepo hdfsNotebookRepo;
  private String notebookDir;
  private File outsideDir;
  private AuthenticationInfo authInfo = AuthenticationInfo.ANONYMOUS;
  private NoteParser noteParser;

  @BeforeEach
  void setUp() throws IOException {
    notebookDir = Files.createTempDirectory("FileSystemNotebookRepoTest").toFile().getAbsolutePath();
    outsideDir = Files.createTempDirectory("FileSystemNotebookRepoTestOutside").toFile();
    zConf = ZeppelinConfiguration.load();
    noteParser = new GsonNoteParser(zConf);
    zConf.setProperty(ZeppelinConfiguration.ConfVars.ZEPPELIN_NOTEBOOK_DIR.getVarName(),
        notebookDir);
    hadoopConf = new Configuration();
    fs = FileSystem.get(hadoopConf);
    hdfsNotebookRepo = new FileSystemNotebookRepo();
    hdfsNotebookRepo.init(zConf, noteParser);
  }

  @AfterEach
  void tearDown() throws IOException {
    FileUtils.deleteDirectory(new File(notebookDir));
    FileUtils.deleteDirectory(outsideDir);
  }

  @Test
  void testBasics() throws IOException {
    assertEquals(0, hdfsNotebookRepo.list(authInfo).size());

    // create a new note
    Note note = new Note();
    note.setZeppelinConfiguration(zConf);
    note.setNoteParser(noteParser);
    note.setPath("/title_1");

    Map<String, Object> config = new HashMap<>();
    config.put("config_1", "value_1");
    config.put("isZeppelinNotebookCronEnable", false);
    note.setConfig(config);
    hdfsNotebookRepo.save(note, authInfo);
    assertEquals(1, hdfsNotebookRepo.list(authInfo).size());

    // read this note from hdfs
    Note note_copy = hdfsNotebookRepo.get(note.getId(), note.getPath(), authInfo);
    assertEquals(note.getName(), note_copy.getName());
    assertEquals(note.getConfig(), note_copy.getConfig());

    // update this note
    note.setPersonalizedMode(true);
    hdfsNotebookRepo.save(note, authInfo);
    assertEquals(1, hdfsNotebookRepo.list(authInfo).size());
    note_copy = hdfsNotebookRepo.get(note.getId(), note.getPath(), authInfo);
    assertEquals(note.getName(), note_copy.getName());
    assertEquals(note.getConfig(), note_copy.getConfig());

    // move this note
    String newPath = "/new_folder/title_1";
    hdfsNotebookRepo.move(note.getId(), note.getPath(), newPath, authInfo);
    assertEquals(1, hdfsNotebookRepo.list(authInfo).size());
    assertEquals("title_1", hdfsNotebookRepo.get(note.getId(), newPath, authInfo).getName());

    // delete this note
    hdfsNotebookRepo.remove(note.getId(), newPath, authInfo);
    assertEquals(0, hdfsNotebookRepo.list(authInfo).size());

    // create another new note under folder
    note = new Note();
    note.setZeppelinConfiguration(zConf);
    note.setNoteParser(noteParser);
    note.setPath("/folder1/title_1");
    note.setConfig(config);
    hdfsNotebookRepo.save(note, authInfo);
    assertEquals(1, hdfsNotebookRepo.list(authInfo).size());

    hdfsNotebookRepo.move("/folder1", "/folder2/folder3", authInfo);
    Map<String, NoteInfo> notesInfo = hdfsNotebookRepo.list(authInfo);
    assertEquals(1, notesInfo.size());

    assertEquals("/folder2/folder3/title_1", notesInfo.get(note.getId()).getPath());

    // delete folder
    hdfsNotebookRepo.remove("/folder2", authInfo);
    assertEquals(0, hdfsNotebookRepo.list(authInfo).size());
  }

  @Test
  void testRejectsInvalidNotePaths() throws IOException {
    Note note = new Note();
    note.setZeppelinConfiguration(zConf);
    note.setNoteParser(noteParser);
    String originalPath = "/folder/note";
    note.setPath(originalPath);
    hdfsNotebookRepo.save(note, authInfo);

    String invalidPath = outsidePath("note");
    assertDoesNotThrow(() -> NotebookPathValidator.rejectTraversalSegments(invalidPath));
    String id = note.getId();
    note.setPath(invalidPath);
    assertContainmentRejection(
        () -> hdfsNotebookRepo.validateNotePath(id, invalidPath, authInfo));
    assertContainmentRejection(() -> hdfsNotebookRepo.save(note, authInfo));
    note.setPath(originalPath);
    assertContainmentRejection(() -> hdfsNotebookRepo.get(id, invalidPath, authInfo));
    assertContainmentRejection(
        () -> hdfsNotebookRepo.validateNoteMove(id, originalPath, invalidPath, authInfo));
    assertContainmentRejection(
        () -> hdfsNotebookRepo.move(id, invalidPath, "/renamed", authInfo));
    assertContainmentRejection(
        () -> hdfsNotebookRepo.move(id, originalPath, invalidPath, authInfo));
    assertContainmentRejection(() -> hdfsNotebookRepo.remove(id, invalidPath, authInfo));

    assertEquals(originalPath, hdfsNotebookRepo.list(authInfo).get(id).getPath());
    assertEquals(note.getName(), hdfsNotebookRepo.get(id, originalPath, authInfo).getName());
  }

  @Test
  void testRejectsInvalidFolderPaths() throws IOException {
    Note note = new Note();
    note.setZeppelinConfiguration(zConf);
    note.setNoteParser(noteParser);
    note.setPath("/folder/note");
    hdfsNotebookRepo.save(note, authInfo);

    String invalidPath = outsidePath("folder");
    assertDoesNotThrow(() -> NotebookPathValidator.rejectTraversalSegments(invalidPath));
    assertContainmentRejection(
        () -> hdfsNotebookRepo.validateFolderMove(invalidPath, "/renamed", authInfo));
    assertContainmentRejection(
        () -> hdfsNotebookRepo.validateFolderMove("/folder", invalidPath, authInfo));
    assertContainmentRejection(
        () -> hdfsNotebookRepo.validateFolderRemoval(invalidPath, authInfo));
    assertContainmentRejection(
        () -> hdfsNotebookRepo.move(invalidPath, "/renamed", authInfo));
    assertContainmentRejection(
        () -> hdfsNotebookRepo.move("/folder", invalidPath, authInfo));
    assertContainmentRejection(() -> hdfsNotebookRepo.remove(invalidPath, authInfo));
    assertThrows(IOException.class, () -> hdfsNotebookRepo.remove("/", authInfo));

    assertEquals(note.getPath(), hdfsNotebookRepo.list(authInfo).get(note.getId()).getPath());
    assertEquals(note.getName(),
        hdfsNotebookRepo.get(note.getId(), note.getPath(), authInfo).getName());
  }

  private String outsidePath(String name) {
    return "/" + new Path(outsideDir.toURI()) + "/" + name;
  }

  private void assertContainmentRejection(ThrowingOperation operation) {
    IOException exception = assertThrows(IOException.class, operation::run);
    assertEquals("Path must resolve below the notebook directory", exception.getMessage());
  }

  @FunctionalInterface
  private interface ThrowingOperation {
    void run() throws IOException;
  }

  @Test
  void testComplicatedScenarios() throws IOException {
    // scenario_1: notebook_dir is not clean. There're some unrecognized dir and file under notebook_dir
    fs.mkdirs(new Path(notebookDir, "1/2"));
    OutputStream out = fs.create(new Path(notebookDir, "1/a.json"));
    out.close();

    assertEquals(0, hdfsNotebookRepo.list(authInfo).size());

    // scenario_2: note_folder is existed.
    // create a new note
    Note note = new Note();
    note.setZeppelinConfiguration(zConf);
    note.setNoteParser(noteParser);
    note.setPath("/title_1");
    Map<String, Object> config = new HashMap<>();
    config.put("config_1", "value_1");
    note.setConfig(config);

    hdfsNotebookRepo.save(note, authInfo);
    assertEquals(1, hdfsNotebookRepo.list(authInfo).size());
  }
}
