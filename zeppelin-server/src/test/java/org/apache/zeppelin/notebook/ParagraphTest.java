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

package org.apache.zeppelin.notebook;


import org.apache.commons.lang3.tuple.Triple;
import org.apache.zeppelin.display.AngularObject;
import org.apache.zeppelin.display.AngularObjectBuilder;
import org.apache.zeppelin.display.AngularObjectRegistry;
import org.apache.zeppelin.display.Input;
import org.apache.zeppelin.interpreter.AbstractInterpreterTest;
import org.apache.zeppelin.interpreter.Constants;
import org.apache.zeppelin.interpreter.Interpreter;
import org.apache.zeppelin.interpreter.Interpreter.FormType;
import org.apache.zeppelin.interpreter.InterpreterContext;
import org.apache.zeppelin.interpreter.InterpreterNotFoundException;
import org.apache.zeppelin.interpreter.InterpreterOption;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.interpreter.InterpreterResult.Code;
import org.apache.zeppelin.interpreter.InterpreterResult.Type;
import org.apache.zeppelin.interpreter.InterpreterResultMessage;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.InterpreterSetting.Status;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.resource.ResourcePool;
import org.apache.zeppelin.scheduler.AbstractScheduler;
import org.apache.zeppelin.scheduler.Job;
import org.apache.zeppelin.scheduler.JobListener;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.apache.zeppelin.user.Credentials;
import org.apache.zeppelin.user.UserCredentials;
import org.apache.zeppelin.user.UsernamePassword;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ParagraphTest extends AbstractInterpreterTest {

  private static final class TestScheduler extends AbstractScheduler {
    TestScheduler() {
      super("paragraph-test");
    }

    @Override
    public void runJobInScheduler(Job<?> job) {
      runJob(job);
    }

    @Override
    public void stop(int timeout, TimeUnit unit) {
      stop();
    }

    void runNext() {
      runJobInScheduler(queue.remove());
    }
  }

  @Test
  void runsOnlyTheAcceptedSourceEvenIfEditedDuringBindingAndSubmittedAgain() throws Throwable {
    Note note = mock(Note.class);
    when(note.getCredentials()).thenReturn(mock(Credentials.class));
    Paragraph paragraph = spy(new Paragraph("queued", note, null));
    paragraph.setAuthenticationInfo(new AuthenticationInfo("user"));
    paragraph.setText("%test(marker=submitted) first");

    Interpreter interpreter = mock(Interpreter.class);
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    InterpreterSetting setting = mock(InterpreterSetting.class);
    TestScheduler scheduler = new TestScheduler();
    String edited = "%other(marker=edited) second";
    doAnswer(invocation -> {
      paragraph.setText(edited);
      return interpreter;
    }).when(paragraph).bindInterpreter("test", "user");
    doReturn(interpreter).when(paragraph).bindInterpreter("other", "user");
    when(interpreter.getScheduler()).thenReturn(scheduler);
    when(interpreter.getInterpreterGroup()).thenReturn(group);
    when(interpreter.getFormType()).thenReturn(FormType.NONE);
    when(group.getInterpreterSetting()).thenReturn(setting);
    when(setting.getStatus()).thenReturn(Status.READY);
    when(setting.isUserAuthorized(any())).thenReturn(true);
    when(interpreter.interpret(anyString(), any(InterpreterContext.class)))
        .thenReturn(new InterpreterResult(Code.SUCCESS));

    assertTrue(paragraph.execute(false));
    assertTrue(paragraph.execute(false));
    scheduler.runNext();

    verify(interpreter).interpret(eq("first"), Mockito.argThat(context ->
        "%test(marker=submitted) first".equals(context.getParagraphText())
            && "submitted".equals(context.getStringLocalProperty("marker", ""))));
    assertEquals(edited, paragraph.getText());
    await().until(() -> scheduler.getJob(paragraph.getId()) != null);
    scheduler.runNext();
    assertEquals(Job.Status.FINISHED, paragraph.getStatus());
    verify(interpreter).interpret(eq("second"), Mockito.argThat(context ->
        edited.equals(context.getParagraphText())
            && "edited".equals(context.getStringLocalProperty("marker", ""))));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @Timeout(10)
  void retryRunsAfterInterpreterLinkageFailure(boolean queued) throws Throwable {
    Note note = mock(Note.class);
    when(note.getCredentials()).thenReturn(mock(Credentials.class));
    Paragraph paragraph = spy(new Paragraph("binding-failure", note, null));
    AuthenticationInfo actor = new AuthenticationInfo("user");
    Interpreter interpreter = mock(Interpreter.class);
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    InterpreterSetting setting = mock(InterpreterSetting.class);
    TestScheduler scheduler = new TestScheduler();
    doThrow(new NoClassDefFoundError("missing/Dependency")).doReturn(interpreter)
        .when(paragraph).bindInterpreter("test", "user");
    doReturn(interpreter).when(paragraph).bindInterpreter("other", "user");
    when(interpreter.getScheduler()).thenReturn(scheduler);
    when(interpreter.getInterpreterGroup()).thenReturn(group);
    when(interpreter.getFormType()).thenReturn(FormType.NONE);
    when(group.getInterpreterSetting()).thenReturn(setting);
    when(setting.getStatus()).thenReturn(Status.READY);
    when(setting.isUserAuthorized(any())).thenReturn(true);
    when(interpreter.interpret(anyString(), any(InterpreterContext.class)))
        .thenReturn(new InterpreterResult(Code.SUCCESS));

    if (queued) {
      paragraph.submit(null, "%other active", actor);
    }
    Paragraph.Run failed = paragraph.submit(null, "%test fails to bind", actor);
    Paragraph.Run retry = paragraph.submit(null, "%test retry", actor);
    if (queued) {
      scheduler.runNext();
    }

    Paragraph.RunResult failure = failed.await();
    assertEquals(Job.Status.ERROR, failure.getStatus());
    assertEquals(Code.ERROR, failure.getResult().code());
    assertFalse(failed.wasDispatched());

    scheduler.runNext();
    assertEquals(Job.Status.FINISHED, retry.await().getStatus());
    assertFalse(paragraph.hasRunInProgress());
    verify(interpreter).interpret(eq("retry"), any(InterpreterContext.class));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @Timeout(10)
  void closeOrDeletionCancelsWaitingRunsAndRetainsTheJobUntilRelease(boolean deleted)
      throws Throwable {
    Note note = mock(Note.class);
    when(note.getCredentials()).thenReturn(mock(Credentials.class));
    Paragraph paragraph = spy(new Paragraph("closing", note, null));
    AuthenticationInfo actor = new AuthenticationInfo("user");
    Interpreter interpreter = mock(Interpreter.class);
    ManagedInterpreterGroup group = mock(ManagedInterpreterGroup.class);
    InterpreterSetting setting = mock(InterpreterSetting.class);
    TestScheduler scheduler = new TestScheduler();
    doReturn(interpreter).when(paragraph).bindInterpreter("test", "user");
    when(interpreter.getScheduler()).thenReturn(scheduler);
    when(interpreter.getInterpreterGroup()).thenReturn(group);
    when(group.getInterpreterSetting()).thenReturn(setting);

    Paragraph.Run active = paragraph.submit(null, "%test first", actor);
    Paragraph.Run queued = paragraph.submit(null, "%test second", actor);
    if (deleted) {
      paragraph.removeFromNote();
    } else {
      paragraph.closeRuns(scheduler, true);
      assertEquals(Job.Status.ABORT, paragraph.getStatus());
    }
    assertTrue(paragraph.hasRunInProgress());
    assertEquals(Job.Status.ABORT, queued.await().getStatus());
    assertFalse(queued.wasDispatched());
    assertEquals(Job.Status.ABORT, paragraph.submit(null, "%test third", actor).await().getStatus());

    scheduler.runNext();
    assertEquals(Job.Status.ABORT, active.await().getStatus());
    assertFalse(paragraph.hasRunInProgress());
    verify(interpreter, never()).interpret(anyString(), any(InterpreterContext.class));
  }

  @Test
  void scriptBodyWithReplName() {
    Note note = createNote();
    Paragraph paragraph = new Paragraph(note, null);
    paragraph.setText("%test (1234567");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("(1234567", paragraph.getScriptText());

    paragraph.setText("%test 1234567");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("1234567", paragraph.getScriptText());
  }

  @Test
  void nullTextClearsParsedExecutionState() {
    Paragraph paragraph = new Paragraph(createNote(), null);
    paragraph.setText("%test(p1=v1) stale");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("stale", paragraph.getScriptText());
    assertEquals("v1", paragraph.getLocalProperties().get("p1"));

    paragraph.setText(null);

    assertNull(paragraph.getText());
    assertNull(paragraph.getIntpText());
    assertNull(paragraph.getScriptText());
    assertTrue(paragraph.getLocalProperties().isEmpty());
  }

  @Test
  void scriptBodyWithoutReplName() {
    Note note = createNote();
    Paragraph paragraph = new Paragraph(note, null);
    paragraph.setText("1234567");
    assertEquals("", paragraph.getIntpText());
    assertEquals("1234567", paragraph.getScriptText());
  }

  @Test
  void replNameAndNoBody() {
    Note note = createNote();
    Paragraph paragraph = new Paragraph(note, null);
    paragraph.setText("%test");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("", paragraph.getScriptText());
  }

  @Test
  void replSingleCharName() {
    Note note = createNote();
    Paragraph paragraph = new Paragraph(note, null);
    paragraph.setText("%r a");
    assertEquals("r", paragraph.getIntpText());
    assertEquals("a", paragraph.getScriptText());
  }

  @Test
  void testParagraphProperties() {
    Note note = createNote();
    Paragraph paragraph = new Paragraph(note, null);
    paragraph.setText("%test(p1=v1,p2=v2) a");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("a", paragraph.getScriptText());
    assertEquals(2, paragraph.getLocalProperties().size());
    assertEquals("v1", paragraph.getLocalProperties().get("p1"));
    assertEquals("v2", paragraph.getLocalProperties().get("p2"));

    // properties with space
    paragraph.setText("%test(p1=v1,  p2=v2) a");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("a", paragraph.getScriptText());
    assertEquals(2, paragraph.getLocalProperties().size());
    assertEquals("v1", paragraph.getLocalProperties().get("p1"));
    assertEquals("v2", paragraph.getLocalProperties().get("p2"));

    // empty properties
    paragraph.setText("%test() a");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("a", paragraph.getScriptText());
    assertEquals(0, paragraph.getLocalProperties().size());
  }

  @Test
  void testInvalidProperties() {
    Note note = createNote();
    Paragraph paragraph = new Paragraph(note, null);
    assertThrows(RuntimeException.class,
            () -> {
              paragraph.setText("%test(p1=v1=v2) a");
            },
            "Invalid paragraph properties format");
  }

  @Test
  void replInvalid() {
    Note note = createNote();
    Paragraph paragraph = new Paragraph(note, null);
    paragraph.setText("foo %r");
    assertEquals("", paragraph.getIntpText());
    assertEquals("foo %r", paragraph.getScriptText());

    paragraph.setText("foo%r");
    assertEquals("", paragraph.getIntpText());
    assertEquals("foo%r", paragraph.getScriptText());

    paragraph.setText("% foo");
    assertEquals("", paragraph.getIntpText());
    assertEquals("% foo", paragraph.getScriptText());
  }

  @Test
  void replNameEndsWithWhitespace() {
    Note note = createNote();
    Paragraph paragraph = new Paragraph(note, null);
    paragraph.setText("%test\r\n###Hello");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("\r\n###Hello", paragraph.getScriptText());

    paragraph.setText("%test\t###Hello");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("\t###Hello", paragraph.getScriptText());

    paragraph.setText("%test\u000b###Hello");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("\u000b###Hello", paragraph.getScriptText());

    paragraph.setText("%test\f###Hello");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("\f###Hello", paragraph.getScriptText());

    paragraph.setText("%test\n###Hello");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("\n###Hello", paragraph.getScriptText());

    paragraph.setText("%test ###Hello");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("###Hello", paragraph.getScriptText());

    paragraph.setText(" %test ###Hello");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("###Hello", paragraph.getScriptText());

    paragraph.setText("\n\r%test ###Hello");
    assertEquals("test", paragraph.getIntpText());
    assertEquals("###Hello", paragraph.getScriptText());

    paragraph.setText("%\r\n###Hello");
    assertEquals("", paragraph.getIntpText());
    assertEquals("%\r\n###Hello", paragraph.getScriptText());
  }

  @Test
  void should_extract_variable_from_angular_object_registry() throws Exception {
    //Given
    final String noteId = "noteId";

    final AngularObjectRegistry registry = mock(AngularObjectRegistry.class);
    final Note note = mock(Note.class);
    final Map<String, Input> inputs = new HashMap<>();
    inputs.put("name", null);
    inputs.put("age", null);
    inputs.put("job", null);

    final String scriptBody = "My name is ${name} and I am ${age=20} years old. " +
            "My occupation is ${ job = engineer | developer | artists}";

    final Paragraph paragraph = new Paragraph(note, null);
    final String paragraphId = paragraph.getId();

    final AngularObject<String> nameAO = AngularObjectBuilder.build("name", "DuyHai DOAN", noteId,
            paragraphId);

    final AngularObject<Integer> ageAO = AngularObjectBuilder.build("age", 34, noteId, null);

    when(note.getId()).thenReturn(noteId);
    when(registry.get("name", noteId, paragraphId)).thenReturn(nameAO);
    when(registry.get("age", noteId, null)).thenReturn(ageAO);

    final String expected = "My name is DuyHai DOAN and I am 34 years old. " +
            "My occupation is ${ job = engineer | developer | artists}";
    //When
    final String actual = paragraph.extractVariablesFromAngularRegistry(scriptBody, inputs,
            registry);

    //Then
    verify(registry).get("name", noteId, paragraphId);
    verify(registry).get("age", noteId, null);
    assertEquals(actual, expected);
  }

  @Test
  void returnDefaultParagraphWithNewUser() {
    Paragraph p = new Paragraph("para_1", null, null);
    String defaultValue = "Default Value";
    p.setResult(new InterpreterResult(Code.SUCCESS, defaultValue));
    Paragraph newUserParagraph = p.getUserParagraph("new_user");
    assertNotNull(newUserParagraph);
    assertEquals(defaultValue, newUserParagraph.getReturn().message().get(0).getData());
  }

  @Disabled
  @Test
  void returnUnchangedResultsWithDifferentUser() throws Throwable {
    Note mockNote = mock(Note.class);
    when(mockNote.getCredentials()).thenReturn(mock(Credentials.class));
    Paragraph spyParagraph = spy(new Paragraph("para_1", mockNote, null));

    Interpreter mockInterpreter = mock(Interpreter.class);
    TestScheduler scheduler = new TestScheduler();
    when(mockInterpreter.getScheduler()).thenReturn(scheduler);
    doReturn(mockInterpreter).when(spyParagraph).bindInterpreter(anyString(), any());

    ManagedInterpreterGroup mockInterpreterGroup = mock(ManagedInterpreterGroup.class);
    when(mockInterpreter.getInterpreterGroup()).thenReturn(mockInterpreterGroup);
    when(mockInterpreterGroup.getId()).thenReturn("mock_id_1");
    when(mockInterpreterGroup.getAngularObjectRegistry()).thenReturn(mock(AngularObjectRegistry.class));
    when(mockInterpreterGroup.getResourcePool()).thenReturn(mock(ResourcePool.class));

    List<InterpreterSetting> spyInterpreterSettingList = spy(new ArrayList<>());
    InterpreterSetting mockInterpreterSetting = mock(InterpreterSetting.class);
    when(mockInterpreterGroup.getInterpreterSetting()).thenReturn(mockInterpreterSetting);
    InterpreterOption mockInterpreterOption = mock(InterpreterOption.class);
    when(mockInterpreterSetting.getOption()).thenReturn(mockInterpreterOption);
    when(mockInterpreterOption.permissionIsSet()).thenReturn(false);
    when(mockInterpreterSetting.getStatus()).thenReturn(Status.READY);
    when(mockInterpreterSetting.getId()).thenReturn("mock_id_1");
    when(mockInterpreterSetting.getOrCreateInterpreterGroup(anyString(), anyString())).thenReturn(mockInterpreterGroup);
    when(mockInterpreterSetting.isUserAuthorized(any(List.class))).thenReturn(true);
    spyInterpreterSettingList.add(mockInterpreterSetting);
    when(mockNote.getId()).thenReturn("any_id");

    when(mockInterpreter.getFormType()).thenReturn(FormType.NONE);

    ParagraphJobListener mockJobListener = mock(ParagraphJobListener.class);
    doReturn(mockJobListener).when(spyParagraph).getListener();

    InterpreterResult mockInterpreterResult = mock(InterpreterResult.class);
    when(mockInterpreter.interpret(anyString(), Mockito.<InterpreterContext>any())).thenReturn(mockInterpreterResult);
    when(mockInterpreterResult.code()).thenReturn(Code.SUCCESS);

    // Actual test
    spyParagraph.setText("show result");
    List<InterpreterResultMessage> result1 = new ArrayList<>();
    result1.add(new InterpreterResultMessage(Type.TEXT, "result1"));
    when(mockInterpreterResult.message()).thenReturn(result1);

    AuthenticationInfo user1 = new AuthenticationInfo("user1");
    spyParagraph.setAuthenticationInfo(user1);
    assertTrue(spyParagraph.execute(false));
    scheduler.runNext();
    Paragraph p1 = spyParagraph.getUserParagraph(user1.getUser());

    mockInterpreterResult = mock(InterpreterResult.class);
    when(mockInterpreter.interpret(anyString(), Mockito.<InterpreterContext>any())).thenReturn(mockInterpreterResult);
    when(mockInterpreterResult.code()).thenReturn(Code.SUCCESS);

    List<InterpreterResultMessage> result2 = new ArrayList<>();
    result2.add(new InterpreterResultMessage(Type.TEXT, "result2"));
    when(mockInterpreterResult.message()).thenReturn(result2);

    AuthenticationInfo user2 = new AuthenticationInfo("user2");
    spyParagraph.setAuthenticationInfo(user2);
    assertTrue(spyParagraph.execute(false));
    scheduler.runNext();
    Paragraph p2 = spyParagraph.getUserParagraph(user2.getUser());

    assertNotEquals(p1.getReturn().toString(), p2.getReturn().toString());

    assertEquals(p1, spyParagraph.getUserParagraph(user1.getUser()));
  }

  @Test
  void testCursorPosition() {
    Paragraph paragraph = spy(new Paragraph());
    // left = buffer, middle = cursor position into source code, right = cursor position after parse
    List<Triple<String, Integer, Integer>> dataSet = Arrays.asList(
        Triple.of("%jdbc schema.", 13, 7),
        Triple.of("   %jdbc schema.", 16, 7),
        Triple.of(" \n%jdbc schema.", 15, 7),
        Triple.of("%jdbc schema.table.  ", 19, 13),
        Triple.of("%jdbc schema.\n\n", 13, 7),
        Triple.of("  %jdbc schema.tab\n\n", 18, 10),
        Triple.of("  \n%jdbc schema.\n \n", 16, 7),
        Triple.of("  \n%jdbc schema.\n \n", 16, 7),
        Triple.of("  \n%jdbc\n\n schema\n \n", 17, 9),
        Triple.of("%another\n\n schema.", 18, 10),
        Triple.of("\n\n schema.", 10, 10),
        Triple.of("schema.", 7, 7),
        Triple.of("schema. \n", 7, 7),
        Triple.of("  \n   %jdbc", 11, 0),
        Triple.of("\n   %jdbc", 9, 0),
        Triple.of("%jdbc  \n  schema", 16, 9),
        Triple.of("%jdbc  \n  \n   schema", 20, 13)
    );

    for (Triple<String, Integer, Integer> data : dataSet) {
      paragraph.setText(data.getLeft());
      Integer actual = paragraph.calculateCursorPosition(data.getLeft(), data.getMiddle());
      assertEquals(data.getRight(), actual);
    }
  }

  @Test
  void credentialReplacement() throws Throwable {
    Note mockNote = mock(Note.class);
    Credentials creds = mock(Credentials.class);
    when(mockNote.getCredentials()).thenReturn(creds);
    Paragraph spyParagraph = spy(new Paragraph("para_1", mockNote, null));
    UserCredentials uc = mock(UserCredentials.class);
    when(creds.getUserCredentials(anyString())).thenReturn(uc);
    UsernamePassword up = new UsernamePassword("user", "pwd");
    when(uc.getUsernamePassword("ent")).thenReturn(up);

    Interpreter mockInterpreter = mock(Interpreter.class);
    TestScheduler scheduler = new TestScheduler();
    when(mockInterpreter.getScheduler()).thenReturn(scheduler);
    doReturn(mockInterpreter).when(spyParagraph).bindInterpreter(anyString(), any());

    InterpreterSetting mockInterpreterSetting = mock(InterpreterSetting.class);
    when(mockInterpreterSetting.getStatus()).thenReturn(InterpreterSetting.Status.READY);
    when(mockInterpreterSetting.isUserAuthorized(anyList())).thenReturn(true);

    ManagedInterpreterGroup mockInterpreterGroup = mock(ManagedInterpreterGroup.class);
    when(mockInterpreter.getInterpreterGroup()).thenReturn(mockInterpreterGroup);
    when(mockInterpreterGroup.getId()).thenReturn("mock_id_1");
    when(mockInterpreterGroup.getAngularObjectRegistry()).thenReturn(mock(AngularObjectRegistry.class));
    when(mockInterpreterGroup.getResourcePool()).thenReturn(mock(ResourcePool.class));
    when(mockInterpreterGroup.getInterpreterSetting()).thenReturn(mockInterpreterSetting);
    when(mockInterpreter.getFormType()).thenReturn(FormType.NONE);

    ParagraphJobListener mockJobListener = mock(ParagraphJobListener.class);
    doReturn(mockJobListener).when(spyParagraph).getListener();

    InterpreterResult mockInterpreterResult = mock(InterpreterResult.class);
    when(mockInterpreter.interpret(anyString(), Mockito.<InterpreterContext>any())).thenReturn(mockInterpreterResult);
    when(mockInterpreterResult.code()).thenReturn(Code.SUCCESS);

    AuthenticationInfo user1 = new AuthenticationInfo("user1");
    spyParagraph.setAuthenticationInfo(user1);

    spyParagraph.setText("val x = \"usr={ent.user}&pass={ent.password}\"");

    // Credentials should only be injected when it is enabled for an interpreter or when specified in a local property
    when(mockInterpreter.getProperty(Constants.INJECT_CREDENTIALS, "false")).thenReturn("false");
    assertTrue(spyParagraph.execute(false));
    scheduler.runNext();
    verify(mockInterpreter).interpret(eq("val x = \"usr={ent.user}&pass={ent.password}\""), any(InterpreterContext.class));

    when(mockInterpreter.getProperty(Constants.INJECT_CREDENTIALS, "false")).thenReturn("true");
    mockInterpreter.setProperty(Constants.INJECT_CREDENTIALS, "false");
    assertTrue(spyParagraph.execute(false));
    scheduler.runNext();
    verify(mockInterpreter).interpret(eq("val x = \"usr=user&pass=pwd\""), any(InterpreterContext.class));

    // Check if local property override works
    when(mockInterpreter.getProperty(Constants.INJECT_CREDENTIALS, "false")).thenReturn("false");
    spyParagraph.setText("%test(" + Constants.INJECT_CREDENTIALS
        + "=true) val x = \"usr={ent.user}&pass={ent.password}\"");
    assertTrue(spyParagraph.execute(false));
    scheduler.runNext();
    verify(mockInterpreter, times(2)).interpret(eq("val x = \"usr=user&pass=pwd\""), any(InterpreterContext.class));

  }

  @Test
  void lookupErrorSurvivesClearingParagraphOutput() throws InterpreterNotFoundException {
    Note note = mock(Note.class);
    when(note.getCredentials()).thenReturn(mock(Credentials.class));
    Paragraph paragraph = spy(new Paragraph("lookup-error", note, null));
    AuthenticationInfo actor = new AuthenticationInfo("user");
    doThrow(new InterpreterNotFoundException("missing"))
        .when(paragraph).bindInterpreter("missing", "user");

    JobListener listener = mock(JobListener.class);
    doAnswer(invocation -> {
      // Clear the shared output after the error is published, but before the run completes.
      paragraph.setReturn(null, null);
      return null;
    }).when(listener).onStatusChange(eq(paragraph), any(), eq(Job.Status.ERROR));
    paragraph.setListener(listener);

    Paragraph.RunResult result = paragraph.submit(null, "%missing\nignored", actor).await();

    assertNull(paragraph.getReturn());
    assertTrue(result.isInterpreterNotFound());
    assertEquals(Code.ERROR, result.getResult().code());
    assertEquals("Interpreter missing not found", result.getResult().message().get(0).getData());
  }

  @Test
  void testInterpreterNotFoundMessageWhenIntpTextIsNull() {
    Note note = createNote();
    Paragraph paragraph = new Paragraph(note, null);
    // When no interpreter is specified, intpText is empty
    paragraph.setText("some code without interpreter");
    paragraph.setInterpreterNotFound(new InterpreterNotFoundException("test"));

    InterpreterResult result = paragraph.getReturn();
    assertEquals(Code.ERROR, result.code());
    assertEquals("No interpreter is bound to this note. "
        + "Please check the interpreter settings.",
        result.message().get(0).getData());
  }

  @Test
  void testInterpreterNotFoundMessageWhenIntpTextIsPresent() {
    Note note = createNote();
    Paragraph paragraph = new Paragraph(note, null);
    paragraph.setText("%invalid some code");
    paragraph.setInterpreterNotFound(new InterpreterNotFoundException("test"));

    InterpreterResult result = paragraph.getReturn();
    assertEquals(Code.ERROR, result.code());
    assertEquals("Interpreter invalid not found", result.message().get(0).getData());
  }
}
