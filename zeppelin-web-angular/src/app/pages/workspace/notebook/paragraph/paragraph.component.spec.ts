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

import { ChangeDetectorRef, ElementRef, SimpleChange } from '@angular/core';
import { editor as MonacoEditor, KeyCode } from 'monaco-editor';
import { NzModalService } from 'ng-zorro-antd/modal';
import { NEVER } from 'rxjs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import type { ParagraphItem } from '@zeppelin/sdk';
import type {
  MessageService,
  NgZService,
  NoteStatusService,
  NoteVarShareService,
  ShortcutService
} from '@zeppelin/services';

vi.mock('../../share/result/result.component', () => ({
  NotebookParagraphResultComponent: class {}
}));
vi.mock('./code-editor/code-editor.component', () => ({
  NotebookParagraphCodeEditorComponent: class {}
}));

import type { OfflineParagraphDraftService } from './offline-paragraph-draft.service';
import { NotebookParagraphComponent } from './paragraph.component';

describe('Paragraph command focus', () => {
  let host: HTMLElement;
  let password: HTMLInputElement;
  let component: NotebookParagraphComponent;

  beforeEach(() => {
    vi.useFakeTimers();
    host = document.createElement('div');
    host.tabIndex = -1;
    password = document.createElement('input');
    password.type = 'password';
    host.append(password);
    document.body.append(host);
    component = new NotebookParagraphComponent(
      { receive: () => NEVER, receiveEnvelope: () => NEVER } as unknown as MessageService,
      new ElementRef(host),
      {} as NoteVarShareService,
      {} as NzModalService,
      {} as ShortcutService,
      { confirmQueuedSave: vi.fn() } as OfflineParagraphDraftService,
      {} as NoteStatusService,
      { markForCheck: vi.fn() } as unknown as ChangeDetectorRef,
      {} as NgZService
    );
    component.paragraph = { id: 'p' } as ParagraphItem;
  });

  afterEach(() => {
    component.ngOnDestroy();
    host.remove();
    vi.useRealTimers();
  });

  const selectParagraph = () => {
    component.select = true;
    component.ngOnChanges({ select: new SimpleChange(false, true, false) });
    vi.runOnlyPendingTimers();
  };

  it('keeps the password field focused when it selects its paragraph', () => {
    password.focus();
    selectParagraph();
    expect(document.activeElement).toBe(password);
  });

  it('focuses the host when a keyboard selection has no focused child', () => {
    selectParagraph();
    expect(document.activeElement).toBe(host);
  });

  it('ignores a queued selection once another paragraph is selected', () => {
    const next = document.createElement('button');
    document.body.append(next);
    try {
      component.select = true;
      component.ngOnChanges({ select: new SimpleChange(false, true, false) });
      component.select = false;
      next.focus();
      vi.runOnlyPendingTimers();
      expect(document.activeElement).toBe(next);
    } finally {
      next.remove();
    }
  });

  it('lets focus move from the editor to a field without redirecting it to the host', () => {
    const editor = document.createElement('textarea');
    host.append(editor);
    editor.focus();
    component.select = true;
    component.onEditorFocus();
    const hostFocused = vi.fn();
    host.addEventListener('focus', hostFocused);
    editor.addEventListener('blur', () => component.onEditorBlur());
    password.focus();
    vi.runOnlyPendingTimers();
    expect(hostFocused).not.toHaveBeenCalled();
    expect(document.activeElement).toBe(password);
  });

  it('leaves focus alone on ordinary editor blur', () => {
    component.select = true;
    component.onEditorFocus();
    component.onEditorBlur();
    vi.runOnlyPendingTimers();
    expect(document.activeElement).not.toBe(host);
  });

  it('scopes Escape to the current editor and returns focus to its paragraph', () => {
    const createContextKey = vi.fn();
    const addCommand = vi.fn();
    component.initKeyBindingsOnMonaco({
      createContextKey,
      addCommand
    } as unknown as MonacoEditor.IStandaloneCodeEditor);
    const [contextKey] = createContextKey.mock.calls[0];
    const [, escape, when] = addCommand.mock.calls.find(([key]) => key === KeyCode.Escape) ?? [];
    expect(when).toBe(`${contextKey} && !suggestWidgetVisible && !inlineSuggestionVisible`);
    escape();
    expect(document.activeElement).toBe(host);
  });
});
