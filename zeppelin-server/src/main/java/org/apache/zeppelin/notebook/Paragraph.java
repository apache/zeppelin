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

import com.google.gson.JsonArray;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.zeppelin.common.JsonSerializable;
import org.apache.zeppelin.display.AngularObject;
import org.apache.zeppelin.display.AngularObjectRegistry;
import org.apache.zeppelin.display.GUI;
import org.apache.zeppelin.display.Input;
import org.apache.zeppelin.interpreter.Constants;
import org.apache.zeppelin.interpreter.ExecutionContext;
import org.apache.zeppelin.interpreter.Interpreter;
import org.apache.zeppelin.interpreter.Interpreter.FormType;
import org.apache.zeppelin.interpreter.InterpreterContext;
import org.apache.zeppelin.interpreter.InterpreterException;
import org.apache.zeppelin.interpreter.InterpreterNotFoundException;
import org.apache.zeppelin.interpreter.InterpreterResult;
import org.apache.zeppelin.interpreter.InterpreterResult.Code;
import org.apache.zeppelin.interpreter.InterpreterResultMessage;
import org.apache.zeppelin.interpreter.InterpreterSetting;
import org.apache.zeppelin.interpreter.ManagedInterpreterGroup;
import org.apache.zeppelin.interpreter.remote.RemoteInterpreter;
import org.apache.zeppelin.interpreter.thrift.InterpreterCompletion;
import org.apache.zeppelin.resource.ResourcePool;
import org.apache.zeppelin.scheduler.Job;
import org.apache.zeppelin.scheduler.JobWithProgressPoller;
import org.apache.zeppelin.scheduler.Scheduler;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.apache.zeppelin.user.Credentials;
import org.apache.zeppelin.user.UserCredentials;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.annotations.VisibleForTesting;

/**
 * Paragraph is a representation of an execution unit.
 */
public class Paragraph extends JobWithProgressPoller<InterpreterResult> implements Cloneable,
    JsonSerializable {

  private static final Logger LOGGER = LoggerFactory.getLogger(Paragraph.class);

  private String title;
  // text is composed of intpText and scriptText.
  private volatile String text;
  private String user;
  private Date dateUpdated;
  private int progress;
  // paragraph configs like isOpen, colWidth, etc
  private Map<String, Object> config = new HashMap<>();
  // form and parameter settings
  public GUI settings = new GUI();
  private InterpreterResult results;
  // Preserve legacy application metadata when a notebook is read and saved.
  private JsonArray apps;

  /************** Transient fields which are not serializabled  into note json **************/
  private transient String intpText;
  private transient String scriptText;
  private transient Interpreter interpreter;
  private transient volatile RunSource runSource;
  private transient volatile boolean runInProgress;
  private transient boolean removed;
  // Guarded by this paragraph's monitor. Allocate only when runs overlap.
  private transient ArrayDeque<Run> queuedRuns;
  private transient String interpreterGroupId;
  private transient Note note;
  private transient AuthenticationInfo subject;
  // personalized
  private transient Map<String, Paragraph> userParagraphMap = new HashMap<>();
  private transient Map<String, String> localProperties = new HashMap<>();

  private Map<String, ParagraphRuntimeInfo> runtimeInfos = new HashMap<>();
  private transient List<InterpreterResultMessage> outputBuffer = new ArrayList<>();


  public static final class RunResult {
    private final Status status;
    private final InterpreterResult result;
    private final boolean interpreterNotFound;

    private RunResult(Status status, InterpreterResult result) {
      this(status, result, false);
    }

    private RunResult(Status status, InterpreterResult result, boolean interpreterNotFound) {
      this.status = status;
      this.result = result;
      this.interpreterNotFound = interpreterNotFound;
    }

    public boolean isInterpreterNotFound() {
      return interpreterNotFound;
    }

    public Status getStatus() {
      return status;
    }

    public InterpreterResult getResult() {
      return result;
    }
  }

  /** One admitted invocation, independent of the editor and any later invocation. */
  public static final class Run {
    private final String interpreterGroupId;
    private final String text;
    private final String title;
    private final AuthenticationInfo subject;
    private final Map<String, Object> config;
    private final Map<String, Object> editorConfig;
    private final Map<String, Object> editorParams;
    private final GUI gui = new GUI();
    private final Map<String, Object> noteInputParams;
    private final Map<String, Input> noteInputForms;
    private final GUI noteGui = new GUI();
    private final CompletableFuture<Status> dispatch = new CompletableFuture<>();
    private final CompletableFuture<Status> start = new CompletableFuture<>();
    private final CompletableFuture<RunResult> completion = new CompletableFuture<>();
    private boolean hasScript;

    private Run(String interpreterGroupId, String text, AuthenticationInfo subject,
                Paragraph paragraph) {
      this.interpreterGroupId = interpreterGroupId;
      this.text = text;
      this.title = paragraph.title;
      this.subject = subject == null ? null : new AuthenticationInfo(subject.getUser(),
          subject.getRoles() == null ? null : new HashSet<>(subject.getRoles()), subject.getTicket());
      this.editorConfig = copyRunValues(paragraph.config);
      this.config = copyRunValues(editorConfig);
      this.editorParams = copyRunValues(paragraph.settings.getParams());
      gui.setParams(copyRunValues(editorParams));
      synchronized (paragraph.note) {
        noteInputParams = copyRunValues(paragraph.note.getNoteParams());
        noteGui.setParams(copyRunValues(noteInputParams));
        noteInputForms = new LinkedHashMap<>(paragraph.note.getNoteForms());
        noteGui.setForms(new LinkedHashMap<>(noteInputForms));
      }
    }

    /** PENDING indicates successful dispatch; ERROR and ABORT indicate pre-start failures. */
    public void onDispatch(Consumer<Status> callback) {
      dispatch.thenAccept(callback);
    }

    /** PENDING denotes worker start; FINISHED denotes a skip without a worker. */
    public void onStart(Consumer<Status> callback) {
      start.thenAccept(callback);
    }

    public boolean hasScript() {
      return hasScript;
    }

    public boolean wasDispatched() {
      return dispatch.getNow(null) == Status.PENDING;
    }

    public RunResult await() {
      try {
        return completion.get();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return new RunResult(Status.ABORT, null);
      } catch (ExecutionException e) {
        throw new IllegalStateException(e);
      }
    }

    private void finish(Status status, InterpreterResult result) {
      finish(new RunResult(status, result));
    }

    private void finish(RunResult result) {
      completion.complete(result);
      dispatch.complete(result.getStatus());
      start.complete(result.getStatus());
    }
  }

  private static Map<String, Object> copyRunValues(Map<String, Object> values) {
    Map<String, Object> copy = new HashMap<>();
    values.forEach((key, value) -> copy.put(key, copyRunValue(value)));
    return copy;
  }

  private static Object copyRunValue(Object value) {
    if (value instanceof Map) {
      Map<Object, Object> copy = new LinkedHashMap<>();
      ((Map<?, ?>) value).forEach((key, entry) -> copy.put(key, copyRunValue(entry)));
      return copy;
    }
    if (value instanceof List) {
      List<Object> copy = new ArrayList<>(((List<?>) value).size());
      for (Object entry : (List<?>) value) {
        copy.add(copyRunValue(entry));
      }
      return copy;
    }
    return value;
  }

  private static final class RunSource {
    private final Run run;
    private final String interpreterName;
    private final String script;
    private final Map<String, String> properties;
    private final Interpreter interpreter;
    private Scheduler scheduler;
    private boolean closing;
    private InterpreterResult result;

    private RunSource(Run run, ParagraphTextParser.ParseResult parsed, Interpreter interpreter) {
      this.run = run;
      this.interpreterName = parsed.getIntpText();
      this.script = parsed.getScriptText();
      this.properties = parsed.getLocalProperties();
      this.interpreter = interpreter;
    }
  }

  @VisibleForTesting
  Paragraph() {
    super(generateId(), null);
  }

  public Paragraph(String paragraphId, Note note, ParagraphJobListener listener) {
    super(paragraphId, generateId(), listener);
    this.note = note;
  }

  public Paragraph(Note note, ParagraphJobListener listener) {
    super(generateId(), listener);
    this.note = note;
  }

  // used for clone paragraph
  public Paragraph(Paragraph p2) {
    super(p2.getId(), null);
    this.note = p2.note;
    this.settings.setParams(new HashMap<>(p2.settings.getParams()));
    this.settings.setForms(new LinkedHashMap<>(p2.settings.getForms()));
    this.setConfig(new HashMap<>(p2.getConfig()));
    this.setAuthenticationInfo(p2.getAuthenticationInfo());
    this.title = p2.title;
    this.text = p2.text;
    this.results = p2.results;
    setStatus(p2.getStatus());
  }

  private static String generateId() {
    return "paragraph_" + System.currentTimeMillis() + "_" + Math.abs(new SecureRandom().nextInt());
  }

  public Map<String, Paragraph> getUserParagraphMap() {
    return userParagraphMap;
  }

  public synchronized Paragraph getUserParagraph(String user) {
    if (!userParagraphMap.containsKey(user)) {
      cloneParagraphForUser(user);
    }
    return userParagraphMap.get(user);
  }

  @Override
  public void setResult(InterpreterResult result) {
    this.results = result;
  }

  public Paragraph cloneParagraphForUser(String user) {
    Paragraph p = new Paragraph(this);
    // reset status to READY when clone Paragraph for personalization.
    p.status = Status.READY;
    addUser(p, user);
    return p;
  }

  private void setIntpText(String newIntptext) {
    this.intpText = newIntptext;
  }

  public void clearUserParagraphs() {
    userParagraphMap.clear();
  }

  public void addUser(Paragraph p, String user) {
    userParagraphMap.put(user, p);
  }

  public String getUser() {
    return user;
  }

  public String getText() {
    return text;
  }

  public void setText(String newText) {
    this.text = newText;
    this.dateUpdated = new Date();
    parseText();
  }

  public void parseText() {
    // parse text to get interpreter component
    if (this.text == null) {
      localProperties = new HashMap<>();
      setIntpText(null);
      scriptText = null;
      return;
    }
    // clean localProperties, otherwise previous localProperties will be used for the next run
    ParagraphTextParser.ParseResult result = ParagraphTextParser.parse(this.text);
    localProperties = result.getLocalProperties();
    setIntpText(result.getIntpText());
    this.scriptText = result.getScriptText();
  }

  public AuthenticationInfo getAuthenticationInfo() {
    return subject;
  }

  public void setAuthenticationInfo(AuthenticationInfo subject) {
    this.subject = subject;
    if (subject != null) {
      this.user = subject.getUser();
    }
  }

  public String getTitle() {
    return title;
  }

  public void setTitle(String title) {
    this.title = title;
  }

  public String getIntpText() {
    return intpText;
  }

  public String getScriptText() {
    return scriptText;
  }

  public void setNote(Note note) {
    this.note = note;
  }

  public Note getNote() {
    return note;
  }

  public Map<String, String> getLocalProperties() {
    return localProperties;
  }

  public boolean isEnabled() {
    Boolean enabled = (Boolean) config.get("enabled");
    return enabled == null || enabled.booleanValue();
  }

  public Interpreter getBindedInterpreter() throws InterpreterNotFoundException {
    return bindInterpreter(intpText, user);
  }

  Interpreter bindInterpreter(String interpreterName, String user)
      throws InterpreterNotFoundException {
    ExecutionContext executionContext = note.getExecutionContext();
    executionContext.setUser(user);
    executionContext.setInterpreterGroupId(interpreterGroupId);
    return note.getInterpreterFactory().getInterpreter(interpreterName, executionContext);
  }

  public void setInterpreter(Interpreter interpreter) {
    this.interpreter = interpreter;
  }

  public Interpreter getInterpreter() {
    return interpreter;
  }

  public List<InterpreterCompletion> completion(String buffer, int cursor) {
    Paragraph completionParagraph = new Paragraph(this);
    completionParagraph.interpreterGroupId = interpreterGroupId;
    completionParagraph.setText(buffer);
    try {
      completionParagraph.interpreter = completionParagraph.getBindedInterpreter();
    } catch (InterpreterNotFoundException e) {
      LOGGER.debug("Unable to get completion because there's no interpreter bind to it", e);
      return new ArrayList<>();
    }
    cursor = completionParagraph.calculateCursorPosition(buffer, cursor);
    InterpreterContext interpreterContext = completionParagraph.getInterpreterContext(null);

    try {
      return completionParagraph.interpreter.completion(
          completionParagraph.scriptText, cursor, interpreterContext);
    } catch (InterpreterException e) {
      LOGGER.warn("Fail to get completion", e);
      return new ArrayList<>();
    }
  }

  public int calculateCursorPosition(String buffer, int cursor) {
    if (this.scriptText.isEmpty()) {
      return 0;
    }
    // Try to find the right cursor from this startPos, otherwise you may get the wrong cursor.
    // e.g.  %spark.pyspark  spark.
    int startPos = this.intpText == null ? 0 : this.intpText.length();
    int countCharactersBeforeScript = buffer.indexOf(this.scriptText, startPos);
    if (countCharactersBeforeScript > 0) {
      cursor -= countCharactersBeforeScript;
    }

    return cursor;
  }

  @Override
  public InterpreterResult getReturn() {
    return results;
  }

  @Override
  public int progress() {
    try {
      RunSource source = runSource;
      Interpreter activeInterpreter = source == null ? interpreter : source.interpreter;
      if (activeInterpreter != null) {
        int value = activeInterpreter.getProgress(getInterpreterContext(source));
        synchronized (this) {
          if (runSource == source) {
            progress = value;
          }
        }
        return value;
      } else {
        return 0;
      }
    } catch (InterpreterException e) {
      throw new RuntimeException("Fail to get progress", e);
    }
  }

  @Override
  public Map<String, Object> info() {
    return null;
  }

  private boolean shouldSkipRunParagraph(RunSource source) {
    boolean checkEmptyConfig = (Boolean) source.run.config
        .getOrDefault(InterpreterSetting.PARAGRAPH_CONFIG_CHECK_EMTPY, true);
    // Local properties can customize the behavior of the interpreter, e.g. %spark(pool=pool1).
    return checkEmptyConfig && StringUtils.isEmpty(source.script) && source.properties.isEmpty();
  }

  public boolean execute(boolean blocking) {
    return execute(null, blocking);
  }

  /**
   * Return true only when paragraph run successfully with state of FINISHED.
   * @param blocking
   * @return
   */
  public boolean execute(String interpreterGroupId, boolean blocking) {
    Run run = submit(interpreterGroupId, text, subject);
    return blocking ? run.await().getStatus() == Status.FINISHED
        : run.dispatch.getNow(Status.PENDING) == Status.PENDING;
  }

  public synchronized Run submit(String interpreterGroupId, String submittedText,
                                 AuthenticationInfo submittedSubject) {
    Run run = new Run(interpreterGroupId, submittedText, submittedSubject, this);
    if (removed || note.isRemoved()) {
      run.finish(Status.ABORT, null);
    } else if (runInProgress) {
      if (runSource != null && runSource.closing) {
        run.finish(Status.ABORT, null);
      } else {
        if (queuedRuns == null) {
          queuedRuns = new ArrayDeque<>();
        }
        queuedRuns.addLast(run);
      }
    } else {
      runInProgress = true;
      startRun(run, false);
      dispatchQueuedRuns();
    }
    return run;
  }

  private void startRun(Run run, boolean recovering) {
    this.interpreterGroupId = run.interpreterGroupId;
    String interpreterName = null;
    try {
      ParagraphTextParser.ParseResult parsed =
          ParagraphTextParser.parse(StringUtils.defaultString(run.text));
      interpreterName = parsed.getIntpText();
      run.hasScript = StringUtils.isNotEmpty(parsed.getScriptText());
      interpreter = bindInterpreter(interpreterName,
          run.subject == null ? user : run.subject.getUser());
      RunSource source = new RunSource(run, parsed, interpreter);
      InterpreterSetting interpreterSetting = ((ManagedInterpreterGroup)
          interpreter.getInterpreterGroup()).getInterpreterSetting();
      run.config.putAll(interpreterSetting.getConfig(interpreter.getClassName()));

      runSource = source;
      boolean enabled = !Boolean.FALSE.equals(run.config.get("enabled"));
      if (!recovering) {
        setReturn(null, null);
        cleanOutputBuffer();
        cleanRuntimeInfos();
        setStatus(Status.PENDING);
      }
      if (shouldSkipRunParagraph(source) || !enabled) {
        mergeRunChanges(config, run.editorConfig, run.config);
        setStatus(Status.FINISHED);
        run.dispatch.complete(Status.PENDING);
        finishRun(run, new RunResult(Status.FINISHED, getReturn()));
        return;
      }

      if (recovering) {
        setStatus(Status.READY);
        source.properties.put("isRecover", "true");
        for (List<Interpreter> sessions : interpreter.getInterpreterGroup().values()) {
          for (Interpreter intp : sessions) {
            if (intp instanceof RemoteInterpreter) {
              ((RemoteInterpreter) intp).setOpened(true);
            }
          }
        }
      }

      source.scheduler = interpreter.getScheduler();
      source.scheduler.submit(this);
      run.dispatch.complete(Status.PENDING);
    } catch (InterpreterNotFoundException e) {
      InterpreterResult result = setInterpreterNotFound(e, interpreterName);
      finishRun(run, new RunResult(Status.ERROR, result, true));
    } catch (RuntimeException | LinkageError e) {
      setUnexpectedException(e);
      finishRun(run, new RunResult(Status.ERROR, getReturn()));
    }
  }

  private void finishRun(Run run, RunResult result) {
    runSource = null;
    interpreterGroupId = null;
    run.finish(result);
  }

  @Override
  protected synchronized void onSchedulerRelease(Scheduler scheduler, boolean stopped) {
    RunSource source = runSource;
    if (source == null || source.scheduler != scheduler) {
      return;
    }
    // Detach canceled requests before completing the active run and invoking callbacks.
    if (stopped || source.closing || note.isRemoved()) {
      cancelQueuedRuns();
    }
    source.run.finish(getStatus(), source.result);
    runSource = null;
    interpreterGroupId = null;
    dispatchQueuedRuns();
  }

  private void dispatchQueuedRuns() {
    while (runSource == null && queuedRuns != null) {
      Run next = queuedRuns.removeFirst();
      if (queuedRuns.isEmpty()) {
        queuedRuns = null;
      }
      startRun(next, false);
    }
    runInProgress = runSource != null;
  }

  synchronized void removeFromNote() {
    removed = true;
    cancelQueuedRuns();
  }

  private void cancelQueuedRuns() {
    ArrayDeque<Run> canceled = queuedRuns;
    queuedRuns = null;
    if (canceled != null) {
      for (Run run : canceled) {
        run.finish(Status.ABORT, null);
      }
    }
  }

  public synchronized void cancelRuns() {
    cancelQueuedRuns();
    if (!isTerminated() && (runInProgress || isRunning() || getStatus().isPending())) {
      abort();
    }
  }

  /** Retain scheduler ownership across the early ABORT published during interpreter close. */
  public synchronized void closeRuns(Scheduler scheduler, boolean cancel) {
    if (runSource != null && runSource.scheduler == scheduler) {
      runSource.closing = true;
      cancelQueuedRuns();
      if (cancel && !isTerminated()) {
        abort();
        setStatus(Status.ABORT);
      }
    }
  }

  public boolean hasRunInProgress() {
    return runInProgress;
  }

  @Override
  protected boolean mayStart() {
    return !removed && !note.isRemoved() && super.mayStart();
  }

  @Override
  public void onJobStarted() {
    runSource.run.start.complete(Status.PENDING);
    super.onJobStarted();
  }

  @Override
  protected void setExecutionResult(InterpreterResult result) {
    runSource.result = result;
    super.setExecutionResult(result);
  }

  @Override
  protected InterpreterResult getExecutionResult() {
    RunSource source = runSource;
    return source == null ? getReturn() : source.result;
  }

  synchronized List<Paragraph> snapshotUserParagraphs() {
    return new ArrayList<>(userParagraphMap.values());
  }

  public AuthenticationInfo getRunAuthenticationInfo() {
    RunSource source = runSource;
    return source == null || source.run.subject == null ? subject : source.run.subject;
  }

  // Apply only interpreter-produced changes whose editor values still match the run's input.
  private static <T> boolean mergeRunChanges(Map<String, T> editor, Map<String, T> input,
                                             Map<String, T> updated) {
    boolean changed = false;
    Set<String> keys = new HashSet<>(input.keySet());
    keys.addAll(updated.keySet());
    for (String key : keys) {
      if ((input.containsKey(key) != updated.containsKey(key)
          || !Objects.equals(input.get(key), updated.get(key)))
          && input.containsKey(key) == editor.containsKey(key)
          && Objects.equals(input.get(key), editor.get(key))) {
        if (updated.containsKey(key)) {
          editor.put(key, updated.get(key));
        } else {
          editor.remove(key);
        }
        changed = true;
      }
    }
    return changed;
  }

  private synchronized void publishRunGui(Run run) {
    mergeRunChanges(config, run.editorConfig, run.config);
    Map<String, Object> params = new HashMap<>(settings.getParams());
    if (mergeRunChanges(params, run.editorParams, run.gui.getParams())) {
      settings.setParams(params);
    }
    settings.setForms(run.gui.getForms());
  }

  @Override
  protected InterpreterResult jobRun() throws Throwable {
    RunSource source = runSource;
    Run run = source.run;
    AuthenticationInfo subject = run.subject;
    try {
      if (source.properties.getOrDefault("isRecover", "false").equals("false")) {
        this.runtimeInfos.clear();
      }
      Interpreter interpreter = source.interpreter;
      String runUser = subject == null ? null : subject.getUser();
      LOGGER.info("Run paragraph [paragraph_id: {}, interpreter: {}, note_id: {}, user: {}]",
              getId(), interpreter.getClassName(), note.getId(), runUser);
      InterpreterSetting interpreterSetting = ((ManagedInterpreterGroup)
              interpreter.getInterpreterGroup()).getInterpreterSetting();
      if (interpreterSetting.getStatus() != InterpreterSetting.Status.READY) {
        String message = String.format("Interpreter Setting '%s' is not ready, its status is %s",
                interpreterSetting.getName(), interpreterSetting.getStatus());
        LOGGER.error(message);
        throw new RuntimeException(message);
      }
      if (subject != null && !interpreterSetting.isUserAuthorized(subject.getUsersAndRoles())) {
        String msg = String.format("%s has no permission for %s", runUser, source.interpreterName);
        LOGGER.error(msg);
        return new InterpreterResult(Code.ERROR, msg);
      }

      for (Paragraph p : userParagraphMap.values()) {
        p.setText(getText());
      }

      // inject form
      String script = source.script;
      String form = source.properties.getOrDefault("form", interpreter.getFormType().name());
      if (form.equalsIgnoreCase("simple")) {
        // inputs will be built from script body
        LinkedHashMap<String, Input> inputs = Input.extractSimpleQueryForm(script, false);
        LinkedHashMap<String, Input> noteInputs = Input.extractSimpleQueryForm(script, true);
        final AngularObjectRegistry angularRegistry =
                interpreter.getInterpreterGroup().getAngularObjectRegistry();
        String scriptBody = extractVariablesFromAngularRegistry(script, inputs, angularRegistry);

        run.gui.setForms(inputs);
        noteInputs.forEach(run.noteGui.getForms()::putIfAbsent);
        synchronized (note) {
          publishNoteRunForms(run);
        }
        script = Input.getSimpleQuery(run.noteGui.getParams(), scriptBody, true);
        script = Input.getSimpleQuery(run.gui.getParams(), script, false);
      } else {
        run.gui.clear();
      }

      LOGGER.debug("RUN : {}", script);
      try {
        InterpreterContext context = getInterpreterContext(source);
        InterpreterContext.set(context);

        // Inject credentials
        String injectPropStr = interpreter.getProperty(Constants.INJECT_CREDENTIALS, "false");
        injectPropStr = context.getStringLocalProperty(Constants.INJECT_CREDENTIALS, injectPropStr);
        boolean shouldInjectCredentials = Boolean.parseBoolean(injectPropStr);

        InterpreterResult ret = null;
        if (shouldInjectCredentials) {
          UserCredentials creds = context.getAuthenticationInfo().getUserCredentials();
          CredentialInjector credinjector = new CredentialInjector(creds);
          String code = credinjector.replaceCredentials(script);
          ret = interpreter.interpret(code, context);
          ret = credinjector.hidePasswords(ret);
        } else {
          ret = interpreter.interpret(script, context);
        }

        if (interpreter.getFormType() == FormType.NATIVE) {
          synchronized (note) {
            Map<String, Object> params = new HashMap<>(note.getNoteParams());
            if (mergeRunChanges(params, run.noteInputParams, run.noteGui.getParams())) {
              note.setNoteParams(params);
            }
            publishNoteRunForms(run);
          }
        }

        publishRunGui(run);
        if (Code.KEEP_PREVIOUS_RESULT == ret.code()) {
          return getReturn();
        }

        Paragraph p = getUserParagraph(runUser);
        if (null != p) {
          p.setResult(ret);
          p.settings.setParams(run.gui.getParams());
        }

        return ret;
      } finally {
        InterpreterContext.remove();
      }
    } catch (Exception e) {
      return new InterpreterResult(Code.ERROR, ExceptionUtils.getStackTrace(e));
    } finally {
      source.properties.remove("isRecover");
    }
  }

  private void publishNoteRunForms(Run run) {
    Map<String, Input> forms = new LinkedHashMap<>(note.getNoteForms());
    if (mergeRunChanges(forms, run.noteInputForms, run.noteGui.getForms())) {
      note.setNoteForms(forms);
    }
  }

  @Override
  protected boolean jobAbort() {
    RunSource source = runSource;
    Interpreter activeInterpreter = source == null ? interpreter : source.interpreter;
    if (activeInterpreter == null) {
      return true;
    }
    try {
      activeInterpreter.cancel(getInterpreterContext(source));
    } catch (InterpreterException e) {
      throw new RuntimeException(e);
    }

    return true;
  }

  private InterpreterContext getInterpreterContext(RunSource source) {
    AngularObjectRegistry registry = null;
    ResourcePool resourcePool = null;
    String replName = null;
    Interpreter activeInterpreter = source == null ? interpreter : source.interpreter;
    if (activeInterpreter != null) {
      registry = activeInterpreter.getInterpreterGroup().getAngularObjectRegistry();
      resourcePool = activeInterpreter.getInterpreterGroup().getResourcePool();
      InterpreterSetting interpreterSetting = ((ManagedInterpreterGroup)
              activeInterpreter.getInterpreterGroup()).getInterpreterSetting();
      replName = interpreterSetting.getName();
    }

    Credentials credentials = note.getCredentials();
    AuthenticationInfo subject = source == null ? this.subject : source.run.subject;
    if (subject != null) {
      UserCredentials userCredentials;
      try {
        userCredentials = credentials.getUserCredentials(subject.getUser());
      } catch (IOException e) {
        LOGGER.warn("Unable to get Usercredentials. Working with empty UserCredentials", e);
        userCredentials = new UserCredentials();
      }
      subject.setUserCredentials(userCredentials);
    }

    return InterpreterContext.builder()
            .setNoteId(note.getId())
            .setNoteName(note.getName())
            .setParagraphId(getId())
            .setReplName(replName)
            .setParagraphTitle(source == null ? title : source.run.title)
            .setParagraphText(source == null ? text : source.run.text)
            .setAuthenticationInfo(subject)
            .setLocalProperties(source == null ? localProperties : source.properties)
            .setConfig(source == null ? config : source.run.config)
            .setGUI(source == null ? settings : source.run.gui)
            .setNoteGUI(source == null ? getNoteGui() : source.run.noteGui)
            .setAngularObjectRegistry(registry)
            .setResourcePool(resourcePool)
            .build();
  }

  public void setStatusToUserParagraph(Status status) {
    AuthenticationInfo actor = getRunAuthenticationInfo();
    String user = actor == null ? getUser() : actor.getUser();
    if (null != user) {
      getUserParagraph(user).setStatus(status);
    }
  }

  public Map<String, Object> getConfig() {
    return config;
  }

  // NOTE: function setConfig(...) will overwrite all configuration
  // Merge configuration, you need to use function mergeConfig(...)
  public void setConfig(Map<String, Object> config) {
    this.config = new HashMap<>(config);
  }

  // [ZEPPELIN-3919] Paragraph config default value can be customized
  // apply the `interpreter-setting.json` config
  // When creating a paragraph, it will update some of the configuration
  // parameters of the paragraph from the web side.
  // Need to deal with 2 situations
  // 1. The interpreter does not have a config configuration set,
  //    so newConfig is equal to null, Need to be processed using the
  //    default parameters of the interpreter
  // 2. The user manually modified the  interpreter types of this paragraph.
  //    Need to delete the existing configuration of this paragraph,
  //    update with the specified interpreter configuration
  public void mergeConfig(Map<String, Object> newConfig) {
    this.config.putAll(newConfig);
  }

  public void updateConfig(Map<String, String> newConfig) {
    this.config.putAll(newConfig);
  }

  public void setReturn(InterpreterResult value, Throwable t) {
    setResult(value);
    setException(t);
  }

  String extractVariablesFromAngularRegistry(String scriptBody, Map<String, Input> inputs,
      AngularObjectRegistry angularRegistry) {

    final String noteId = this.getNote().getId();
    final String paragraphId = this.getId();

    final Set<String> keys = new HashSet<>(inputs.keySet());

    for (String varName : keys) {
      final AngularObject paragraphScoped = angularRegistry.get(varName, noteId, paragraphId);
      final AngularObject noteScoped = angularRegistry.get(varName, noteId, null);
      final AngularObject angularObject = paragraphScoped != null ? paragraphScoped : noteScoped;
      if (angularObject != null) {
        inputs.remove(varName);
        final String pattern = "[$][{]\\s*" + varName + "\\s*(?:=[^}]+)?[}]";
        scriptBody = scriptBody.replaceAll(pattern, angularObject.get().toString());
      }
    }
    return scriptBody;
  }

  public boolean isValidInterpreter(String replName) {
    try {
      ExecutionContext executionContext = note.getExecutionContext();
      executionContext.setUser(user);
      executionContext.setInterpreterGroupId(interpreterGroupId);
      return note.getInterpreterFactory().getInterpreter(replName, executionContext) != null;
    } catch (InterpreterNotFoundException e) {
      return false;
    }
  }

  public void updateRuntimeInfos(String label, String tooltip, Map<String, String> infos,
      String group, String intpSettingId) {
    if (this.runtimeInfos == null) {
      this.runtimeInfos = new HashMap<>();
    }

    if (infos != null) {
      for (String key : infos.keySet()) {
        ParagraphRuntimeInfo info = this.runtimeInfos.get(key);
        if (info == null) {
          info = new ParagraphRuntimeInfo(key, label, tooltip, group, intpSettingId);
          this.runtimeInfos.put(key, info);
        }
        info.addValue(infos);
      }
    }
  }

  public Map<String, ParagraphRuntimeInfo> getRuntimeInfos() {
    return runtimeInfos;
  }

  public void cleanRuntimeInfos() {
    this.runtimeInfos.clear();
  }

  public void cleanOutputBuffer() {
    this.outputBuffer.clear();
  }

  /**
   * Save the buffered output to InterpreterResults. So that open another tab or refresh
   * note you can see the latest checkpoint's output.
   */
  public void checkpointOutput() {
    LOGGER.info("Checkpoint Paragraph output for paragraph: {}", getId());
    this.results = new InterpreterResult(Code.SUCCESS);
    for (InterpreterResultMessage buffer : outputBuffer) {
      results.add(buffer);
    }
  }

  @VisibleForTesting
  public void waitUntilFinished() throws InterruptedException {
    while(!isTerminated()) {
      LOGGER.debug("Wait for paragraph to be finished");
      Thread.sleep(1000);
    }
  }

  @VisibleForTesting
  public void waitUntilRunning() throws InterruptedException {
    while(!isRunning()) {
      LOGGER.debug("Wait for paragraph to be running");
      Thread.sleep(1000);
    }
  }

  private GUI getNoteGui() {
    GUI gui = new GUI();
    gui.setParams(this.note.getNoteParams());
    gui.setForms(this.note.getNoteForms());
    return gui;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    if (!super.equals(o)) {
      return false;
    }

    Paragraph paragraph = (Paragraph) o;

    if (title != null ? !title.equals(paragraph.title) : paragraph.title != null) {
      return false;
    }
    if (text != null ? !text.equals(paragraph.text) : paragraph.text != null) {
      return false;
    }
    if (user != null ? !user.equals(paragraph.user) : paragraph.user != null) {
      return false;
    }
    if (dateUpdated != null ?
        !dateUpdated.equals(paragraph.dateUpdated) : paragraph.dateUpdated != null) {
      return false;
    }
    if (config != null ? !config.equals(paragraph.config) : paragraph.config != null) {
      return false;
    }
    if (settings != null ? !settings.equals(paragraph.settings) : paragraph.settings != null) {
      return false;
    }

    return results != null ?
        results.equals(paragraph.results) : paragraph.results == null;

  }

  @Override
  public int hashCode() {
    int result1 = super.hashCode();
    result1 = 31 * result1 + (title != null ? title.hashCode() : 0);
    result1 = 31 * result1 + (text != null ? text.hashCode() : 0);
    result1 = 31 * result1 + (user != null ? user.hashCode() : 0);
    result1 = 31 * result1 + (dateUpdated != null ? dateUpdated.hashCode() : 0);
    result1 = 31 * result1 + (config != null ? config.hashCode() : 0);
    result1 = 31 * result1 + (settings != null ? settings.hashCode() : 0);
    result1 = 31 * result1 + (results != null ? results.hashCode() : 0);
    return result1;
  }

  @Override
  public String toJson() {
    return note.getNoteParser().toJson(this);
  }

  public Paragraph fromJson(String json) {
    return note.getNoteParser().fromJson(json);
  }

  public void updateOutputBuffer(int index, InterpreterResult.Type type, String output) {
    InterpreterResultMessage interpreterResultMessage = new InterpreterResultMessage(type, output);;
    if (outputBuffer.size() == index) {
      outputBuffer.add(interpreterResultMessage);
    } else if (outputBuffer.size() > index) {
      outputBuffer.set(index, interpreterResultMessage);
    } else {
      LOGGER.warn("Get output of index: {}, but there's only {} output in outputBuffer", index, outputBuffer.size());
    }
  }

  public synchronized void recover() {
    if (!runInProgress) {
      LOGGER.info("Recovering paragraph: {}", getId());
      runInProgress = true;
      startRun(new Run(null, text, subject, this), true);
      dispatchQueuedRuns();
    }
  }

  public void setInterpreterNotFound(InterpreterNotFoundException e) {
    setInterpreterNotFound(e, intpText);
  }

  private InterpreterResult setInterpreterNotFound(InterpreterNotFoundException e,
                                                   String interpreterName) {
    String message;
    if (StringUtils.isBlank(interpreterName)) {
      message = "No interpreter is bound to this note. "
              + "Please check the interpreter settings.";
    } else {
      message = String.format("Interpreter %s not found", interpreterName);
    }
    InterpreterResult intpResult =
      new InterpreterResult(InterpreterResult.Code.ERROR, message);
    setReturn(intpResult, e);
    setStatus(Job.Status.ERROR);
    return intpResult;
  }

  public void setUnexpectedException(Throwable e) {
    InterpreterResult intpResult =
      new InterpreterResult(InterpreterResult.Code.ERROR,
        "Unexpected exception: " + ExceptionUtils.getStackTrace(e));
    setReturn(intpResult, e);
    setStatus(Job.Status.ERROR);
  }
}
