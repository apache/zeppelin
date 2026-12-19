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
import { NzTreeModule } from 'ng-zorro-antd/tree';
import { EMPTY } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import { TRASH_FOLDER_ID_TOKEN } from '@zeppelin/interfaces';
import { MessageService, NoteListService } from '@zeppelin/services';
import { NodeListComponent } from './node-list.component';
import template from './node-list.component.html?raw';
import { NoteActionService } from './note-action.service';

describe('NodeListComponent keyboard actions', () => {
  it('exposes named buttons for notes, folders and trash and routes activation to the selected item', async () => {
    const renameFolder = vi.fn();
    await TestBed.configureTestingModule({
      declarations: [NodeListComponent],
      imports: [FormsModule, NzTreeModule],
      providers: [
        provideZoneChangeDetection(),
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
          styleUrls: [],
          providers: [{ provide: NoteListService, useValue: {} }]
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
    actions[1].focus();
    expect(document.activeElement).toBe(actions[1]);
    actions[1].click();
    expect(renameFolder).toHaveBeenCalledWith('f');
  });
});
