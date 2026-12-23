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
import { DatasetType, Message, OP, ParagraphItem, ParagraphState, textChecksum } from '@zeppelin/sdk';
import { EMPTY } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { AngularContextManager } from './angular-context-manager';
import { ParagraphBase } from './paragraph-base';

class TestParagraph extends ParagraphBase {
  changeColWidth = vi.fn();
  updateParagraphResult = vi.fn();
  protected currentNoteId = 'note';

  hydrate(snapshot: ParagraphItem) {
    this.setParagraphSnapshot(snapshot);
  }

  constructor(paragraph: ParagraphItem) {
    super(
      { receive: () => EMPTY, receiveEnvelope: () => EMPTY } as unknown as Message,
      { isParagraphRunning: item => item.status === 'RUNNING', isEntireNoteRunning: () => false },
      { registerParagraphBindings: vi.fn() } as unknown as AngularContextManager,
      { markForCheck: vi.fn() } as unknown as ChangeDetectorRef
    );
    this.paragraph = paragraph;
  }
}

const paragraph = (
  id: string,
  status: ParagraphState = 'RUNNING',
  dateStarted = '2026-01-01T00:00:00Z'
): ParagraphItem => ({
  id,
  status,
  dateStarted,
  text: '',
  user: 'anonymous',
  dateUpdated: '',
  dateCreated: '',
  config: {},
  settings: { params: {}, forms: {} },
  apps: [],
  progress: 0,
  progressUpdateIntervalMs: 500,
  jobName: '',
  aborted: false,
  lineNumbers: false,
  fontSize: 9
});

const beginOutput = (component: TestParagraph) =>
  component.onParagraphUpdateOutput({
    noteId: 'note',
    paragraphId: 'A',
    index: 0,
    type: DatasetType.TEXT,
    data: 'first\n'
  });

const appendOutput = (component: TestParagraph) =>
  component.onParagraphAppendOutput({ noteId: 'note', paragraphId: 'A', index: 0, data: 'second\n' });

describe('ParagraphBase streaming state isolation', () => {
  it.each(['append', 'update'])('ignores %s from another note with the same paragraph ID', kind => {
    const component = new TestParagraph(paragraph('A'));
    beginOutput(component);
    if (kind === 'append') {
      component.onParagraphAppendOutput({ noteId: 'other-note', paragraphId: 'A', index: 0, data: 'foreign' });
    } else {
      component.onParagraphUpdateOutput({
        noteId: 'other-note',
        paragraphId: 'A',
        index: 0,
        type: DatasetType.HTML,
        data: 'foreign'
      });
    }
    expect(component.results).toEqual([{ type: DatasetType.TEXT, data: 'first\n' }]);
    component.ngOnDestroy();
  });

  it.each(['FINISHED', 'ERROR', 'ABORT', 'RUNNING', 'PENDING'] as const)(
    'keeps accumulating output when another paragraph becomes %s',
    status => {
      const component = new TestParagraph(paragraph('A'));
      beginOutput(component);

      component.paragraphData({
        op: OP.PARAGRAPH,
        data: { paragraph: paragraph('B', status, '2026-01-01T00:00:01Z') }
      });
      appendOutput(component);

      expect(component.results).toEqual([{ type: DatasetType.TEXT, data: 'first\nsecond\n' }]);
      expect(component.paragraph?.id).toBe('A');
      component.ngOnDestroy();
    }
  );

  it('ignores late output after its own terminal snapshot', () => {
    const component = new TestParagraph(paragraph('A'));
    beginOutput(component);
    const finished = { ...paragraph('A', 'FINISHED'), results: { msg: [{ type: DatasetType.TEXT, data: 'final\n' }] } };

    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: finished } });
    appendOutput(component);

    expect(component.results).toEqual([{ type: DatasetType.TEXT, data: 'final\n' }]);
    component.ngOnDestroy();
  });

  it('accepts fresh output when its own paragraph starts a new run', () => {
    const component = new TestParagraph(paragraph('A'));
    beginOutput(component);
    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: paragraph('A', 'FINISHED') } });
    component.paragraphData({
      op: OP.PARAGRAPH,
      data: { paragraph: paragraph('A', 'RUNNING', '2026-01-01T00:00:01Z') }
    });

    beginOutput(component);
    appendOutput(component);

    expect(component.results).toEqual([{ type: DatasetType.TEXT, data: 'first\nsecond\n' }]);
    component.ngOnDestroy();
  });
});

describe('ParagraphBase streaming boundaries', () => {
  it('keeps a revision isolated from live edits and run state but accepts its editor settings', () => {
    const component = new TestParagraph({ ...paragraph('A', 'FINISHED'), text: 'saved' });
    const patch = {
      noteId: 'note',
      paragraphId: 'A',
      patch: component.diffMatchPatch.patch_make('saved', 'edited').toString(),
      baseChecksum: textChecksum('saved'),
      afterChecksum: textChecksum('edited')
    };
    const broadcast = () => {
      component.patchParagraph(patch);
      component.onProgress({ id: 'A', progress: 65 });
      component.onParagraphStatus({ op: OP.PARAGRAPH_STATUS, data: { noteId: 'note', id: 'A', status: 'RUNNING' } });
      component.noteRunningStatusChange({ status: true });
      component.updateParaInfos({ id: 'A', infos: {} });
    };

    component.revisionView = true;
    broadcast();
    component.getEditorSetting({
      paragraphId: 'A',
      editor: { language: 'markdown', completionSupport: false, editOnDblClick: false }
    });

    expect(component.paragraph?.text).toBe('saved');
    expect(component.paragraph?.status).toBe('FINISHED');
    expect(component.progress).toBe(0);
    expect(component.isEntireNoteRunning).toBe(false);
    expect(component.paragraph?.runtimeInfos).toBeUndefined();
    expect(component.paragraph?.config.editorSetting?.language).toBe('markdown');

    component.revisionView = false;
    broadcast();
    expect(component.paragraph?.text).toBe('edited');
    expect(component.paragraph?.status).toBe('RUNNING');
    expect(component.progress).toBe(65);
    expect(component.isEntireNoteRunning).toBe(true);
    expect(component.paragraph?.runtimeInfos).toEqual({});
    component.ngOnDestroy();
  });

  it('preserves a saved revision during live output and lifecycle messages', () => {
    const component = new TestParagraph(paragraph('A', 'FINISHED'));
    const saved = [{ type: DatasetType.TEXT, data: 'saved revision' }];
    component.paragraph!.results = { msg: saved };
    component.results = saved;
    component.revisionView = true;

    component.paragraphData({
      op: OP.PARAGRAPH,
      data: { paragraph: paragraph('A', 'RUNNING', '2026-01-01T00:00:01Z') }
    });
    beginOutput(component);
    appendOutput(component);
    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: paragraph('A') } });

    expect(component.results).toEqual(saved);
    expect(component.paragraph?.status).toBe('FINISHED');
    component.revisionView = false;
    beginOutput(component);
    expect(component.results).toEqual(saved);
    component.ngOnDestroy();
  });

  it('does not refresh an unchanged paragraph for an omitted run timestamp', () => {
    const component = new TestParagraph(paragraph('A'));
    const update = vi.spyOn(component, 'updateParagraph');
    const statusOnly = paragraph('A');
    delete statusOnly.dateStarted;

    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: statusOnly } });
    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: statusOnly } });

    expect(update).not.toHaveBeenCalled();
    expect(component.paragraph?.dateStarted).toBe('2026-01-01T00:00:00Z');
    component.paragraphData({
      op: OP.PARAGRAPH,
      data: { paragraph: paragraph('A', 'RUNNING', '2026-01-01T00:00:01Z') }
    });
    expect(update).toHaveBeenCalledOnce();
    expect(component.paragraph?.dateStarted).toBe('2026-01-01T00:00:01Z');
    component.ngOnDestroy();
  });

  it.each(['ERROR', 'ABORT'] as const)('only applies %s to the latest pending run in the current note', outcome => {
    const component = new TestParagraph(paragraph('A'));
    const status = (msgId: string, state: ParagraphState, noteId = 'note') =>
      component.onParagraphStatus({ op: OP.PARAGRAPH_STATUS, msgId, data: { noteId, id: 'A', status: state } });

    status('first', 'PENDING');
    status('second', 'PENDING');
    status('first', outcome);
    status('second', outcome, 'other');
    expect(component.paragraph?.status).toBe('PENDING');

    status('second', outcome);
    expect(component.paragraph?.status).toBe(outcome);
    component.ngOnDestroy();
  });

  it('keeps the current text when a reply targets a cloned paragraph in another note', () => {
    const component = new TestParagraph({ ...paragraph('A', 'READY'), text: 'current note' });
    component.paragraphData({
      op: OP.PARAGRAPH,
      data: { noteId: 'other', paragraph: { ...paragraph('A', 'READY'), text: 'other note' } }
    });
    expect(component.paragraph?.text).toBe('current note');

    component.paragraphData({
      op: OP.PARAGRAPH,
      data: { noteId: 'note', paragraph: { ...paragraph('A', 'READY'), text: 'saved here' } }
    });
    expect(component.paragraph?.text).toBe('saved here');
    component.ngOnDestroy();
  });

  it('publishes the final result when terminal status arrives before its snapshot', () => {
    const component = new TestParagraph(paragraph('A'));
    beginOutput(component);
    component.onParagraphStatus({ op: OP.PARAGRAPH_STATUS, data: { id: 'A', status: 'FINISHED' } });
    const finished = paragraph('A', 'FINISHED');
    delete finished.dateStarted;
    finished.results = { msg: [{ type: DatasetType.TEXT, data: 'first\nfinal\n' }] };

    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: finished } });

    expect(component.results).toEqual([{ type: DatasetType.TEXT, data: 'first\nfinal\n' }]);
    expect(component.updateParagraphResult).toHaveBeenCalledWith(0, expect.anything(), {
      type: DatasetType.TEXT,
      data: 'first\nfinal\n'
    });
    component.ngOnDestroy();
  });

  it('preserves streamed types across a status snapshot without a run timestamp', () => {
    const component = new TestParagraph(paragraph('A', 'PENDING'));
    beginOutput(component);
    const running = paragraph('A');
    delete running.dateStarted;
    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: running } });
    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: paragraph('A') } });
    appendOutput(component);

    expect(component.results).toEqual([{ type: DatasetType.TEXT, data: 'first\nsecond\n' }]);
    expect(component.paragraph?.dateStarted).toBe('2026-01-01T00:00:00Z');
    component.ngOnDestroy();
  });

  it('preserves streaming output across ordinary RUNNING and unrelated paragraph snapshots', () => {
    const component = new TestParagraph(paragraph('A'));
    beginOutput(component);
    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: paragraph('A') } });
    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: paragraph('B') } });
    appendOutput(component);
    expect(component.results).toEqual([{ type: DatasetType.TEXT, data: 'first\nsecond\n' }]);
    component.ngOnDestroy();
  });

  it('buffers sparse result slots without rendering holes or changing server indexes', () => {
    const component = new TestParagraph(paragraph('A'));
    component.onParagraphAppendOutput({ noteId: 'note', paragraphId: 'A', index: 2, data: ' tail' });
    component.setResults(component.paragraph!);
    component.onParagraphUpdateOutput({
      noteId: 'note',
      paragraphId: 'A',
      index: 2,
      type: DatasetType.TEXT,
      data: 'third'
    });
    expect(component.results).toEqual([]);
    expect(component.updateParagraphResult).not.toHaveBeenCalled();
    component.setResults(component.paragraph!);
    beginOutput(component);
    expect(component.results).toEqual([{ type: DatasetType.TEXT, data: 'first\n' }]);
    component.onParagraphUpdateOutput({
      noteId: 'note',
      paragraphId: 'A',
      index: 1,
      type: DatasetType.TABLE,
      data: 'second'
    });
    expect(component.results).toEqual([
      { type: DatasetType.TEXT, data: 'first\n' },
      { type: DatasetType.TABLE, data: 'second' },
      { type: DatasetType.TEXT, data: 'third' }
    ]);
    expect(component.updateParagraphResult).toHaveBeenCalledWith(2, expect.anything(), {
      type: DatasetType.TEXT,
      data: 'third'
    });
    component.onParagraphAppendOutput({ noteId: 'note', paragraphId: 'A', index: 2, data: ' end' });
    expect(component.results[2].data).toBe('third end');
    component.ngOnDestroy();
  });
});

class SaveTestParagraph extends ParagraphBase {
  protected currentNoteId = 'note';

  changeColWidth(): void {}
  updateParagraphResult(): void {}

  trackSave(msgId: string, checked?: boolean): void {
    this.trackParagraphSave(msgId, checked);
  }

  /** Types `text` in collaborative mode, which sends it to the server as a patch right away. */
  type(text: string): void {
    this.recordOwnPatch(this.diffMatchPatch.patch_make(this.originalText!, text));
    this.paragraph!.text = text;
    this.originalText = text;
    this.dirtyText = text;
  }
}

const saveTestParagraphs: SaveTestParagraph[] = [];

afterEach(() => {
  for (const paragraph of saveTestParagraphs.splice(0)) {
    paragraph.ngOnDestroy();
  }
});

const createSaveTestParagraph = (text: string, dirtyText?: string): SaveTestParagraph => {
  const paragraph = new SaveTestParagraph(
    { receive: () => EMPTY, receiveEnvelope: () => EMPTY } as unknown as Message,
    { isParagraphRunning: () => false, isEntireNoteRunning: () => false },
    {
      registerParagraphBindings: vi.fn(),
      setContextValue: vi.fn(),
      unsetContextValue: vi.fn(),
      contextChanged: () => EMPTY,
      runParagraphAction: () => EMPTY
    } as unknown as AngularContextManager,
    { markForCheck: vi.fn() } as unknown as ChangeDetectorRef
  );
  paragraph.paragraph = { text } as ParagraphItem;
  paragraph.originalText = 'previous save';
  paragraph.dirtyText = dirtyText;
  saveTestParagraphs.push(paragraph);
  return paragraph;
};

describe('ParagraphBase recovery responses', () => {
  const createRecoveryParagraph = (serverText: string) => {
    const getParagraph = vi.fn(() => 'fetch-1');
    const paragraph = new SaveTestParagraph(
      { receive: () => EMPTY, receiveEnvelope: () => EMPTY, getParagraph } as unknown as Message,
      { isParagraphRunning: () => false, isEntireNoteRunning: () => false },
      {
        setContextValue: vi.fn(),
        unsetContextValue: vi.fn(),
        contextChanged: () => EMPTY,
        runParagraphAction: () => EMPTY
      } as unknown as AngularContextManager,
      { markForCheck: vi.fn() } as unknown as ChangeDetectorRef
    );
    paragraph.paragraph = { id: 'A', text: serverText } as ParagraphItem;
    paragraph.originalText = serverText;
    saveTestParagraphs.push(paragraph);
    return { paragraph, getParagraph };
  };

  // A patch that cannot be reproduced locally makes the client ask for the paragraph again. The
  // answer carries text the client has not seen, so an edit typed meanwhile is not in it.
  const divergeAndRequestRecovery = (paragraph: SaveTestParagraph) => {
    const patch = paragraph.diffMatchPatch.patch_make('server text', 'sender text').toString();
    paragraph.patchParagraph({
      paragraphId: 'A',
      noteId: 'note',
      patch,
      baseChecksum: textChecksum('server text'),
      // a checksum the local apply cannot produce, which is what marks the text as diverged
      afterChecksum: textChecksum('text nobody holds')
    });
  };

  it('asks for the paragraph again when a patch does not reproduce the sender text', () => {
    const { paragraph, getParagraph } = createRecoveryParagraph('server text');

    divergeAndRequestRecovery(paragraph);

    expect(getParagraph).toHaveBeenCalledWith('A', 'note');
  });

  it('keeps an edit made while the recovery request was in flight', () => {
    const { paragraph } = createRecoveryParagraph('server text');
    divergeAndRequestRecovery(paragraph);
    paragraph.type(`${paragraph.paragraph!.text}!`);

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'recovered text' } as ParagraphItem, 'fetch-1');

    // the server applied the same patch after answering, so both now hold this text
    expect(paragraph.paragraph?.text).toBe('recovered text!');
    expect(paragraph.originalText).toBe('recovered text!');
    expect(paragraph.dirtyText).toBeUndefined();
  });

  it('clears the local edit when the recovery answer already contains it', () => {
    const { paragraph } = createRecoveryParagraph('server text');
    divergeAndRequestRecovery(paragraph);
    const diverged = paragraph.paragraph!.text;

    paragraph.updateAllScopeTexts(
      { text: diverged } as ParagraphItem,
      { text: 'recovered text' } as ParagraphItem,
      'fetch-1'
    );

    expect(paragraph.dirtyText).toBeUndefined();
  });

  it('does not treat an unrelated broadcast as a recovery answer', () => {
    const { paragraph } = createRecoveryParagraph('server text');
    divergeAndRequestRecovery(paragraph);
    const diverged = paragraph.paragraph!.text;
    paragraph.dirtyText = 'local edit';

    paragraph.updateAllScopeTexts({ text: diverged } as ParagraphItem, { text: 'someone else text' } as ParagraphItem);

    // without a matching msgId this is an ordinary remote edit, which keeps the existing behaviour
    expect(paragraph.dirtyText).toBeUndefined();
  });
});

describe('ParagraphBase save responses', () => {
  it.each(['latest edit', ''])('preserves an unsaved edit %j when a broadcast carries the saved text', dirtyText => {
    const paragraph = createSaveTestParagraph(dirtyText, dirtyText);

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'previous save' } as ParagraphItem);

    expect(paragraph.paragraph?.text).toBe(dirtyText);
    expect(paragraph.dirtyText).toBe(dirtyText);
    expect(paragraph.originalText).toBe('previous save');
  });

  it('accepts a remote edit when there is no unsaved local edit', () => {
    const paragraph = createSaveTestParagraph('previous save');

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'remote edit' } as ParagraphItem);

    expect(paragraph.paragraph?.text).toBe('remote edit');
    expect(paragraph.originalText).toBe('remote edit');
    expect(paragraph.dirtyText).toBeUndefined();
  });

  it('keeps the latest edit when a delayed save acknowledgement arrives after the baseline advanced', () => {
    const paragraph = createSaveTestParagraph('committed edit', 'committed edit');
    paragraph.trackSave('save-a');
    paragraph.originalText = 'committed edit';
    paragraph.dirtyText = undefined;
    paragraph.paragraph!.text = 'latest edit';
    paragraph.dirtyText = 'latest edit';

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'committed edit' } as ParagraphItem, 'save-a');

    expect(paragraph.paragraph?.text).toBe('latest edit');
    expect(paragraph.dirtyText).toBe('latest edit');
    expect(paragraph.originalText).toBe('committed edit');
  });

  it('keeps an unsaved edit when a commit acknowledgement arrives without an advanced baseline', () => {
    const paragraph = createSaveTestParagraph('latest edit', 'latest edit');
    paragraph.trackSave('save-a');

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'committed edit' } as ParagraphItem, 'save-a');

    expect(paragraph.paragraph?.text).toBe('latest edit');
    expect(paragraph.dirtyText).toBe('latest edit');
    expect(paragraph.originalText).toBe('committed edit');
  });

  it.each(['latest edit', 'committed edit'])(
    'keeps a later edit when a broadcast repeats a save acknowledged while the editor showed %j',
    acknowledgedEditorText => {
      const paragraph = createSaveTestParagraph(acknowledgedEditorText, acknowledgedEditorText);
      paragraph.trackSave('save-a');

      paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'committed edit' } as ParagraphItem, 'save-a');
      paragraph.paragraph!.text = 'latest edit';
      paragraph.dirtyText = 'latest edit';
      paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'committed edit' } as ParagraphItem);

      expect(paragraph.paragraph?.text).toBe('latest edit');
      expect(paragraph.dirtyText).toBe('latest edit');
      expect(paragraph.originalText).toBe('committed edit');
    }
  );

  it('does not rewind a baseline that moved after the acknowledged save was sent', () => {
    const paragraph = createSaveTestParagraph('patched edit', 'patched edit');
    paragraph.trackSave('save-a');
    paragraph.originalText = 'patched edit';

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'committed edit' } as ParagraphItem, 'save-a');

    expect(paragraph.paragraph?.text).toBe('patched edit');
    expect(paragraph.originalText).toBe('patched edit');
  });

  it.each([
    ['an acknowledgement', 'save-a'],
    ['a broadcast without msgId', undefined]
  ])('keeps collaborative patches when %s arrives with a stale local edit', (_case, msgId) => {
    const paragraph = createSaveTestParagraph('patched edit', 'stale edit');
    paragraph.trackSave('save-a');
    paragraph.originalText = 'committed edit';

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'committed edit' } as ParagraphItem, msgId);

    expect(paragraph.paragraph?.text).toBe('patched edit');
  });

  it('applies the server text when a remote edit lands between a save and its acknowledgement', () => {
    const paragraph = createSaveTestParagraph('local save');
    paragraph.trackSave('save-a');
    paragraph.originalText = 'local save';

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'remote edit' } as ParagraphItem);
    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'local save' } as ParagraphItem, 'save-a');

    expect(paragraph.paragraph?.text).toBe('local save');
    expect(paragraph.originalText).toBe('local save');
  });

  it('clears the local edit once its acknowledgement arrives', () => {
    const paragraph = createSaveTestParagraph('saved edit');
    paragraph.originalText = 'saved edit';
    paragraph.dirtyText = 'dirty edit';
    paragraph.trackSave('save-a');

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'dirty edit' } as ParagraphItem, 'save-a');

    expect(paragraph.paragraph?.text).toBe('dirty edit');
    expect(paragraph.originalText).toBe('dirty edit');
    expect(paragraph.dirtyText).toBeUndefined();
  });

  it('consumes a tracked save when its acknowledgement does not change the paragraph', () => {
    const component = createSaveTestParagraph('saved edit');
    component.paragraph = { ...paragraph('A', 'FINISHED'), text: 'saved edit' };
    component.trackSave('save-a');

    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: { ...component.paragraph } }, msgId: 'save-a' });
    expect(component.originalText).toBe('saved edit');

    component.originalText = 'previous save';
    component.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: { ...component.paragraph } }, msgId: 'save-a' });
    expect(component.originalText).toBe('previous save');
  });

  it.each([
    ['its own save acknowledgement', 'save-a', 'latest edit'],
    ['a broadcast without msgId', undefined, 'committed edit']
  ])('reads the msgId from the envelope when paragraphData delivers %s', (_case, msgId, expectedText) => {
    const component = createSaveTestParagraph('latest edit', 'latest edit');
    component.paragraph = { ...paragraph('A', 'FINISHED'), text: 'latest edit' };
    component.trackSave('save-a');

    component.paragraphData({
      op: OP.PARAGRAPH,
      data: { paragraph: { ...component.paragraph, text: 'committed edit' } },
      msgId
    });

    expect(component.paragraph.text).toBe(expectedText);
  });

  it('accepts a remote edit that is not an acknowledgement of the last local save', () => {
    const paragraph = createSaveTestParagraph('local edit', 'local edit');

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'remote edit' } as ParagraphItem);

    expect(paragraph.paragraph?.text).toBe('remote edit');
    expect(paragraph.originalText).toBe('remote edit');
    expect(paragraph.dirtyText).toBeUndefined();
  });

  it('ignores an older acknowledgement after a newer save has been sent', () => {
    const paragraph = createSaveTestParagraph('latest save');
    paragraph.originalText = 'latest save';
    paragraph.trackSave('save-a');
    paragraph.trackSave('save-b');

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'earlier save' } as ParagraphItem, 'save-a');

    expect(paragraph.paragraph?.text).toBe('latest save');
    expect(paragraph.originalText).toBe('latest save');
    expect(paragraph.dirtyText).toBeUndefined();
  });

  it('does not advance the saved baseline for an older acknowledgement while editing', () => {
    const paragraph = createSaveTestParagraph('latest edit', 'latest edit');
    paragraph.trackSave('save-a');
    paragraph.trackSave('save-b');

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'earlier save' } as ParagraphItem, 'save-a');

    expect(paragraph.paragraph?.text).toBe('latest edit');
    expect(paragraph.dirtyText).toBe('latest edit');
    expect(paragraph.originalText).toBe('previous save');
  });
});

describe('ParagraphBase rejected commits', () => {
  // In collaborative mode a commit carries the checksum of the text it was based on, and the
  // server answers a stale one with its own text instead of storing the commit.
  const commitInCollaborativeMode = (text: string) => {
    const paragraph = createSaveTestParagraph(text, text);
    paragraph.originalText = text;
    paragraph.trackSave('save-a', true);
    return paragraph;
  };

  it('takes the server text when a commit is rejected', () => {
    const paragraph = commitInCollaborativeMode('select a');

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'select a!' } as ParagraphItem, 'save-a');

    expect(paragraph.paragraph?.text).toBe('select a!');
    expect(paragraph.originalText).toBe('select a!');
    expect(paragraph.dirtyText).toBeUndefined();
  });

  it('keeps an edit typed while the rejected commit was waiting', () => {
    const paragraph = commitInCollaborativeMode('select a');
    paragraph.type('select a, b');

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'select a -- B' } as ParagraphItem, 'save-a');

    // the server applied the same patch after answering, so both now hold this text
    expect(paragraph.paragraph?.text).toBe('select a, b -- B');
    expect(paragraph.originalText).toBe('select a, b -- B');
    expect(paragraph.dirtyText).toBeUndefined();
  });

  it('replays each sent patch in order, as the server applies them', () => {
    const paragraph = commitInCollaborativeMode('a');
    paragraph.type('ab');
    paragraph.type('abc');

    // the server text has diverged, so applying both patches as one list lands them wrongly
    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: '' } as ParagraphItem, 'save-a');

    expect(paragraph.paragraph?.text).toBe('bc');
  });

  it('does not apply a remote edit twice when it arrives before the rejection', () => {
    const paragraph = commitInCollaborativeMode('select a');
    paragraph.paragraph!.id = 'A';
    // the server stored this edit before the commit, so the rejection already carries it
    paragraph.patchParagraph({
      paragraphId: 'A',
      noteId: 'note',
      patch: paragraph.diffMatchPatch.patch_make('select a!', 'select a! -- B').toString(),
      baseChecksum: textChecksum('select a!'),
      afterChecksum: textChecksum('select a! -- B')
    });

    paragraph.updateAllScopeTexts(paragraph.paragraph!, { text: 'select a! -- B' } as ParagraphItem, 'save-a');

    expect(paragraph.paragraph?.text).toBe('select a! -- B');
    expect(paragraph.originalText).toBe('select a! -- B');
  });
});
