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

import {
  ChangeDetectionStrategy,
  ChangeDetectorRef,
  Component,
  ElementRef,
  Inject,
  Input,
  OnDestroy,
  OnInit,
  inject
} from '@angular/core';
import { NodeItem, TRASH_FOLDER_ID_TOKEN } from '@zeppelin/interfaces';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { debounce, distinctUntilChanged, of, Subject, timer } from 'rxjs';

import { NzTreeNode, NzTreeNodeOptions } from 'ng-zorro-antd/tree';

import { MessageListener, MessageListenersManager } from '@zeppelin/core';
import { MessageReceiveDataTypeMap, OP } from '@zeppelin/sdk';
import { MessageService, NoteListService } from '@zeppelin/services';
import { NoteActionService } from './note-action.service';

@Component({
  selector: 'zeppelin-node-list',
  templateUrl: './node-list.component.html',
  providers: [NoteListService],
  styleUrls: ['./node-list.component.less'],
  changeDetection: ChangeDetectionStrategy.OnPush,
  standalone: false
})
export class NodeListComponent extends MessageListenersManager implements OnInit, OnDestroy {
  @Input() headerMode = false;
  readonly searchInput$ = new Subject<string>();
  searchValue = '';
  nodes: NzTreeNodeOptions[] = [];
  activatedId?: string;

  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private focusObserver?: MutationObserver;

  activeNote(id: string) {
    this.activatedId = id;
  }

  moveFolderToTrash(id: string) {
    return this.messageService.moveFolderToTrash(id);
  }

  restoreFolder(id: string) {
    return this.messageService.restoreFolder(id);
  }

  removeFolder(id: string) {
    return this.messageService.removeFolder(id);
  }

  paragraphClearAllOutput(id: string) {
    return this.messageService.paragraphClearAllOutput(id);
  }

  moveNoteToTrash(id: string) {
    return this.messageService.moveNoteToTrash(id);
  }

  restoreNote(id: string) {
    return this.messageService.restoreNote(id);
  }

  deleteNote(id: string) {
    return this.messageService.deleteNote(id);
  }

  restoreAll() {
    return this.messageService.restoreAll();
  }

  emptyTrash() {
    return this.messageService.emptyTrash();
  }

  toggleFolder(node: NzTreeNode) {
    node.isExpanded = !node.isExpanded;
    this.cdr.markForCheck();
  }

  renameNote(id: string, path: string, name: string) {
    this.noteActionService.renameNote(id, path, name);
  }

  renameFolder(path: string) {
    this.noteActionService.renameFolder(path);
  }

  importNote() {
    this.noteActionService.importNote();
  }

  createNote(path?: string) {
    this.noteActionService.createNote(path);
  }

  @MessageListener(OP.NOTES_INFO)
  getNotes(data: MessageReceiveDataTypeMap[OP.NOTES_INFO]) {
    this.watchFocusedAction();
    this.noteListService.setNotes(data.notes);
    this.nodes = this.noteListService.notes.root.children
      .sort((v1, v2) => this.noteComparator(v1, v2))
      .map(item => ({ ...item, key: item.id }));
    this.cdr.markForCheck();
  }

  private watchFocusedAction() {
    this.focusObserver?.disconnect();
    const host = this.host.nativeElement;
    const action = host.querySelector('.operation button:focus');
    if (!action) {
      this.focusObserver = undefined;
      return;
    }

    // The confirmation restores focus to its trigger. The tree keeps it mounted
    // until the leave animation ends, which can take more than one frame.
    const doc = host.ownerDocument;
    this.focusObserver = new MutationObserver((_, observer) => {
      if (action.isConnected && doc.activeElement === action) {
        return;
      }
      observer.disconnect();
      this.focusObserver = undefined;
      if (host.isConnected && !action.isConnected && doc.activeElement === doc.body) {
        host.querySelector<HTMLInputElement>('input[nz-input]')?.focus();
      }
    });
    this.focusObserver.observe(host, { childList: true, subtree: true });
  }

  getNoteName(note: NodeItem) {
    if (note.title === undefined || note.title.trim() === '') {
      return `Note ${note.id}`;
    } else {
      return note.title;
    }
  }

  noteComparator(v1: NodeItem, v2: NodeItem) {
    const note1 = v1;
    const note2 = v2;
    if (note1.id === this.TRASH_FOLDER_ID) {
      return 1;
    }
    if (note2.id === this.TRASH_FOLDER_ID) {
      return -1;
    }
    if (note1.children === undefined && note2.children !== undefined) {
      return 1;
    }
    if (note1.children !== undefined && note2.children === undefined) {
      return -1;
    }
    const noteName1 = this.getNoteName(note1);
    const noteName2 = this.getNoteName(note2);
    return noteName1.localeCompare(noteName2);
  }

  constructor(
    public messageService: MessageService,
    @Inject(TRASH_FOLDER_ID_TOKEN) public TRASH_FOLDER_ID: string,
    private noteListService: NoteListService,
    private noteActionService: NoteActionService,
    private cdr: ChangeDetectorRef
  ) {
    super(messageService);
    this.searchInput$
      .pipe(
        // Clearing the field should restore the tree immediately and cancel any pending search.
        debounce(value => (value === '' ? of(0) : timer(150))),
        distinctUntilChanged(),
        takeUntilDestroyed()
      )
      .subscribe(value => {
        this.searchValue = value;
        this.cdr.markForCheck();
      });
  }

  override ngOnDestroy() {
    this.focusObserver?.disconnect();
    super.ngOnDestroy();
  }

  ngOnInit() {
    this.messageService.listNodes();
  }
}
