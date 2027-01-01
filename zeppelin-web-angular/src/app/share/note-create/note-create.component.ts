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
  private noteNameEdited = false;
  private awaitingNoteList = false;
  private pendingCreate = false;

  @MessageListener(OP.INTERPRETER_SETTINGS)
  getInterpreterSettings(data: MessageReceiveDataTypeMap[OP.INTERPRETER_SETTINGS]) {
    this.listOfInterpreter = data.interpreterSettings;
    this.defaultInterpreter = data.interpreterSettings[0]?.name;
    this.cdr.markForCheck();
  }

  @MessageListener(OP.NOTES_INFO)
  getNotes(data: MessageReceiveDataTypeMap[OP.NOTES_INFO]) {
    this.noteListService.setNotes(data.notes);
    this.awaitingNoteList = false;
    if (!this.noteNameEdited) {
      this.noteName = this.cloneNote
        ? this.cloneNoteName(this.cloneNote.path, data.notes)
        : this.newNoteName(this.path);
    }
    const pendingCreate = this.pendingCreate;
    this.pendingCreate = false;
    this.cdr.markForCheck();
    if (pendingCreate) {
      this.submitNote();
    }
  }

  @MessageListener(OP.NEW_NOTE)
  newNoteCreated(_: MessageReceiveDataTypeMap[OP.NEW_NOTE]) {
    this.nzModalRef.destroy();
  }

  newNoteName(path?: string) {
    const normalizedPath = (path ?? '').replace(/\/+$/, '');
    const folder = normalizedPath.replace(/^\/+/, '');
    const folderPrefix = folder ? `/${folder}/` : '/';
    let newCount = 1;
    this.noteListService.notes.flatList.forEach(note => {
      if (!note.path.startsWith(folderPrefix)) {
        return;
      }
      const match = note.path.slice(folderPrefix.length).match(/^Untitled Note (\d+)$/);
      if (match) {
        newCount = Math.max(newCount, Number(match[1]) + 1);
      }
    });
    return `${normalizedPath ? `${normalizedPath}/` : ''}Untitled Note ${newCount}`;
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
    this.noteNameEdited = true;
    this.pendingCreate = false;
  }

  createNote() {
    if (this.noteName === undefined) {
      return;
    }
    if (this.awaitingNoteList && !this.noteNameEdited) {
      this.pendingCreate = true;
      return;
    }
    this.pendingCreate = false;
    this.submitNote();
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
    } else {
      this.messageService.getInterpreterSettings();
      this.noteName = this.newNoteName(this.path);
    }
    this.awaitingNoteList = this.noteListService.notes.flatList.length === 0;
    this.messageService.listNodes();
  }

  private submitNote() {
    if (this.noteName === undefined) {
      return;
    }
    if (this.cloneNote) {
      this.messageService.cloneNote(this.cloneNote.id, this.noteName);
    } else {
      this.messageService.newNote(this.noteName, this.defaultInterpreter);
    }
  }
}
