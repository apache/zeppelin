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

import org.apache.hadoop.fs.Path;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.notebook.FileSystemStorage;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteInfo;
import org.apache.zeppelin.notebook.NoteParser;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * NotebookRepos for hdfs.
 *
 */
public class FileSystemNotebookRepo extends AbstractNotebookRepo {
  private static final Logger LOGGER = LoggerFactory.getLogger(FileSystemNotebookRepo.class);

  private FileSystemStorage fs;
  private Path notebookDir;

  public FileSystemNotebookRepo() {

  }

  @Override
  public void init(ZeppelinConfiguration zConf, NoteParser noteParser) throws IOException {
    super.init(zConf, noteParser);
    this.fs = new FileSystemStorage(zConf,
        zConf.getString(ZeppelinConfiguration.ConfVars.ZEPPELIN_NOTEBOOK_DIR));
    LOGGER.info("Creating FileSystem: {}", this.fs.getFs().getClass().getName());
    this.notebookDir = this.fs.makeQualified(new Path(zConf.getNotebookDir()));
    LOGGER.info("Using folder {} to store notebook", notebookDir);
    this.fs.tryMkDir(notebookDir);
  }

  @Override
  public Map<String, NoteInfo> list(AuthenticationInfo subject) throws IOException {
    List<Path> notePaths = fs.listAll(notebookDir);
    Map<String, NoteInfo> noteInfos = new HashMap<>();
    for (Path path : notePaths) {
      try {
        NoteInfo noteInfo = new NoteInfo(getNoteId(path.getName()),
            getNotePath(notebookDir.toString(), path.toString()));
        noteInfos.put(noteInfo.getId(), noteInfo);
      } catch (IOException e) {
        LOGGER.warn("Fail to get NoteInfo for note: {}", path.getName(), e);
      }
    }
    return noteInfos;
  }

  @Override
  public Note get(String noteId, String notePath, AuthenticationInfo subject) throws IOException {
    String content = this.fs.readFile(resolvePath(buildNoteFileName(noteId, notePath)));
    return noteParser.fromJson(noteId, content);
  }

  @Override
  public void save(Note note, AuthenticationInfo subject) throws IOException {
    Path path = resolvePath(buildNoteFileName(note));
    this.fs.writeFile(note.toJson(), path, true);
  }

  @Override
  public void validateNotePath(String noteId,
                               String notePath,
                               AuthenticationInfo subject) throws IOException {
    resolvePath(buildNoteFileName(noteId, notePath));
  }

  @Override
  public void move(String noteId,
                   String notePath,
                   String newNotePath,
                   AuthenticationInfo subject) throws IOException {
    Path src = resolvePath(buildNoteFileName(noteId, notePath));
    Path dest = resolvePath(buildNoteFileName(noteId, newNotePath));
    // [ZEPPELIN-4195] newNotePath parent path maybe not exist
    this.fs.tryMkDir(dest.getParent());
    this.fs.move(src, dest);
  }

  @Override
  public void validateNoteMove(String noteId,
                               String notePath,
                               String newNotePath,
                               AuthenticationInfo subject) throws IOException {
    resolvePath(buildNoteFileName(noteId, notePath));
    resolvePath(buildNoteFileName(noteId, newNotePath));
  }

  @Override
  public void move(String folderPath, String newFolderPath, AuthenticationInfo subject)
      throws IOException {
    Path src = resolveFolderPath(folderPath);
    Path dest = resolveFolderPath(newFolderPath);
    // [ZEPPELIN-4195] newFolderPath parent path maybe not exist
    this.fs.tryMkDir(dest.getParent());
    this.fs.move(src, dest);
  }

  @Override
  public void validateFolderMove(String folderPath,
                                 String newFolderPath,
                                 AuthenticationInfo subject) throws IOException {
    resolveFolderPath(folderPath);
    resolveFolderPath(newFolderPath);
  }

  @Override
  public void remove(String noteId, String notePath, AuthenticationInfo subject)
      throws IOException {
    if (!this.fs.delete(resolvePath(buildNoteFileName(noteId, notePath)))) {
      LOGGER.warn("Fail to move note, noteId: {}, notePath: {}", notePath, notePath);
    }
  }

  @Override
  public void remove(String folderPath, AuthenticationInfo subject) throws IOException {
    if (!this.fs.delete(resolveFolderPath(folderPath))) {
      LOGGER.warn("Fail to remove folder: {}", folderPath);
    }
  }

  @Override
  public void validateFolderRemoval(String folderPath,
                                    AuthenticationInfo subject) throws IOException {
    resolveFolderPath(folderPath);
  }

  private Path resolveFolderPath(String folderPath) throws IOException {
    NotebookPathValidator.requireAbsoluteFolderPath(folderPath);
    NotebookPathValidator.rejectTraversalSegments(folderPath);
    return resolvePath(folderPath.substring(1));
  }

  private Path resolvePath(String relativePath) throws IOException {
    Path path;
    try {
      path = new Path(notebookDir, relativePath);
    } catch (IllegalArgumentException e) {
      throw new IOException("Invalid notebook repository path", e);
    }

    // Compare Hadoop paths so the check includes the scheme, authority, and directory boundaries.
    for (Path parent = path.getParent(); parent != null; parent = parent.getParent()) {
      if (notebookDir.equals(parent)) {
        return path;
      }
    }
    throw new IOException("Path must resolve below the notebook directory");
  }

  @Override
  public void close() {
    LOGGER.warn("close is not implemented for FileSystemNotebookRepo");
  }

}
