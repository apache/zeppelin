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

import { describe, expect, it, vi } from 'vitest';
import { ChangeDetectorRef, provideZoneChangeDetection } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Subject } from 'rxjs';
import { DatasetType, OP } from '@zeppelin/sdk';
import { MessageService } from '@zeppelin/services';
import { NoteTocComponent } from '@zeppelin/share/note-toc/note-toc.component';
import tocTemplate from '@zeppelin/share/note-toc/note-toc.component.html?raw';
import sidebarTemplate from './sidebar.component.html?raw';
import { AssistantSlots } from '../assistant/assistant-slots';
import { NotebookSidebarComponent } from './sidebar.component';

describe('NotebookSidebarComponent assistant coordination', () => {
  it('closes the file tree when the Assistant opens and closes the Assistant when the TOC opens', () => {
    const slots = new AssistantSlots();
    const sidebar = new NotebookSidebarComponent({ markForCheck: vi.fn() } as unknown as ChangeDetectorRef, slots);
    const open = vi.spyOn(sidebar.isSidebarOpenChange, 'emit');
    const closeAssistant = vi.spyOn(slots.panelCloseRequests, 'next');
    sidebar.ngOnInit();

    sidebar.setOrToggleSidebarState(sidebar.SidebarState.FILE_TREE);
    slots.setPanelOpen(true);
    expect(sidebar.sidebarState).toBe(sidebar.SidebarState.CLOSED);
    sidebar.setOrToggleSidebarState(sidebar.SidebarState.TOC);
    expect(closeAssistant).toHaveBeenCalledOnce();
    expect(open.mock.calls).toEqual([[true], [false], [true]]);

    sidebar.ngOnDestroy();
  });
});

describe('NotebookSidebarComponent table of contents', () => {
  it('removes a rendered heading when the same note replaces HTML output with text', () => {
    const messages = new Subject<{ op: OP; data: object }>();
    TestBed.configureTestingModule({
      declarations: [NotebookSidebarComponent, NoteTocComponent],
      providers: [
        provideZoneChangeDetection(),
        AssistantSlots,
        { provide: MessageService, useValue: { received: () => messages } }
      ]
    })
      .overrideComponent(NotebookSidebarComponent, {
        set: { template: sidebarTemplate, templateUrl: undefined, styleUrls: [] }
      })
      .overrideComponent(NoteTocComponent, {
        set: { template: tocTemplate, templateUrl: undefined, styleUrls: [] }
      });

    const fixture = TestBed.createComponent(NotebookSidebarComponent);
    const output = { type: DatasetType.HTML, data: '<h2>Overview</h2>' };
    const note = { id: 'n', config: {}, paragraphs: [{ id: 'p', results: { msg: [output] } }] };
    fixture.componentRef.setInput('note', note);
    fixture.detectChanges();
    const sidebar: HTMLElement = fixture.nativeElement;
    sidebar.querySelector<HTMLButtonElement>('[aria-label="Toggle Table of Contents"]')!.click();
    fixture.detectChanges();
    expect(sidebar.querySelector('.toc-row')?.textContent).toContain('Overview');

    // A later subscriber applies the change after the TOC receives the message.
    const replacement = { type: DatasetType.TEXT, data: 'Plain text' };
    messages.next({
      op: OP.PARAGRAPH_UPDATE_OUTPUT,
      data: { noteId: 'n', paragraphId: 'p', index: 0, ...replacement }
    });
    Object.assign(output, replacement);
    fixture.detectChanges();
    expect(sidebar.querySelector('.toc-row')).toBeNull();
    expect(sidebar.querySelector('.toc-placeholder')).not.toBeNull();

    sidebar.querySelector<HTMLButtonElement>('[aria-label="Close Sidebar"]')!.click();
    fixture.detectChanges();
    expect(messages.observed).toBe(false);
  });
});
