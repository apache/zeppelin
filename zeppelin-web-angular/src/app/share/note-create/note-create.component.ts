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

import { ChangeDetectionStrategy, ChangeDetectorRef, Component, Inject, OnInit } from '@angular/core';
import { MessageService, NoteListService } from '@zeppelin/services';

import { NZ_MODAL_DATA, NzModalRef } from 'ng-zorro-antd/modal';

import { MessageListener, MessageListenersManager } from '@zeppelin/core';
import { InterpreterItem, MessageReceiveDataTypeMap, Note, NotesInfoItem, OP } from '@zeppelin/sdk';

@Component({
  selector: 'zeppelin-note-create',
  templateUrl: './note-create.component.html',
  styleUrls: ['./note-create.component.less'],
  changeDetection: ChangeDetectionStrategy.OnPush,
  standalone: false
})
export class NoteCreateComponent extends MessageListenersManager implements OnInit {
  path?: string;
  cloneNote?: Exclude<Note['note'], undefined>;
  noteName?: string;
  defaultInterpreter?: string;
  listOfInterpreter: InterpreterItem[] = [];
  private awaitingCloneNameRefresh = false;

  @MessageListener(OP.INTERPRETER_SETTINGS)
  getInterpreterSettings(data: MessageReceiveDataTypeMap[OP.INTERPRETER_SETTINGS]) {
    this.listOfInterpreter = data.interpreterSettings;
    this.defaultInterpreter = data.interpreterSettings[0]?.name;
    this.cdr.markForCheck();
  }

  @MessageListener(OP.NOTES_INFO)
  getNotes(data: MessageReceiveDataTypeMap[OP.NOTES_INFO]) {
    if (this.cloneNote && this.awaitingCloneNameRefresh) {
      this.awaitingCloneNameRefresh = false;
      this.noteName = this.cloneNoteName(this.cloneNote.path, data.notes);
      this.cdr.markForCheck();
    }
  }

  @MessageListener(OP.NEW_NOTE)
  newNoteCreated(_: MessageReceiveDataTypeMap[OP.NEW_NOTE]) {
    this.nzModalRef.destroy();
  }

  newNoteName(path: string) {
    let newCount = 1;
    this.noteListService.notes.flatList.forEach(note => {
      const noteName = note.path;
      if (noteName.match(/^\/Untitled Note [0-9]*$/)) {
        const lastCount = +noteName.slice(15);
        if (newCount <= lastCount) {
          newCount = lastCount + 1;
        }
      }
    });
    return `${path ? `${path}/` : ''}Untitled Note ${newCount}`;
  }

  cloneNoteName(path: string, notes: NotesInfoItem[]) {
    const numberedPath = /^(.+) \((\d+)\)$/;
    const sourcePath = path.replace(/^\/~Trash(?=\/|$)/, '');
    const source = sourcePath.match(numberedPath);
    const prefix = source ? source[1] : sourcePath;
    let highest = source ? Number(source[2]) : 0;

    for (const note of notes) {
      const copy = note.path.match(numberedPath);
      if (copy && copy[1] === prefix) {
        highest = Math.max(highest, Number(copy[2]));
      }
    }

    const name = prefix.lastIndexOf('/') === 0 ? prefix.slice(1) : prefix;
    return `${name} (${highest + 1})`;
  }

  setNoteName(name: string) {
    this.noteName = name;
    this.awaitingCloneNameRefresh = false;
  }

  createNote() {
    if (this.noteName === undefined) {
      return;
    }
    if (this.cloneNote) {
      this.awaitingCloneNameRefresh = false;
      this.messageService.cloneNote(this.cloneNote.id, this.noteName);
    } else {
      this.messageService.newNote(this.noteName, this.defaultInterpreter);
    }
  }

  constructor(
    public messageService: MessageService,
    private cdr: ChangeDetectorRef,
    private noteListService: NoteListService,
    private nzModalRef: NzModalRef,
    @Inject(NZ_MODAL_DATA) nzData: { path?: string; cloneNote?: Exclude<Note['note'], undefined> }
  ) {
    super(messageService);
    this.path = nzData?.path;
    this.cloneNote = nzData?.cloneNote;
  }

  ngOnInit() {
    if (this.cloneNote) {
      this.noteName = this.cloneNoteName(this.cloneNote.path, this.noteListService.notes.flatList);
      this.awaitingCloneNameRefresh = true;
      this.messageService.listNodes();
    } else {
      this.messageService.getInterpreterSettings();
      this.noteName = this.newNoteName(this.path!);
    }
  }
}
