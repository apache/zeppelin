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
  AfterViewInit,
  ChangeDetectionStrategy,
  ChangeDetectorRef,
  Component,
  OnDestroy,
  OnInit,
  QueryList,
  ViewChild,
  ViewChildren
} from '@angular/core';
import { Title } from '@angular/platform-browser';
import { ActivatedRoute, Router } from '@angular/router';
import { isNil } from 'lodash';
import { combineLatest, Subject } from 'rxjs';
import { distinctUntilChanged, distinctUntilKeyChanged, startWith, takeUntil } from 'rxjs/operators';

import { NzResizeEvent } from 'ng-zorro-antd/resizable';

import { MessageEnvelopeListener, MessageListener, MessageListenersManager } from '@zeppelin/core';
import { Permissions } from '@zeppelin/interfaces';
import {
  DynamicFormParams,
  InterpreterBindingItem,
  MessageReceiveDataTypeMap,
  NOTEBOOK_SIDEBAR_WIDTH,
  Note,
  OP,
  RevisionListItem,
  WebSocketMessage
} from '@zeppelin/sdk';
import {
  MessageService,
  NgZService,
  NoteStatusService,
  NoteVarShareService,
  ReactFeatureService,
  SecurityService,
  ThemeService,
  TicketService
} from '@zeppelin/services';

import { scrollIntoViewIfNeeded } from '@zeppelin/utility';
import { NotebookParagraphComponent } from './paragraph/paragraph.component';
import { AssistantSlots } from './assistant/assistant-slots';
import { AssistantHostComponent } from './assistant/assistant-host.component';

@Component({
  selector: 'zeppelin-notebook',
  providers: [AssistantSlots],
  templateUrl: './notebook.component.html',
  styleUrls: ['./notebook.component.less'],
  changeDetection: ChangeDetectionStrategy.OnPush,
  standalone: false
})
export class NotebookComponent extends MessageListenersManager implements OnInit, AfterViewInit, OnDestroy {
  @ViewChildren(NotebookParagraphComponent) listOfNotebookParagraphComponent!: QueryList<NotebookParagraphComponent>;
  @ViewChild(AssistantHostComponent) assistantHost?: AssistantHostComponent;
  private destroy$ = new Subject<void>();
  private searchTerm = '';
  note?: Exclude<Note['note'], undefined>;
  permissions?: Permissions;
  selectId: string | null = null;
  scrolledId: string | null = null;
  isOwner = true;
  noteRevisions: RevisionListItem[] = [];
  currentRevision?: string;
  collaborativeMode = false;
  revisionView = false;
  collaborativeModeUsers: string[] = [];
  isNoteDirty: boolean | null = false;
  isShowNoteForms = false;
  saveTimer: ReturnType<typeof setTimeout> | null = null;
  interpreterBindings: InterpreterBindingItem[] = [];
  activatedExtension: 'interpreter' | 'permissions' | 'revisions' | 'hide' = 'hide';
  sidebarWidth: number = NOTEBOOK_SIDEBAR_WIDTH.initial;
  readonly sidebarWidthRange = NOTEBOOK_SIDEBAR_WIDTH;
  sidebarAnimationFrame = -1;
  isSidebarOpen = false;
  useReactFooter = false;
  useReactAssistant = false;

  @MessageEnvelopeListener(OP.NOTE)
  getNote(message: WebSocketMessage<MessageReceiveDataTypeMap, OP.NOTE>) {
    // A tab that switches to a revision still receives broadcasts for the live note.
    if (this.revisionView) {
      return;
    }
    const note = message.data?.note;
    if (isNil(note)) {
      this.router.navigate(['/']).then();
    } else {
      if (note.id !== this.activatedRoute.snapshot.params.noteId) return;
      const { paragraphId } = this.activatedRoute.snapshot.params;
      const snapshot = paragraphId ? this.cleanParagraphExcept(note, paragraphId) : note;
      const liveUpdate =
        !message.msgId &&
        !this.revisionView &&
        this.note?.id === note.id &&
        !!this.listOfNotebookParagraphComponent?.length;
      const nextNote = liveUpdate ? this.reconcileParagraphs(snapshot) : snapshot;
      this.removeObsoleteParagraphBindings(nextNote);
      // Read replies replay the registry; ordinary NOTE broadcasts do not.
      if (message.msgId) {
        this.ngZService.clearNoteContextValues(note.id);
      }
      this.note = nextNote;
      this.initializeLookAndFeel(this.note, !liveUpdate);
      if (!paragraphId) {
        this.getInterpreterBindings(this.note);
        this.getPermissions(this.note);
        this.note.config.personalizedMode =
          this.note.config.personalizedMode === undefined ? 'false' : this.note.config.personalizedMode;
      }
      if (this.note!.noteForms && this.note!.noteParams) {
        this.saveNoteForms({
          formsData: {
            forms: this.note!.noteForms,
            params: this.note!.noteParams
          }
        });
      }
      this.titleService.setTitle(`${this.note?.name} - Zeppelin`);
      this.themeService.updateMonacoTheme();
      this.cdr.markForCheck();
    }
  }

  private reconcileParagraphs(note: NonNullable<Note['note']>) {
    // The template tracks paragraph objects. Keep each mounted editor and use the same
    // saved-text and output handling as a single PARAGRAPH broadcast. Focus survives
    // while the editor stays mounted in place. A reorder can detach its DOM node
    // even when Angular reuses the same paragraph component.
    const mounted = new Map(this.listOfNotebookParagraphComponent.map(view => [view.paragraph.id, view]));
    const paragraphs = note.paragraphs.map(paragraph => {
      const view = mounted.get(paragraph.id);
      if (!view || view.revisionView) {
        return paragraph;
      }
      view.paragraphData({ op: OP.PARAGRAPH, data: { paragraph } });
      return view.paragraph;
    });
    return { ...note, paragraphs };
  }

  @MessageListener(OP.INTERPRETER_BINDINGS)
  loadInterpreterBindings(data: MessageReceiveDataTypeMap[OP.INTERPRETER_BINDINGS]) {
    const { noteId } = this.activatedRoute.snapshot.params;
    if (data.noteId !== noteId) {
      return;
    }

    this.interpreterBindings = data.interpreterBindings;
    if (!this.interpreterBindings.some(item => item.selected)) {
      this.activatedExtension = 'interpreter';
    }
    this.cdr.markForCheck();
  }

  @MessageListener(OP.PARAGRAPH_REMOVED)
  removeParagraph(data: MessageReceiveDataTypeMap[OP.PARAGRAPH_REMOVED]) {
    const { paragraphId } = this.activatedRoute.snapshot.params;
    if (paragraphId || this.revisionView) {
      return;
    }
    if (!this.note) {
      return;
    }
    const definedNote = this.note;
    this.ngZService.removeParagraphBindings(data.id);
    const paragraphIndex = definedNote.paragraphs.findIndex(p => p.id === data.id);
    definedNote.paragraphs = definedNote.paragraphs.filter((p, index) => index !== paragraphIndex);
    const adjustedCursorIndex =
      paragraphIndex === definedNote.paragraphs.length ? paragraphIndex - 1 : paragraphIndex + 1;
    const targetParagraph = this.listOfNotebookParagraphComponent.find((_, index) => index === adjustedCursorIndex);
    if (targetParagraph) {
      targetParagraph.focusEditor();
    }
    this.cdr.markForCheck();
  }

  @MessageEnvelopeListener(OP.PARAGRAPH_ADDED)
  addParagraph(message: WebSocketMessage<MessageReceiveDataTypeMap, OP.PARAGRAPH_ADDED>) {
    const { paragraphId } = this.activatedRoute.snapshot.params;
    if (paragraphId || this.revisionView) {
      return;
    }
    if (!this.note) {
      return;
    }

    const data = message.data;
    if (data === undefined) {
      return;
    }

    const definedNote = this.note;
    definedNote.paragraphs.splice(data.index, 0, data.paragraph);
    const paragraphIndex = definedNote.paragraphs.findIndex(p => p.id === data.paragraph.id);

    definedNote.paragraphs[paragraphIndex].focus = true;
    this.cdr.markForCheck();

    // Focus the editor only for a clone/insert initiated by this client (not auto-append on run or remote inserts).
    // Defer a tick so the new paragraph's editor child exists, since `focus = true` alone misses it.
    if (this.messageService.consumeLocalAddFocusMsgId(message.msgId)) {
      const addedId = data.paragraph.id;
      setTimeout(() => {
        const added = this.listOfNotebookParagraphComponent?.find(e => e.paragraph.id === addedId);
        added?.focusEditor();
        added?.notebookParagraphCodeEditorComponent?.setRestorePosition();
      });
    }
  }

  @MessageListener(OP.SAVE_NOTE_FORMS)
  saveNoteForms(data: MessageReceiveDataTypeMap[OP.SAVE_NOTE_FORMS]) {
    if (!this.note || this.revisionView) {
      return;
    }
    const definedNote = this.note;
    definedNote.noteForms = data.formsData.forms;
    definedNote.noteParams = data.formsData.params;
    this.setNoteFormsStatus();
  }

  @MessageListener(OP.NOTE_REVISION)
  getNoteRevision(data: MessageReceiveDataTypeMap[OP.NOTE_REVISION]) {
    const note = data.note;
    if (isNil(note)) {
      this.router.navigate(['/']).then();
    } else {
      this.removeObsoleteParagraphBindings(note);
      this.note = note;
      this.initializeLookAndFeel(this.note);
      this.cdr.markForCheck();
    }
  }

  @MessageListener(OP.SET_NOTE_REVISION)
  setNoteRevision(data: MessageReceiveDataTypeMap[OP.SET_NOTE_REVISION]) {
    const { noteId } = this.activatedRoute.snapshot.params;
    if (data.noteId !== noteId) {
      return;
    }
    this.router.navigate(['/notebook', noteId]).then();
  }

  @MessageListener(OP.PARAGRAPH_MOVED)
  moveParagraph(data: MessageReceiveDataTypeMap[OP.PARAGRAPH_MOVED]) {
    if (!this.note) {
      return;
    }
    if (!this.revisionView) {
      const movedPara = this.note.paragraphs.find(p => p.id === data.id);
      if (movedPara) {
        const listOfRestPara = this.note.paragraphs.filter(p => p.id !== data.id);
        this.note.paragraphs = [...listOfRestPara.slice(0, data.index), movedPara, ...listOfRestPara.slice(data.index)];
        const paragraphComponent = this.listOfNotebookParagraphComponent.find(e => e.paragraph.id === data.id);
        this.cdr.markForCheck();
        if (paragraphComponent) {
          // Call when next tick
          setTimeout(() => {
            scrollIntoViewIfNeeded(paragraphComponent.getElement());
            paragraphComponent.focusEditor();
          });
        }
      }
    }
  }

  @MessageListener(OP.COLLABORATIVE_MODE_STATUS)
  getCollaborativeModeStatus(data: MessageReceiveDataTypeMap[OP.COLLABORATIVE_MODE_STATUS]) {
    this.collaborativeMode = Boolean(data.status);
    this.collaborativeModeUsers = data.users;
    this.cdr.markForCheck();
  }

  @MessageListener(OP.PATCH_PARAGRAPH)
  patchParagraph(_data: MessageReceiveDataTypeMap[OP.PATCH_PARAGRAPH]) {
    this.collaborativeMode = true;
    this.cdr.markForCheck();
  }

  @MessageListener(OP.NOTE_UPDATED)
  noteUpdated(data: MessageReceiveDataTypeMap[OP.NOTE_UPDATED]) {
    // NOTE_UPDATED carries the live note, so applying it while a revision is open would
    // overwrite the historical snapshot with current values.
    if (!this.note || this.revisionView) {
      return;
    }
    if (data.name !== this.note.name) {
      this.note.name = data.name;
    }
    this.note.config = data.config;
    this.note.info = data.info;
    this.initializeLookAndFeel(this.note, false);
    this.cdr.markForCheck();
  }

  @MessageListener(OP.LIST_REVISION_HISTORY)
  listRevisionHistory(data: MessageReceiveDataTypeMap[OP.LIST_REVISION_HISTORY]) {
    const { noteId } = this.activatedRoute.snapshot.params;
    if (data.noteId !== noteId) {
      return;
    }

    this.noteRevisions = data.revisionList;
    if (this.noteRevisions) {
      if (this.noteRevisions.length === 0 || this.noteRevisions[0].id !== 'Head') {
        this.noteRevisions.splice(0, 0, { id: 'Head', message: 'Head' });
      }
      const { revisionId } = this.activatedRoute.snapshot.params;
      if (revisionId) {
        const revisionItemFound = this.noteRevisions.find(r => r.id === revisionId);
        if (!revisionItemFound) {
          throw new Error(`Revision ${revisionId} not found`);
        }
        this.currentRevision = revisionItemFound.message;
      } else {
        this.currentRevision = 'Head';
      }
    }
    this.cdr.markForCheck();
  }

  onParagraphSearch(term: string) {
    this.searchTerm = term || '';
    this.highlightSearchTerm();
  }

  saveParagraph(id: string) {
    const paragraphFound = this.listOfNotebookParagraphComponent.toArray().find(p => p.paragraph.id === id);
    if (!paragraphFound) {
      throw new Error(`Paragraph ${id} not found`);
    }
    paragraphFound.saveParagraph();
  }

  killSaveTimer() {
    if (this.saveTimer) {
      clearTimeout(this.saveTimer);
      this.saveTimer = null;
    }
  }

  startSaveTimer() {
    this.killSaveTimer();
    this.isNoteDirty = true;
    this.saveTimer = setTimeout(() => {
      this.saveNote();
    }, 10000);
  }

  onParagraphSelect(id: string | null) {
    this.selectId = id;
  }

  onParagraphScrolled(id: string | null) {
    this.scrolledId = id;
  }

  openAssistantParagraph(id: string): void {
    if (!this.note?.paragraphs.some(paragraph => paragraph.id === id)) return;
    const alreadyScrolled = this.scrolledId === id;
    this.onParagraphSelect(id);
    this.onParagraphScrolled(id);
    // Angular does not rerun an unchanged boolean input when the same link is clicked again.
    if (alreadyScrolled) {
      this.listOfNotebookParagraphComponent?.find(paragraph => paragraph.paragraph.id === id)?.scrollIfNeeded();
    }
    this.cdr.markForCheck();
  }

  onSelectAtIndex(index: number) {
    if (!this.note) {
      throw new Error(`"note" is not defined. Please check if note data is loaded before calling this method.`);
    }
    const scopeIndex = Math.min(this.note.paragraphs.length, Math.max(0, index));
    if (this.note.paragraphs[scopeIndex]) {
      this.selectId = this.note.paragraphs[scopeIndex].id;
    }
  }

  saveNote() {
    if (this.note && this.note.paragraphs && this.listOfNotebookParagraphComponent) {
      this.listOfNotebookParagraphComponent.toArray().forEach(p => {
        p.saveParagraph();
      });
      this.isNoteDirty = null;
      this.cdr.markForCheck();
    }
  }

  getInterpreterBindings(note: Exclude<Note['note'], undefined>) {
    this.messageService.getInterpreterBindings(note.id);
  }

  getPermissions(note: Exclude<Note['note'], undefined>) {
    this.securityService.getPermissions(note.id).subscribe(data => {
      this.permissions = data;
      this.isOwner = !(
        this.permissions.owners.length && this.permissions.owners.indexOf(this.ticketService.ticket.principal) < 0
      );
      this.cdr.markForCheck();
    });
  }

  get viewOnly(): boolean {
    if (!this.note) {
      return false;
    }
    return this.noteStatusService.viewOnly(this.note);
  }

  initializeLookAndFeel(note: Exclude<Note['note'], undefined>, focusFirst = true) {
    note.config.looknfeel = note.config.looknfeel || 'default';
    if (focusFirst && note.paragraphs && note.paragraphs[0]) {
      note.paragraphs[0].focus = true;
    }
  }

  cleanParagraphExcept(note: Exclude<Note['note'], undefined>, paragraphId: string) {
    const targetParagraph = note.paragraphs.find(p => p.id === paragraphId);
    if (!targetParagraph) {
      throw new Error(`Paragraph ${paragraphId} not found`);
    }
    const config = targetParagraph.config || {};
    config.editorHide = true;
    config.tableHide = false;
    const paragraphs = [{ ...targetParagraph, config }];
    return { ...note, paragraphs };
  }

  setAllParagraphTableHide(tableHide: boolean) {
    this.listOfNotebookParagraphComponent.forEach(p => p.setTableHide(tableHide));
  }

  setAllParagraphEditorHide(editorHide: boolean) {
    this.listOfNotebookParagraphComponent.forEach(p => p.setEditorHide(editorHide));
  }

  onNoteFormChange(noteParams: DynamicFormParams) {
    if (!this.note) {
      throw new Error(`"note" is not defined. Please check if note data is loaded before calling this method.`);
    }
    this.messageService.saveNoteForms({
      noteParams,
      id: this.note.id
    });
  }

  onFormNameRemove(formName: string) {
    if (!this.note) {
      throw new Error(`"note" is not defined. Please check if note data is loaded before calling this method.`);
    }
    this.messageService.removeNoteForms(this.note, formName);
  }

  onNoteTitleChange(noteFormTitle: string) {
    if (!this.note) {
      throw new Error(`"note" is not defined. Please check if note data is loaded before calling this method.`);
    }
    this.messageService.updateNote(this.note.id, this.note.name, {
      ...this.note.config,
      noteFormTitle
    });
  }

  setNoteFormsStatus() {
    this.isShowNoteForms = !!this.note && this.note.noteForms && Object.keys(this.note.noteForms).length !== 0;
    this.cdr.markForCheck();
  }

  onSidebarOpenChange(isSidebarOpen: boolean) {
    this.isSidebarOpen = isSidebarOpen;
  }

  onResizeSidebar({ width }: NzResizeEvent): void {
    cancelAnimationFrame(this.sidebarAnimationFrame);
    this.sidebarAnimationFrame = requestAnimationFrame(() => {
      this.sidebarWidth = width!;
    });
  }

  constructor(
    public messageService: MessageService,
    protected ngZService: NgZService,
    private activatedRoute: ActivatedRoute,
    private cdr: ChangeDetectorRef,
    private noteStatusService: NoteStatusService,
    private noteVarShareService: NoteVarShareService,
    private ticketService: TicketService,
    private securityService: SecurityService,
    private router: Router,
    private titleService: Title,
    private themeService: ThemeService,
    private reactFeature: ReactFeatureService
  ) {
    super(messageService);
  }

  ngOnInit() {
    this.activatedRoute.queryParamMap
      .pipe(startWith(this.activatedRoute.snapshot.queryParamMap), takeUntil(this.destroy$))
      .subscribe(params => {
        const id = params.get('paragraph');
        this.onParagraphSelect(id);
        this.onParagraphScrolled(id);
        this.onParagraphSearch(params.get('term') || '');
      });
    this.activatedRoute.queryParamMap
      .pipe(startWith(this.activatedRoute.snapshot.queryParamMap), takeUntil(this.destroy$))
      .subscribe(data => {
        this.useReactFooter = this.reactFeature.isEnabled('paragraphFooter', data);
        this.useReactAssistant = this.reactFeature.isEnabled('assistantPanel', data);
        this.cdr.markForCheck();
      });
    this.activatedRoute.params.pipe(takeUntil(this.destroy$), distinctUntilKeyChanged('noteId')).subscribe(params => {
      if (this.note && this.note.id !== params.noteId) {
        this.assistantHost?.retire();
        this.saveNote();
        this.killSaveTimer();
        this.removeObsoleteParagraphBindings();
        this.note = undefined;
        this.selectId = null;
        this.scrolledId = null;
        this.cdr.markForCheck();
      }
      this.noteVarShareService.clear();
    });
    this.activatedRoute.params.pipe(takeUntil(this.destroy$)).subscribe(param => {
      this.revisionView = !!param.revisionId;
      this.cdr.markForCheck();
    });
    this.revisionView = !!this.activatedRoute.snapshot.params.revisionId;

    // Fetch the note whenever the WebSocket (re)connects OR the route's noteId/revisionId changes.
    // Navigating between notes reuses this component (ngOnInit does not re-run) and keeps the socket
    // connected, so the fetch must be driven by route params too — connection status alone would
    // leave the page showing the previously loaded note after navigation.
    combineLatest([
      this.messageService.connectedStatus$.pipe(startWith(this.messageService.connectedStatus), distinctUntilChanged()),
      this.activatedRoute.params
    ])
      .pipe(takeUntil(this.destroy$))
      .subscribe(([connected, params]) => {
        if (!connected) {
          return;
        }
        const { noteId, revisionId } = params;
        if (!noteId) {
          throw new Error('Route parameter `noteId` is required.');
        }
        if (revisionId) {
          const requestGroupId = this.messageService.noteRevision(noteId, revisionId);
          this.messageService.listRevisionHistory(noteId, requestGroupId);
        } else {
          const requestGroupId = this.messageService.getNote(noteId);
          this.messageService.listRevisionHistory(noteId, requestGroupId);
        }
        this.cdr.markForCheck();
        // TODO(hsuanxyz) scroll to current paragraph
      });
  }

  ngAfterViewInit(): void {
    this.highlightSearchTerm();
    this.listOfNotebookParagraphComponent.changes.pipe(takeUntil(this.destroy$)).subscribe(() => {
      this.highlightSearchTerm();
    });
  }

  removeObsoleteParagraphBindings(nextNote?: NonNullable<Note['note']>): void {
    if (this.note) {
      const retainedIds =
        nextNote?.id === this.note.id ? new Set(nextNote.paragraphs.map(p => p.id)) : new Set<string>();
      for (const paragraph of this.note.paragraphs) {
        if (!retainedIds.has(paragraph.id)) {
          this.ngZService.removeParagraphBindings(paragraph.id);
        }
      }
    }
  }

  ngOnDestroy(): void {
    super.ngOnDestroy();
    this.killSaveTimer();
    this.saveNote();
    this.removeObsoleteParagraphBindings();
    this.destroy$.next();
    this.destroy$.complete();
    this.titleService.setTitle('Zeppelin');
  }

  // The term can arrive before the paragraphs exist: the query param subscription emits during
  // ngOnInit, and the paragraphs themselves are only rendered once the note arrives over the
  // WebSocket. Keep the term and (re)apply it whenever the paragraph views change.
  private highlightSearchTerm(): void {
    this.listOfNotebookParagraphComponent?.forEach(comp => comp.highlightMatches(this.searchTerm));
  }
}
