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
package org.apache.zeppelin.rest;

import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.util.EntityUtils;
import org.apache.zeppelin.MiniZeppelinServer;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.notebook.Notebook;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.apache.zeppelin.user.SessionProof;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

public class NotebookSecurityRestApiTest extends AbstractTestRestApi {
  private static final String TERMINAL_CHALLENGE =
      "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

  Gson gson = new Gson();

  private static MiniZeppelinServer zepServer;
  private Notebook notebook;

  @BeforeAll
  public static void init() throws Exception {
    zepServer = new MiniZeppelinServer(NotebookSecurityRestApiTest.class.getSimpleName());
    zepServer.addConfigFile("shiro.ini", ZEPPELIN_SHIRO);
    zepServer.start();
  }
  @AfterAll
  public static void destroy() throws Exception {
    zepServer.destroy();
  }

  @BeforeEach
  void setup() {
    notebook = zepServer.getService(Notebook.class);
    zConf = zepServer.getZeppelinConfiguration();
  }

  @Test
  void testThatUserCanCreateAndRemoveNote() throws IOException {
    String noteId = createNoteForUser("test_1", "admin", "password1");
    assertNotNull(noteId);
    String id = getNoteIdForUser(noteId, "admin", "password1");
    assertThat(id, is(noteId));
    deleteNoteForUser(noteId, "admin", "password1");
  }

  @Test
  void testThatOtherUserCanAccessNoteIfPermissionNotSet() throws IOException {
    String noteId = createNoteForUser("test_2", "admin", "password1");

    userTryGetNote(noteId, "user1", "password2", isAllowed());

    deleteNoteForUser(noteId, "admin", "password1");
  }

  @Test
  void testThatOtherUserCannotAccessNoteIfPermissionSet() throws IOException {
    String noteId = createNoteForUser("test_3", "admin", "password1");

    //set permission
    String payload = "{ \"owners\": [\"admin\"], \"readers\": [\"user2\"], " +
            "\"runners\": [\"user2\"], \"writers\": [\"user2\"] }";
    CloseableHttpResponse put = httpPut("/notebook/" + noteId + "/permissions", payload , "admin", "password1");
    assertThat("test set note permission method:", put, isAllowed());
    put.close();

    userTryGetNote(noteId, "user1", "password2", isForbidden());

    userTryGetNote(noteId, "user2", "password3", isAllowed());

    deleteNoteForUser(noteId, "admin", "password1");
  }

  @Test
  void testThatOtherUserCannotCloneNoteIfPermissionSet() throws IOException {
    String noteId = createNoteForUser("test_5", "admin", "password1");
    try {
      //set permission
      String payload = "{ \"owners\": [\"admin\"], \"readers\": [\"user2\"], " +
              "\"runners\": [\"user2\"], \"writers\": [\"user2\"] }";
      CloseableHttpResponse put = httpPut("/notebook/" + noteId + "/permissions", payload , "admin", "password1");
      assertThat("test set note permission method:", put, isAllowed());
      put.close();

      userTryCloneNote(noteId, "clone_of_test_5", "user1", "password2", isForbidden());
    } finally {
      // the notes of this class all land on the same default path, so a leftover note would
      // make the next test fail on a name conflict instead of on its own assertion
      deleteNoteForUser(noteId, "admin", "password1");
    }
  }

  @Test
  void testThatWriterCannotRemoveNote() throws IOException {
    String noteId = createNoteForUser("test_4", "admin", "password1");

    //set permission
    String payload = "{ \"owners\": [\"admin\", \"user1\"], \"readers\": [\"user2\"], " +
            "\"runners\": [\"user2\"], \"writers\": [\"user2\"] }";
    CloseableHttpResponse put = httpPut("/notebook/" + noteId + "/permissions", payload , "admin", "password1");
    assertThat("test set note permission method:", put, isAllowed());
    put.close();

    userTryRemoveNote(noteId, "user2", "password3", isForbidden());
    userTryRemoveNote(noteId, "user1", "password2", isAllowed());

    notebook.processNote(noteId,
      deletedNote -> {
        assertNull(deletedNote, "Deleted note should be null");
        return null;
      });
  }

  @Test
  void testTerminalProofRequiresRunnerPermissionAndMatchesExecutionKey()
      throws IOException {
    String noteId = createNoteForUser("terminal_auth", "admin", "password1");
    String paragraphId = createParagraphForUser(
        noteId, "admin", "password1", "terminal", "%sh.terminal");
    String executionProofKey = SessionProof.generateKey();
    String expectedTerminalProof = SessionProof.createTerminalProof(
        executionProofKey, TERMINAL_CHALLENGE, noteId, paragraphId);
    notebook.processNote(noteId, note -> {
      AuthenticationInfo executionAuth = new AuthenticationInfo("user2");
      executionAuth.setExecutionProofKey(executionProofKey);
      Paragraph paragraph = note.getParagraph(paragraphId);
      setTerminalExecutionAuth(paragraph, executionAuth);
      paragraph.setResult(new InterpreterResult(
          InterpreterResult.Code.SUCCESS,
          InterpreterResult.Type.ANGULAR,
          "<iframe src=\"http://terminal.test/#noteId=" + noteId
              + "&paragraphId=" + paragraphId
              + "&challenge=" + TERMINAL_CHALLENGE + "\"></iframe>"));
      return null;
    });
    String endpoint = "/notebook/" + noteId + "/paragraph/" + paragraphId +
        "/terminal-auth";

    String permissions = "{ \"owners\": [\"admin\"], \"readers\": [\"user1\"], " +
        "\"runners\": [\"user2\", \"user3\"], \"writers\": [] }";
    try (CloseableHttpResponse put =
             httpPut("/notebook/" + noteId + "/permissions",
                 permissions, "admin", "password1")) {
      assertThat("set note permissions", put, isAllowed());
    }

    try (CloseableHttpResponse sharedResult =
             httpGet("/notebook/" + noteId, "user1", "password2")) {
      assertThat("reader can view the shared terminal result", sharedResult, isAllowed());
      String serializedNote = EntityUtils.toString(
          sharedResult.getEntity(), StandardCharsets.UTF_8);
      assertTrue(serializedNote.contains(TERMINAL_CHALLENGE),
          "the terminal challenge is visible in the shared result");
      assertFalse(serializedNote.contains(executionProofKey),
          "the execution proof key must not be serialized with a readable note");
      assertFalse(serializedNote.contains(expectedTerminalProof),
          "the terminal proof must not be serialized with a readable note");
    }

    String request = "{\"challenge\":\"" + TERMINAL_CHALLENGE + "\"}";
    try (CloseableHttpResponse readerResponse =
             httpPost(endpoint, request, "user1", "password2")) {
      assertThat("reader must not receive terminal proof", readerResponse, isForbidden());
    }
    try (CloseableHttpResponse otherRunnerResponse =
             httpPost(endpoint, request, "user3", "password4")) {
      assertThat("another runner must not claim the current user's terminal",
          otherRunnerResponse, isForbidden());
    }
    try (CloseableHttpResponse malformedResponse =
             httpPost(endpoint, "{not-json", "user2", "password3")) {
      assertThat("malformed terminal challenge", malformedResponse, isBadRequest());
    }

    String user2Ticket = getTicketForUser("user2", "password3");
    try (CloseableHttpResponse runnerResponse =
             httpPost(endpoint, request, "user2", "password3")) {
      assertThat("runner can receive terminal proof", runnerResponse, isAllowed());
      Map<String, Object> response = gson.fromJson(
          EntityUtils.toString(runnerResponse.getEntity(), StandardCharsets.UTF_8),
          new TypeToken<Map<String, Object>>() {}.getType());
      assertEquals(expectedTerminalProof, response.get("body"));
      assertNotEquals(
          SessionProof.createTerminalProof(
              user2Ticket, TERMINAL_CHALLENGE, noteId, paragraphId),
          response.get("body"),
          "The browser-visible session ticket must not forge a terminal proof");
    }

    String revokedPermissions =
        "{ \"owners\": [\"admin\"], \"readers\": [\"user1\"], " +
            "\"runners\": [\"user3\"], \"writers\": [] }";
    try (CloseableHttpResponse put =
             httpPut("/notebook/" + noteId + "/permissions",
                 revokedPermissions, "admin", "password1")) {
      assertThat("remove the executing user from runners", put, isAllowed());
    }
    try (CloseableHttpResponse revokedRunnerResponse =
             httpPost(endpoint, request, "user2", "password3")) {
      assertThat("a former runner must not receive a new terminal proof",
          revokedRunnerResponse, isForbidden());
    }

    deleteNoteForUser(noteId, "admin", "password1");
  }

  @Test
  void testTerminalProofUsesExistingPersonalizedExecution() throws IOException {
    String noteId = createNoteForUser("personalized_terminal_auth", "admin", "password1");
    String paragraphId = createParagraphForUser(
        noteId, "admin", "password1", "terminal", "%sh.terminal");
    String executionProofKey = SessionProof.generateKey();
    notebook.processNote(noteId, note -> {
      note.setPersonalizedMode(true);
      AuthenticationInfo executionAuth = new AuthenticationInfo("user2");
      executionAuth.setExecutionProofKey(executionProofKey);
      setTerminalExecutionAuth(note.getParagraph(paragraphId).getUserParagraph("user2"),
          executionAuth);
      return null;
    });

    String permissions = "{ \"owners\": [\"admin\"], \"readers\": [], " +
        "\"runners\": [\"user2\", \"user3\"], \"writers\": [] }";
    try (CloseableHttpResponse put =
             httpPut("/notebook/" + noteId + "/permissions",
                 permissions, "admin", "password1")) {
      assertThat("set note permissions", put, isAllowed());
    }

    String endpoint = "/notebook/" + noteId + "/paragraph/" + paragraphId +
        "/terminal-auth";
    String request = "{\"challenge\":\"" + TERMINAL_CHALLENGE + "\"}";
    try (CloseableHttpResponse nonExecutingRunnerResponse =
             httpPost(endpoint, request, "user3", "password4")) {
      assertThat("a non-executing runner must not create a personalized execution",
          nonExecutingRunnerResponse, isForbidden());
    }
    notebook.processNote(noteId, note -> {
      assertNull(note.getParagraph(paragraphId).getUserParagraphMap().get("user3"));
      return null;
    });

    try (CloseableHttpResponse executingRunnerResponse =
             httpPost(endpoint, request, "user2", "password3")) {
      assertThat("the personalized execution user can receive a terminal proof",
          executingRunnerResponse, isAllowed());
      Map<String, Object> response = gson.fromJson(
          EntityUtils.toString(executingRunnerResponse.getEntity(), StandardCharsets.UTF_8),
          new TypeToken<Map<String, Object>>() {}.getType());
      assertEquals(
          SessionProof.createTerminalProof(
              executionProofKey, TERMINAL_CHALLENGE, noteId, paragraphId),
          response.get("body"));
    }

    deleteNoteForUser(noteId, "admin", "password1");
  }

  private void setTerminalExecutionAuth(Paragraph paragraph, AuthenticationInfo auth) {
    try {
      Field field = Paragraph.class.getDeclaredField("terminalExecutionAuth");
      field.setAccessible(true);
      field.set(paragraph, auth);
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  private void userTryRemoveNote(String noteId, String user, String pwd,
          Matcher<? super CloseableHttpResponse> m) throws IOException {
    CloseableHttpResponse delete = httpDelete(("/notebook/" + noteId), user, pwd);
    assertThat(delete, m);
    delete.close();
  }

  private void userTryCloneNote(String noteId, String newNoteName, String user, String pwd,
          Matcher<? super CloseableHttpResponse> m) throws IOException {
    String jsonRequest = "{\"notePath\":\"" + newNoteName + "\"}";
    CloseableHttpResponse post = httpPost("/notebook/" + noteId, jsonRequest, user, pwd);
    assertThat(post, m);
    post.close();
  }

  private void userTryGetNote(String noteId, String user, String pwd,
          Matcher<? super CloseableHttpResponse> m) throws IOException {
    CloseableHttpResponse get = httpGet("/notebook/" + noteId, user, pwd);
    assertThat(get, m);
    get.close();
  }

  private String getNoteIdForUser(String noteId, String user, String pwd) throws IOException {
    CloseableHttpResponse get = httpGet("/notebook/" + noteId, user, pwd);
    assertThat("test note create method:", get, isAllowed());
    Map<String, Object> resp = gson.fromJson(EntityUtils.toString(get.getEntity(), StandardCharsets.UTF_8),
            new TypeToken<Map<String, Object>>() {}.getType());
    get.close();
    return (String) ((Map<String, Object>) resp.get("body")).get("id");
  }

  private String createNoteForUser(String noteName, String user, String pwd) throws IOException {
    String jsonRequest = "{\"name\":\"" + noteName + "\"}";
    CloseableHttpResponse post = httpPost("/notebook/", jsonRequest, user, pwd);
    assertThat("test note create method:", post, isAllowed());
    Map<String, Object> resp =
        gson.fromJson(
          EntityUtils.toString(post.getEntity(), StandardCharsets.UTF_8), new TypeToken<Map<String, Object>>() {}.getType());
    post.close();
    String newNoteId = (String) resp.get("body");
    notebook.processNote(newNoteId,
      newNote -> {
        assertNotNull(newNote, "Can not find new note by id");
        return null;
      });
    return newNoteId;
  }

  private void deleteNoteForUser(String noteId, String user, String pwd) throws IOException {
    CloseableHttpResponse delete = httpDelete(("/notebook/" + noteId), user, pwd);
    assertThat("Test delete method:", delete, isAllowed());
    delete.close();
    // make sure note is deleted
    if (!noteId.isEmpty()) {
      notebook.processNote(noteId,
        deletedNote -> {
          assertNull(deletedNote, "Deleted note should be null");
          return null;
        });
    }
  }

  private String createParagraphForUser(String noteId, String user, String pwd,
          String title, String text) throws IOException {
    String payload = "{\"title\": \"" + title + "\",\"text\": \"" + text + "\"}";
    try (CloseableHttpResponse post =
             httpPost(("/notebook/" + noteId + "/paragraph"), payload, user, pwd)) {
      assertThat("create paragraph", post, isAllowed());
      Map<String, Object> response = gson.fromJson(
          EntityUtils.toString(post.getEntity(), StandardCharsets.UTF_8),
          new TypeToken<Map<String, Object>>() {}.getType());
      return (String) response.get("body");
    }
  }

  private String getTicketForUser(String user, String pwd) throws IOException {
    try (CloseableHttpResponse get = httpGet("/security/ticket", user, pwd)) {
      assertThat("get user ticket", get, isAllowed());
      Map<String, Object> response = gson.fromJson(
          EntityUtils.toString(get.getEntity(), StandardCharsets.UTF_8),
          new TypeToken<Map<String, Object>>() {}.getType());
      Map<String, Object> body = (Map<String, Object>) response.get("body");
      return (String) body.get("ticket");
    }
  }

  private void setPermissionForNote(String noteId, String user, String pwd) throws IOException {
    String payload = "{\"owners\":[\"" + user + "\"],\"readers\":[\"" + user +
            "\"],\"runners\":[\"" + user + "\"],\"writers\":[\"" + user + "\"]}";
    CloseableHttpResponse put = httpPut(("/notebook/" + noteId + "/permissions"), payload, user, pwd);
    put.close();
  }
}
