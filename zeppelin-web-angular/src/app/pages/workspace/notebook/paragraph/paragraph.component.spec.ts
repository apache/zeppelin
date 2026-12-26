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

import { ElementRef } from '@angular/core';
import { OP, type ParagraphItem } from '@zeppelin/sdk';
import { NEVER } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import { NotebookParagraphComponent } from './paragraph.component';

vi.mock('../../share/result/result.component', () => ({
  NotebookParagraphResultComponent: class NotebookParagraphResultComponent {}
}));

const createEditor = () => {
  let saveId = 0;
  const service = {
    receive: () => NEVER,
    receiveEnvelope: () => NEVER,
    runParagraph: vi.fn(),
    commitParagraph: vi.fn(() => `save-${++saveId}`)
  };
  const editor = new NotebookParagraphComponent(
    ...([
      service,
      new ElementRef(document.createElement('div')),
      {},
      {},
      {},
      { isParagraphRunning: () => false },
      { markForCheck: vi.fn() },
      {}
    ] as unknown as ConstructorParameters<typeof NotebookParagraphComponent>)
  );
  editor.note = { id: 'note' } as typeof editor.note;
  editor.paragraph = {
    id: 'A',
    text: 'old',
    config: { editorSetting: {} },
    settings: { params: {}, forms: {} },
    results: {}
  } as ParagraphItem;
  editor.originalText = 'old';
  editor.textChanged('edited');
  return { editor, service };
};

describe('paragraph edit confirmation', () => {
  for (const action of ['runParagraph', 'saveParagraph'] as const) {
    it(`keeps an unconfirmed ${action} edit across reconnect without repeating the run`, () => {
      const { editor, service } = createEditor();
      editor[action]();
      editor.saveParagraph();
      expect(editor.originalText).toBe('old');
      expect(editor.dirtyText).toBe('edited');
      expect(service.commitParagraph).toHaveBeenCalledTimes(action === 'saveParagraph' ? 1 : 0);
      const snapshot = { ...editor.paragraph, text: 'old' };
      expect(editor.recoverEdit(snapshot).text).toBe('edited');
      expect(service.commitParagraph).toHaveBeenCalledTimes(action === 'saveParagraph' ? 2 : 1);
      expect(service.runParagraph).toHaveBeenCalledTimes(action === 'runParagraph' ? 1 : 0);
    });

    it(`recovers a newer draft when the ${action} reply was lost`, () => {
      const { editor, service } = createEditor();
      editor[action]();
      editor.textChanged('newer draft');
      const snapshot = { ...editor.paragraph, text: 'edited' };

      expect(editor.recoverEdit(snapshot).text).toBe('newer draft');
      expect(editor.originalText).toBe('edited');
      expect(editor.dirtyText).toBe('newer draft');
      expect(service.commitParagraph).toHaveBeenLastCalledWith(
        'A',
        undefined,
        'newer draft',
        expect.anything(),
        {},
        'note',
        undefined
      );
      expect(service.runParagraph).toHaveBeenCalledTimes(action === 'runParagraph' ? 1 : 0);
    });

    it(`accepts a matching ${action} response even without a change in paragraph fields`, () => {
      const { editor } = createEditor();
      editor[action]();
      editor.paragraphData({
        op: OP.PARAGRAPH,
        data: { paragraph: { ...editor.paragraph } },
        msgId: action === 'saveParagraph' ? 'save-1' : undefined
      });
      expect(editor.originalText).toBe('edited');
      expect(editor.dirtyText).toBeUndefined();
    });

    it(`preserves a newer edit when a ${action} response arrives`, () => {
      const { editor } = createEditor();
      editor[action]();
      editor.textChanged('');
      editor.paragraphData({
        op: OP.PARAGRAPH,
        data: { paragraph: { ...editor.paragraph, text: 'edited' } },
        msgId: action === 'saveParagraph' ? 'save-1' : undefined
      });
      expect(editor.originalText).toBe('edited');
      expect(editor.paragraph.text).toBe('');
      expect(editor.dirtyText).toBe('');
    });
  }

  const sendTwoEdits = (latest = 'latest', first: 'runParagraph' | 'saveParagraph' = 'saveParagraph') => {
    const { editor, service } = createEditor();
    editor[first]();
    editor.textChanged(latest);
    editor.saveParagraph();
    const firstReply = {
      op: OP.PARAGRAPH as const,
      data: { paragraph: { ...editor.paragraph, text: 'edited' } },
      msgId: first === 'saveParagraph' ? 'save-1' : undefined
    };
    return { editor, service, firstReply };
  };

  for (const first of ['runParagraph', 'saveParagraph'] as const) {
    it.each([
      ['lost', 'latest'],
      ['lost', ''],
      ['lost', 'old'],
      ['received', 'latest']
    ])(`recovers the next save when the ${first} reply is %s and the draft is %j`, (reply, latest) => {
      const { editor, service, firstReply } = sendTwoEdits(latest, first);
      if (reply === 'received') {
        editor.paragraphData(firstReply);
      }
      const saves = first === 'runParagraph' ? 1 : 2;
      expect(editor.paragraph.text).toBe(latest);
      expect(editor.dirtyText).toBe(latest);
      editor.saveParagraph();
      expect(service.commitParagraph).toHaveBeenCalledTimes(saves);

      expect(editor.recoverEdit(firstReply.data.paragraph).text).toBe(latest);
      expect(editor.originalText).toBe('edited');
      expect(service.commitParagraph).toHaveBeenCalledTimes(saves + 1);
      expect(service.commitParagraph).toHaveBeenLastCalledWith(
        'A',
        undefined,
        latest,
        expect.anything(),
        {},
        'note',
        undefined
      );
      expect(service.runParagraph).toHaveBeenCalledTimes(first === 'runParagraph' ? 1 : 0);
      const saved = { op: OP.PARAGRAPH as const, data: { paragraph: { ...editor.paragraph } } };
      editor.paragraphData(saved);
      expect(editor.dirtyText).toBe(latest);
      editor.paragraphData({ ...saved, msgId: `save-${saves + 1}` });
      expect(editor.originalText).toBe(latest);
      expect(editor.dirtyText).toBeUndefined();
    });

    it(`recognizes an outstanding intermediate save after confirming ${first}`, () => {
      const { editor, service, firstReply } = sendTwoEdits('latest', first);
      editor.textChanged('');
      editor.saveParagraph();
      editor.paragraphData(firstReply);
      expect(editor.originalText).toBe('edited');

      expect(editor.recoverEdit({ ...editor.paragraph, text: 'latest' }).text).toBe('');
      expect(service.commitParagraph).toHaveBeenCalledTimes(first === 'runParagraph' ? 3 : 4);
      expect(service.runParagraph).toHaveBeenCalledTimes(first === 'runParagraph' ? 1 : 0);
    });

    it.each(['old', 'remote'])(`does not retry over "%s" after confirming ${first}`, text => {
      const { editor, service, firstReply } = sendTwoEdits('latest', first);
      editor.paragraphData(firstReply);
      const snapshot = { ...editor.paragraph, text };

      expect(editor.recoverEdit(snapshot)).toBe(snapshot);
      expect(service.commitParagraph).toHaveBeenCalledTimes(first === 'runParagraph' ? 1 : 2);
      expect(service.runParagraph).toHaveBeenCalledTimes(first === 'runParagraph' ? 1 : 0);
    });
  }

  it('retries only the latest text if neither the Run nor the save reached the server', () => {
    const { editor, service } = sendTwoEdits('latest', 'runParagraph');
    const snapshot = { ...editor.paragraph, text: 'old' };

    expect(editor.recoverEdit(snapshot).text).toBe('latest');
    expect(service.commitParagraph).toHaveBeenCalledTimes(2);
    expect(service.runParagraph).toHaveBeenCalledOnce();
  });

  it('recognizes an intermediate Run after a late acknowledgement of an earlier save', () => {
    const { editor, service } = createEditor();
    editor.saveParagraph();
    editor.textChanged('run text');
    editor.runParagraph();
    editor.textChanged('latest');
    editor.saveParagraph();
    editor.paragraphData({
      op: OP.PARAGRAPH,
      data: { paragraph: { ...editor.paragraph, text: 'edited' } },
      msgId: 'save-1'
    });

    expect(editor.recoverEdit({ ...editor.paragraph, text: 'run text' }).text).toBe('latest');
    expect(service.commitParagraph).toHaveBeenCalledTimes(3);
    expect(service.runParagraph).toHaveBeenCalledOnce();
  });

  it.each(['remote', 'latest'])('does not retry a save after Run when the server holds %j', text => {
    const { editor, service } = sendTwoEdits('latest', 'runParagraph');
    const snapshot = { ...editor.paragraph, text };

    expect(editor.recoverEdit(snapshot)).toBe(snapshot);
    expect(service.commitParagraph).toHaveBeenCalledOnce();
    expect(service.runParagraph).toHaveBeenCalledOnce();
  });

  it('forgets an unacknowledged Run once a later save is confirmed', () => {
    const { editor, service, firstReply } = sendTwoEdits('latest', 'runParagraph');
    editor.paragraphData({ op: OP.PARAGRAPH, data: { paragraph: { ...editor.paragraph } }, msgId: 'save-1' });
    editor.textChanged('newer draft');

    const reverted = firstReply.data.paragraph;
    expect(editor.recoverEdit(reverted)).toBe(reverted);
    expect(service.commitParagraph).toHaveBeenCalledOnce();
    expect(service.runParagraph).toHaveBeenCalledOnce();
  });

  it('does not retry a newer draft over an unrelated server change', () => {
    const { editor, service } = createEditor();
    editor.saveParagraph();
    editor.textChanged('newer draft');
    const snapshot = { ...editor.paragraph, text: 'remote' };

    expect(editor.recoverEdit(snapshot)).toBe(snapshot);
    expect(service.commitParagraph).toHaveBeenCalledTimes(1);
  });

  it('does not replay a save over changed server text or a successful commit with a lost reply', () => {
    const { editor, service } = createEditor();
    editor.saveParagraph();
    for (const text of ['remote', 'edited']) {
      const snapshot = { ...editor.paragraph, text };
      expect(editor.recoverEdit(snapshot)).toBe(snapshot);
    }
    expect(service.commitParagraph).toHaveBeenCalledTimes(1);
  });
});
