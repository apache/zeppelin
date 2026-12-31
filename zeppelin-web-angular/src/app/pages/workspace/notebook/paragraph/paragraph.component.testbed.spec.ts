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

import { Component, NO_ERRORS_SCHEMA } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { NzModalService } from 'ng-zorro-antd/modal';
import { NEVER } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import {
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

import { NotebookParagraphComponent } from './paragraph.component';
import template from './paragraph.component.html?raw';

@Component({
  template: '',
  selector: 'zeppelin-notebook-paragraph-control',
  exportAs: 'paragraphControl',
  standalone: false
})
class ControlStubComponent {}

describe('Paragraph errors', () => {
  it('shows a job failure without result rows as text and respects output visibility', async () => {
    await TestBed.configureTestingModule({
      declarations: [NotebookParagraphComponent, ControlStubComponent],
      providers: [
        { provide: MessageService, useValue: { receive: () => NEVER, receiveEnvelope: () => NEVER } },
        { provide: NoteVarShareService, useValue: { set: vi.fn() } },
        { provide: ShortcutService, useValue: { forkByElement: () => ({ bindShortcut: () => NEVER }) } },
        { provide: NoteStatusService, useValue: { isEntireNoteRunning: () => false, isParagraphRunning: () => false } },
        { provide: NzModalService, useValue: {} },
        NgZService
      ],
      schemas: [NO_ERRORS_SCHEMA]
    })
      .overrideComponent(NotebookParagraphComponent, {
        set: { template, templateUrl: undefined, styles: [], styleUrls: [] }
      })
      .compileComponents();
    const fixture = TestBed.createComponent(NotebookParagraphComponent);
    const errorMessage = 'failure <b>plain text</b>\nline two';
    const paragraph = { id: 'p', status: 'ERROR', errorMessage, config: {}, settings: {}, results: { msg: [] } };
    fixture.componentRef.setInput('note', { id: 'n', paragraphs: [paragraph] });
    fixture.componentRef.setInput('paragraph', paragraph);
    fixture.detectChanges();

    const alert = () => fixture.nativeElement.querySelector('[role="alert"]');
    expect(alert()?.textContent).toBe(errorMessage);
    expect(alert()?.querySelector('b')).toBeNull();

    fixture.componentRef.setInput('paragraph', { ...paragraph, errorMessage: null });
    fixture.detectChanges();
    expect(alert()).toBeNull();

    fixture.componentRef.setInput('paragraph', { ...paragraph, config: { tableHide: true } });
    fixture.detectChanges();
    expect(alert()).toBeNull();

    fixture.componentRef.setInput('paragraph', { ...paragraph, status: 'RUNNING' });
    fixture.detectChanges();
    expect(alert()).toBeNull();
  });
});
