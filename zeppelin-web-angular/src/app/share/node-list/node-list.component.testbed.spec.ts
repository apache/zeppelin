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

import { NO_ERRORS_SCHEMA, provideZoneChangeDetection } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { FormsModule } from '@angular/forms';
import { en_US, provideNzI18n } from 'ng-zorro-antd/i18n';
import { NzPopconfirmModule } from 'ng-zorro-antd/popconfirm';
import { NzTreeModule } from 'ng-zorro-antd/tree';
import { EMPTY } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { TRASH_FOLDER_ID_TOKEN } from '@zeppelin/interfaces';
import { MessageService } from '@zeppelin/services';
import { NodeListComponent } from './node-list.component';
import template from './node-list.component.html?raw';
import { NoteActionService } from './note-action.service';

describe('NodeListComponent keyboard actions', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  const mount = async () => {
    const renameFolder = vi.fn();
    await TestBed.configureTestingModule({
      declarations: [NodeListComponent],
      imports: [FormsModule, NzPopconfirmModule, NzTreeModule],
      providers: [
        provideZoneChangeDetection(),
        provideNzI18n(en_US),
        {
          provide: MessageService,
          useValue: { receive: () => EMPTY, receiveEnvelope: () => EMPTY, listNodes: vi.fn() }
        },
        { provide: TRASH_FOLDER_ID_TOKEN, useValue: '~Trash' },
        { provide: NoteActionService, useValue: { renameFolder } }
      ],
      schemas: [NO_ERRORS_SCHEMA]
    })
      .overrideComponent(NodeListComponent, {
        set: {
          template,
          templateUrl: undefined,
          styles: [],
          styleUrls: []
        }
      })
      .compileComponents();
    const fixture = TestBed.createComponent(NodeListComponent);
    fixture.componentInstance.nodes = [
      { key: 'f', id: 'f', title: 'Folder', nodeType: 'folder' },
      { key: 'n', id: 'n', title: 'Note', nodeType: 'note', isLeaf: true },
      { key: 't', id: 't', title: 'Trash', nodeType: 'trash' },
      { key: 'tf', id: 'tf', title: 'Deleted folder', nodeType: 'folder', isTrash: true },
      { key: 'tn', id: 'tn', title: 'Deleted note', nodeType: 'note', isLeaf: true, isTrash: true }
    ];
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    return { fixture, renameFolder };
  };

  it('lists folders before notes at every depth, alphabetizes each group and keeps trash last', async () => {
    const { fixture } = await mount();
    const paths = [
      '/~Trash/Deleted',
      '/Apple',
      '/Zoo/Blue',
      '/Zoo/Zebra/Book',
      '/Zoo/Apple',
      '/Zoo/Yak/Apple',
      '/Zoo/Yak/Zebra/Book',
      '/Zoo/Yak/Blue',
      '/Beta/Book'
    ];
    fixture.componentInstance.getNotes({ notes: paths.map((path, i) => ({ id: String(i), path })) });

    const root = fixture.componentInstance.nodes;
    expect(root.map(n => n.title)).toEqual(['Beta', 'Zoo', 'Apple', '~Trash']);
    const zoo = root[1].children!;
    expect(zoo.map(n => n.title)).toEqual(['Yak', 'Zebra', 'Apple', 'Blue']);
    expect(zoo[0].children?.map(n => n.title)).toEqual(['Zebra', 'Apple', 'Blue']);
  });

  it('exposes named buttons for notes, folders and trash and routes activation to the selected item', async () => {
    const { fixture, renameFolder } = await mount();
    const actions = (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLButtonElement>('.operation button');
    expect(Array.from(actions, button => button.getAttribute('aria-label'))).toEqual([
      'Create new note',
      'Rename folder',
      'Move folder to Trash',
      'Rename note',
      'Clear output',
      'Move note to Trash',
      'Restore all',
      'Empty all',
      'Restore folder',
      'Remove folder permanently',
      'Restore note',
      'Remove note permanently'
    ]);
    const confirmations = (fixture.nativeElement as HTMLElement).querySelectorAll('[nz-popconfirm]');
    expect(confirmations.length).toBe(7);
    for (const confirmation of Array.from(confirmations)) {
      expect(confirmation.getAttribute('nzAutofocus')).toBe('cancel');
    }
    actions[1].focus();
    expect(document.activeElement).toBe(actions[1]);
    actions[1].click();
    expect(renameFolder).toHaveBeenCalledWith('f');
  });

  it('returns focus to the filter when a refresh removes the focused action', async () => {
    const { fixture } = await mount();
    const host = fixture.nativeElement as HTMLElement;
    const action = host.querySelector<HTMLButtonElement>('button[aria-label="Move note to Trash"]')!;
    action.focus();
    fixture.componentInstance.getNotes({ notes: [{ id: 'n', path: '/~Trash/Note' }] });
    fixture.detectChanges();
    await fixture.whenStable();
    expect(action.isConnected).toBe(false);
    expect(document.activeElement).toBe(host.querySelector('input'));
  });

  it.each([false, true])('restores focus after a delayed removal unless focus moved (moved: %s)', async moved => {
    const { fixture } = await mount();
    const host = fixture.nativeElement as HTMLElement;
    const action = host.querySelector<HTMLButtonElement>('button[aria-label="Move note to Trash"]')!;
    const other = host.querySelector<HTMLButtonElement>('h4 button')!;
    action.focus();
    fixture.componentInstance.getNotes({ notes: [{ id: 'n', path: '/~Trash/Note' }] });

    // jsdom has no CSS transitions. Keep the leaving row attached past the first frame.
    await new Promise<number>(resolve => requestAnimationFrame(resolve));
    expect(document.activeElement).toBe(action);
    if (moved) {
      other.focus();
    }
    fixture.detectChanges();
    await fixture.whenStable();
    expect(action.isConnected).toBe(false);
    expect(document.activeElement).toBe(moved ? other : host.querySelector('input'));
  });

  it.each([
    'Move folder to Trash',
    'Remove folder permanently',
    'Clear output',
    'Move note to Trash',
    'Remove note permanently',
    'Restore all',
    'Empty all'
  ])('focuses Cancel when opening the %s confirmation', async label => {
    const { fixture } = await mount();
    const trigger = (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
      `button[aria-label="${label}"]`
    )!;
    // jsdom has no layout, so the CDK sees every button as hidden.
    vi.spyOn(HTMLButtonElement.prototype, 'offsetWidth', 'get').mockReturnValue(1);
    trigger.focus();
    trigger.click();
    fixture.detectChanges();
    await fixture.whenStable();
    const cancel = label === 'Empty all' ? 'Cancel (emptying Trash cannot be undone)' : 'Cancel';
    expect(document.activeElement?.textContent?.trim()).toBe(cancel);
  });
});
