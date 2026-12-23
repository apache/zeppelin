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
import { EMPTY } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import { TRASH_FOLDER_ID_TOKEN } from '@zeppelin/interfaces';
import { MessageService, NoteListService } from '@zeppelin/services';

import { NoteActionService } from './note-action.service';
import { NodeListComponent } from './node-list.component';

describe('NodeListComponent', () => {
  it('fills the shared NoteListService from the note list reply', () => {
    TestBed.configureTestingModule({
      declarations: [NodeListComponent],
      providers: [
        provideZoneChangeDetection(),
        { provide: MessageService, useValue: { receive: () => EMPTY, listNodes: vi.fn() } },
        { provide: TRASH_FOLDER_ID_TOKEN, useValue: '~Trash' },
        { provide: NoteActionService, useValue: {} }
      ],
      schemas: [NO_ERRORS_SCHEMA]
    }).overrideComponent(NodeListComponent, { set: { template: '', styles: [], styleUrls: [] } });

    const sharedNoteList = TestBed.inject(NoteListService);
    const fixture = TestBed.createComponent(NodeListComponent);
    fixture.componentInstance.getNotes({ notes: [{ id: '1', path: '/team/Report' }] });

    expect(sharedNoteList.notes.flatList.map(note => note.path)).toEqual(['/team/Report']);
  });
});
