/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { ChangeDetectorRef } from '@angular/core';
import {
  AngularObjectRemove,
  AngularObjectUpdate,
  getAngularObjectRemovalName,
  GraphConfig,
  Message,
  MessageReceiveDataTypeMap,
  OP,
  ParagraphConfig,
  ParagraphConfigResult,
  ParagraphConfigResults,
  ParagraphEditorSetting,
  ParagraphSettings,
  ParagraphStates,
  isTerminalParagraphState,
  ParagraphItem,
  ParagraphIResultsMsgItem,
  WebSocketMessage,
  textChecksum
} from '@zeppelin/sdk';

import { diff_match_patch as DiffMatchPatch } from 'diff-match-patch';
import { isEmpty, isEqual } from 'lodash';

import {
  MessageEnvelopeListener,
  MessageListener,
  MessageListenersManager
} from '../message-listener/message-listener';
import { AngularContextManager } from './angular-context-manager';
import { NoteStatus } from './note-status';
import { ParagraphOutputState } from './paragraph-output-state';

/** The patches of one patch message this client sent. */
type SentPatch = Array<typeof DiffMatchPatch.patch_obj>;

export const ParagraphStatus = ParagraphStates;

export abstract class ParagraphBase extends MessageListenersManager {
  paragraph?: ParagraphItem;
  dirtyText?: string;
  // A run echoes its text, while an explicit save has a correlated reply.
  protected pendingEdit?: { text: string; msgId?: string };
  originalText?: string;
  isEntireNoteRunning = false;
  revisionView = false;
  diffMatchPatch = new DiffMatchPatch();
  isParagraphRunning = false;
  results: ParagraphIResultsMsgItem[] = [];
  configs: ParagraphConfigResults = {};
  progress = 0;
  colWidthOption = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12];
  editorSetting: ParagraphEditorSetting = {};
  private readonly outputState = new ParagraphOutputState();
  // One entry per patch message sent, since the server applies each message on its own.
  private readonly pendingParagraphSaves = new Map<
    string,
    { sequence: number; originalText?: string; sentText?: string; checked: boolean; ownPatches: SentPatch[] }
  >();
  private paragraphSaveSequence = 0;
  // Recovery requests are tracked apart from saves: a save acknowledges text this client sent,
  // while a recovery answer carries text it has not seen and must not discard edits made since.
  private readonly pendingParagraphFetches = new Map<string, { ownPatches: SentPatch[] }>();

  constructor(
    public messageService: Message,
    protected noteStatusService: NoteStatus,
    protected angularContextManager: AngularContextManager,
    protected cdr: ChangeDetectorRef
  ) {
    super(messageService);
  }

  protected abstract get currentNoteId(): string | null | undefined;

  abstract changeColWidth(needCommit: boolean, updateResult?: boolean): void;

  @MessageListener(OP.PROGRESS)
  onProgress(data: MessageReceiveDataTypeMap[OP.PROGRESS]) {
    if (data.id === this.paragraph?.id) {
      this.progress = data.progress;
      this.cdr.markForCheck();
    }
  }

  @MessageListener(OP.PARAGRAPH_STATUS)
  onParagraphStatus(data: MessageReceiveDataTypeMap[OP.PARAGRAPH_STATUS]) {
    if (data.id === this.paragraph?.id) {
      this.paragraph.status = data.status;
      this.cdr.markForCheck();
    }
  }

  @MessageListener(OP.NOTE_RUNNING_STATUS)
  noteRunningStatusChange(data: MessageReceiveDataTypeMap[OP.NOTE_RUNNING_STATUS]) {
    this.isEntireNoteRunning = data.status;
    this.cdr.markForCheck();
  }

  @MessageListener(OP.PARAS_INFO)
  updateParaInfos(data: MessageReceiveDataTypeMap[OP.PARAS_INFO]) {
    if (this.paragraph?.id === data.id) {
      this.paragraph.runtimeInfos = data.infos;
      this.cdr.markForCheck();
    }
  }

  @MessageListener(OP.EDITOR_SETTING)
  getEditorSetting(data: MessageReceiveDataTypeMap[OP.EDITOR_SETTING]) {
    if (this.paragraph?.id === data.paragraphId) {
      this.paragraph.config.editorSetting = {
        ...this.paragraph.config.editorSetting,
        ...data.editor
      };
      this.cdr.markForCheck();
    }
  }

  @MessageListener(OP.PARAGRAPH_APPEND_OUTPUT)
  onParagraphAppendOutput(data: MessageReceiveDataTypeMap[OP.PARAGRAPH_APPEND_OUTPUT]) {
    if (this.revisionView || data.noteId !== this.currentNoteId || data.paragraphId !== this.paragraph?.id) {
      return;
    }
    this.initializeOutputState();
    const result = this.outputState.append(data.index, data.data);
    if (result) {
      this.applyStreamingResult(data.index);
    }
  }

  @MessageListener(OP.PARAGRAPH_UPDATE_OUTPUT)
  onParagraphUpdateOutput(data: MessageReceiveDataTypeMap[OP.PARAGRAPH_UPDATE_OUTPUT]) {
    if (this.revisionView || data.noteId !== this.currentNoteId || data.paragraphId !== this.paragraph?.id) {
      return;
    }
    this.initializeOutputState();
    const result = this.outputState.update(data.index, data.type, data.data);
    if (result) {
      this.applyStreamingResult(data.index);
    }
  }

  @MessageEnvelopeListener(OP.PARAGRAPH)
  paragraphData(message: WebSocketMessage<MessageReceiveDataTypeMap, OP.PARAGRAPH>) {
    const oldPara = this.paragraph;
    if (!oldPara || message.data === undefined) {
      return;
    }
    const newPara = message.data.paragraph;
    if (this.revisionView || newPara.id !== oldPara.id) {
      return;
    }
    if (!newPara.results) {
      newPara.results = {};
    }
    const oldRunActive = oldPara.status === ParagraphStatus.PENDING || oldPara.status === ParagraphStatus.RUNNING;
    const newRunActive = newPara.status === ParagraphStatus.PENDING || newPara.status === ParagraphStatus.RUNNING;
    const runChanged =
      newPara.dateStarted != null && oldPara.dateStarted != null && newPara.dateStarted !== oldPara.dateStarted;
    if (newRunActive && (!oldRunActive || runChanged)) {
      this.outputState.reset();
    }
    // Close the stream before publishing the terminal snapshot.
    if (isTerminalParagraphState(newPara.status)) {
      this.outputState.finish(newPara.results?.msg);
    }
    if (this.isUpdateRequired(oldPara, newPara)) {
      this.updateParagraph(
        oldPara,
        newPara,
        () => {
          if (newPara.results && newPara.results.msg) {
            newPara.results.msg.forEach((newResult, idx) => {
              const oldResult =
                oldPara.results && oldPara.results.msg ? oldPara.results.msg[idx] : new ParagraphIResultsMsgItem();
              const newConfig = newPara.config.results ? newPara.config.results[idx] : { graph: new GraphConfig() };
              const oldConfig = oldPara.config.results ? oldPara.config.results[idx] : { graph: new GraphConfig() };
              if (!isEqual(newResult, oldResult) || !isEqual(newConfig, oldConfig)) {
                this.updateParagraphResult(idx, newConfig, newResult);
              }
            });
          }
          this.cdr.markForCheck();
        },
        message.msgId
      );
      this.cdr.markForCheck();
    } else {
      this.consumeParagraphSave(message.msgId, newPara.text);
    }
  }

  abstract updateParagraphResult(
    resultIndex: number,
    config: ParagraphConfigResult,
    result: ParagraphIResultsMsgItem
  ): void;

  @MessageListener(OP.PATCH_PARAGRAPH)
  patchParagraph(data: MessageReceiveDataTypeMap[OP.PATCH_PARAGRAPH]) {
    if (!this.paragraph) {
      throw new Error('paragraph is not defined');
    }
    if (data.paragraphId === this.paragraph.id) {
      const patch = this.diffMatchPatch.patch_fromText(data.patch);
      if (!this.paragraph.text) {
        this.paragraph.text = '';
      }
      // patch_apply never throws: it drops a hunk it cannot place, and fuzzy matching can apply
      // one at the wrong offset while still reporting success. Comparing against the sender's
      // checksums is the only way to tell both apart.
      const startedFromSameText = data.baseChecksum === textChecksum(this.paragraph.text);
      this.paragraph.text = this.diffMatchPatch.patch_apply(patch, this.paragraph.text)[0];
      this.originalText = this.paragraph.text;
      if (startedFromSameText && data.afterChecksum !== textChecksum(this.paragraph.text)) {
        // we no longer hold the text the sender produced, so ask for this paragraph again
        const msgId = this.messageService.getParagraph(this.paragraph.id, data.noteId);
        this.pendingParagraphFetches.set(msgId, { ownPatches: [] });
      }
      this.cdr.markForCheck();
    }
  }

  @MessageListener(OP.ANGULAR_OBJECT_UPDATE)
  angularObjectUpdate(data: AngularObjectUpdate) {
    if (!this.paragraph) {
      throw new Error('paragraph is not defined');
    }
    const noteId = this.currentNoteId;
    const object = data.angularObject;
    const paragraphId = object.paragraphId ?? data.paragraphId ?? null;
    if (
      !noteId ||
      data.noteId !== noteId ||
      (object.noteId != null && object.noteId !== noteId) ||
      (paragraphId !== null && paragraphId !== this.paragraph.id)
    ) {
      return;
    }
    this.angularContextManager.setContextValue(object.name, object.object, this.paragraph.id, false, {
      noteId: object.noteId ?? null,
      paragraphId,
      interpreterGroupId: data.interpreterGroupId
    });
  }

  @MessageListener(OP.ANGULAR_OBJECT_REMOVE)
  angularObjectRemove(data: AngularObjectRemove) {
    if (!this.paragraph) {
      throw new Error('paragraph is not defined');
    }
    const noteId = this.currentNoteId;
    const objectNoteId = data.angularObject ? (data.angularObject.noteId ?? null) : (data.noteId ?? null);
    const paragraphId = data.angularObject?.paragraphId ?? data.paragraphId ?? null;
    if (
      !noteId ||
      (data.noteId != null && data.noteId !== noteId) ||
      (objectNoteId !== null && objectNoteId !== noteId) ||
      (paragraphId !== null && paragraphId !== this.paragraph.id)
    ) {
      return;
    }
    const name = getAngularObjectRemovalName(data);
    if (name !== undefined) {
      this.angularContextManager.unsetContextValue(name, this.paragraph.id, false, {
        noteId: objectNoteId,
        paragraphId,
        interpreterGroupId: data.interpreterGroupId
      });
    }
  }

  private initializeOutputState(): void {
    if (!this.outputState.isInitialized) {
      this.outputState.reset(this.results, isTerminalParagraphState(this.paragraph?.status));
    }
  }

  private applyStreamingResult(index: number): void {
    if (!this.paragraph) {
      return;
    }
    const previousLength = this.results.length;
    const results = this.outputState.snapshot();
    if (!this.paragraph.results) {
      this.paragraph.results = {};
    }
    this.paragraph.results.msg = results;
    this.results = results;
    results.forEach((visibleResult, visibleIndex) => {
      if (visibleIndex === index || visibleIndex >= previousLength) {
        const config = this.paragraph!.config.results?.[visibleIndex] ?? { graph: new GraphConfig() };
        this.updateParagraphResult(visibleIndex, config, visibleResult);
      }
    });
    this.cdr.markForCheck();
  }

  updateParagraph(oldPara: ParagraphItem, newPara: ParagraphItem, updateCallback: () => void, msgId?: string) {
    // 1. can't update on revision view
    if (!this.revisionView) {
      // 2. get status, refreshed
      const statusChanged = newPara.status !== oldPara.status;
      const resultRefreshed =
        newPara.dateFinished !== oldPara.dateFinished ||
        isEmpty(newPara.results) !== isEmpty(oldPara.results) ||
        newPara.status === ParagraphStatus.ERROR ||
        (newPara.status === ParagraphStatus.FINISHED && statusChanged);

      // 3. update texts managed by paragraph
      this.updateAllScopeTexts(oldPara, newPara, msgId);
      // 4. execute callback to update result
      updateCallback();

      // 5. update remaining paragraph objects
      this.updateParagraphObjectWhenUpdated(newPara);

      // 6. handle scroll down by key properly if new paragraph is added
      if (statusChanged || resultRefreshed) {
        // when last paragraph runs, zeppelin automatically appends new paragraph.
        // this broadcast will focus to the newly inserted paragraph
        // TODO(hsuanxyz)
      }
      this.cdr.markForCheck();
    }
  }

  isUpdateRequired(oldPara: ParagraphItem, newPara: ParagraphItem): boolean {
    return (
      newPara.id === oldPara.id &&
      (newPara.dateCreated !== oldPara.dateCreated ||
        newPara.text !== oldPara.text ||
        newPara.dateFinished !== oldPara.dateFinished ||
        (newPara.dateStarted != null && newPara.dateStarted !== oldPara.dateStarted) ||
        newPara.dateUpdated !== oldPara.dateUpdated ||
        newPara.status !== oldPara.status ||
        newPara.jobName !== oldPara.jobName ||
        newPara.title !== oldPara.title ||
        isEmpty(newPara.results) !== isEmpty(oldPara.results) ||
        (isTerminalParagraphState(newPara.status) && !isEqual(newPara.results?.msg, oldPara.results?.msg)) ||
        newPara.errorMessage !== oldPara.errorMessage ||
        !isEqual(newPara.settings, oldPara.settings) ||
        !isEqual(newPara.config, oldPara.config) ||
        !isEqual(newPara.runtimeInfos, oldPara.runtimeInfos))
    );
  }

  /** `checked` marks a commit that carries a base checksum, so the server may reject it. */
  protected trackParagraphSave(msgId: string, checked = false): void {
    this.pendingParagraphSaves.set(msgId, {
      sequence: ++this.paragraphSaveSequence,
      originalText: this.originalText,
      sentText: checked ? undefined : this.dirtyText,
      checked,
      ownPatches: []
    });
  }

  protected recoverSaveBaseline(text: string): boolean {
    // The socket may have dropped after a save reached the server but before its reply.
    // A later save can already be in flight, so check earlier unacknowledged saves too.
    if (text !== this.originalText && text !== this.pendingEdit?.text) {
      const sent = Array.from(this.pendingParagraphSaves.values()).some(
        save => save.originalText === this.originalText && save.sentText === text
      );
      if (!sent) {
        return false;
      }
    }
    this.originalText = text;
    this.pendingEdit = undefined;
    this.pendingParagraphSaves.clear();
    return true;
  }

  protected recordOwnPatch(patches: SentPatch): void {
    for (const pending of [...this.pendingParagraphSaves.values(), ...this.pendingParagraphFetches.values()]) {
      pending.ownPatches.push(patches);
    }
  }

  /** The patches sent after `serverText` reached the server after it, so replaying them gives its current text. */
  private rebaseOnServerText(serverText: string, ownPatches: SentPatch[]): void {
    if (this.paragraph) {
      this.paragraph.text = ownPatches.reduce(
        (text, patches) => this.diffMatchPatch.patch_apply(patches, text)[0],
        serverText
      );
      this.originalText = this.paragraph.text;
      this.dirtyText = undefined;
    }
  }

  private consumeParagraphSave(
    msgId: string | undefined,
    savedText: string
  ): { acknowledged: boolean; hasNewerSave: boolean; rebased: boolean } {
    const pendingSave = msgId === undefined ? undefined : this.pendingParagraphSaves.get(msgId);
    if (
      this.pendingEdit &&
      this.pendingEdit.text === savedText &&
      (this.pendingEdit.msgId === undefined || this.pendingEdit.msgId === msgId)
    ) {
      this.pendingEdit = undefined;
      this.originalText = savedText;
      if (this.dirtyText === savedText) {
        this.dirtyText = undefined;
      }
      if (!pendingSave) {
        return { acknowledged: true, hasNewerSave: false, rebased: false };
      }
    }
    if (pendingSave === undefined) {
      return { acknowledged: false, hasNewerSave: false, rebased: false };
    }
    const hasNewerSave = Array.from(this.pendingParagraphSaves.values()).some(
      ({ sequence }) => sequence > pendingSave.sequence
    );
    // The server answers COMMIT_PARAGRAPH in send order on one socket,
    // so an older save is never acknowledged after a newer one.
    for (const [pendingMsgId, { sequence }] of this.pendingParagraphSaves) {
      if (sequence <= pendingSave.sequence) {
        this.pendingParagraphSaves.delete(pendingMsgId);
      }
    }
    // A checked commit is answered with the text the server held then: the committed text, or its
    // own text when it rejected the commit.
    if (pendingSave.checked) {
      this.rebaseOnServerText(savedText, pendingSave.ownPatches);
    } else if (
      this.originalText === pendingSave.originalText &&
      (!hasNewerSave || pendingSave.sentText === savedText)
    ) {
      // A matching reply confirms the server text even while the editor holds a newer draft.
      // Saves sent before this reply now follow the confirmed text on the same socket.
      this.originalText = savedText;
      for (const save of this.pendingParagraphSaves.values()) {
        if (!save.checked && save.originalText === pendingSave.originalText) {
          save.originalText = savedText;
        }
      }
    }
    return { acknowledged: true, hasNewerSave, rebased: pendingSave.checked };
  }

  updateAllScopeTexts(oldPara: ParagraphItem, newPara: ParagraphItem, msgId?: string) {
    if (!this.paragraph) {
      throw new Error('paragraph is not defined');
    }
    const { acknowledged, hasNewerSave, rebased } = this.consumeParagraphSave(msgId, newPara.text);
    const recovery = this.consumeParagraphFetch(msgId);

    if (recovery !== undefined) {
      this.rebaseOnServerText(newPara.text, recovery.ownPatches);
    } else if (!rebased && oldPara.text !== newPara.text) {
      const hasLocalEdit = this.dirtyText !== undefined && this.dirtyText !== newPara.text;
      const staleSaveAcknowledgement = acknowledged && (hasLocalEdit || hasNewerSave);
      const staleBroadcastOfSavedText = hasLocalEdit && this.originalText === newPara.text;
      if (!staleSaveAcknowledgement && !staleBroadcastOfSavedText) {
        this.paragraph.text = newPara.text;
        this.pendingEdit = undefined;
        this.dirtyText = undefined;
        this.originalText = newPara.text;
      }
    }
    this.cdr.markForCheck();
  }

  /** Reports whether this message answers a recovery request, and the patches sent since then. */
  private consumeParagraphFetch(msgId: string | undefined): { ownPatches: SentPatch[] } | undefined {
    if (msgId === undefined) {
      return undefined;
    }
    const pendingFetch = this.pendingParagraphFetches.get(msgId);
    if (pendingFetch !== undefined) {
      this.pendingParagraphFetches.delete(msgId);
    }
    return pendingFetch;
  }

  updateParagraphObjectWhenUpdated(newPara: ParagraphItem) {
    if (!this.paragraph) {
      throw new Error('paragraph is not defined');
    }
    if (this.paragraph.config.colWidth !== newPara.config.colWidth) {
      this.changeColWidth(false);
    }
    this.paragraph.aborted = newPara.aborted;
    this.paragraph.user = newPara.user;
    this.paragraph.dateUpdated = newPara.dateUpdated;
    this.paragraph.dateCreated = newPara.dateCreated;
    this.paragraph.dateFinished = newPara.dateFinished;
    // Status-only snapshots can omit the start time of the current run.
    if (newPara.dateStarted != null) {
      this.paragraph.dateStarted = newPara.dateStarted;
    }
    this.paragraph.errorMessage = newPara.errorMessage;
    this.paragraph.jobName = newPara.jobName;
    this.paragraph.title = newPara.title;
    this.paragraph.lineNumbers = newPara.lineNumbers;
    this.paragraph.status = newPara.status;
    this.paragraph.fontSize = newPara.fontSize;
    if (newPara.status !== ParagraphStatus.RUNNING) {
      this.paragraph.results = newPara.results;
    }
    this.paragraph.settings = newPara.settings;
    this.paragraph.runtimeInfos = newPara.runtimeInfos;
    this.isParagraphRunning = this.noteStatusService.isParagraphRunning(newPara);
    this.paragraph.config = newPara.config;
    this.initializeDefault(this.paragraph.config, this.paragraph.settings);
    this.setResults(this.paragraph);
    this.cdr.markForCheck();
  }

  setResults(paragraph: ParagraphItem) {
    if (paragraph.results) {
      this.results = paragraph.results.msg || [];
      this.configs = paragraph.config.results || {};
    }
    if (!paragraph.config) {
      paragraph.config = {};
    }
  }

  initializeDefault(config: ParagraphConfig, settings: ParagraphSettings) {
    const forms = settings.forms;

    if (!config.colWidth) {
      config.colWidth = 12;
    }

    if (!config.fontSize) {
      config.fontSize = 9;
    }

    if (config.enabled === undefined) {
      config.enabled = true;
    }

    for (const idx in forms) {
      if (forms[idx]) {
        if (forms[idx].options) {
          if (config.runOnSelectionChange === undefined) {
            config.runOnSelectionChange = true;
          }
        }
      }
    }

    if (!config.results) {
      config.results = {};
    }

    if (!config.editorSetting) {
      config.editorSetting = {};
    } else if (config.editorSetting.editOnDblClick) {
      this.editorSetting.isOutputHidden = config.editorSetting.editOnDblClick;
    }
  }

  runParagraphUsingBackendInterpreter(paragraphText: string) {
    if (!this.paragraph) {
      throw new Error('paragraph is not defined');
    }
    this.messageService.runParagraph(
      this.paragraph.id,
      this.paragraph.title,
      paragraphText,
      this.paragraph.config,
      this.paragraph.settings.params
    );
  }

  cancelParagraph() {
    if (!this.paragraph) {
      throw new Error('paragraph is not defined');
    }
    this.messageService.cancelParagraph(this.paragraph.id);
  }
  protected setParagraphSnapshot(paragraph: ParagraphItem | undefined): void {
    this.paragraph = paragraph;
    const noteId = this.currentNoteId;
    if (paragraph && noteId) {
      this.angularContextManager.registerParagraphBindings(noteId, paragraph.id);
    }
    this.results = [];
    this.configs = {};
    if (paragraph) {
      this.setResults(paragraph);
    }
    const terminal = isTerminalParagraphState(paragraph?.status);
    this.outputState.reset(this.results, terminal);
    this.cdr.markForCheck();
  }
}
