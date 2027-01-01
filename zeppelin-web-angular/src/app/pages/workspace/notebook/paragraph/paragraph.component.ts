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
  ElementRef,
  EventEmitter,
  HostBinding,
  HostListener,
  Input,
  OnChanges,
  OnDestroy,
  OnInit,
  Output,
  QueryList,
  SimpleChanges,
  ViewChild,
  ViewChildren
} from '@angular/core';
import { editor as MonacoEditor } from 'monaco-editor';
import { Subject } from 'rxjs';
import { takeUntil } from 'rxjs/operators';

import { NzModalService } from 'ng-zorro-antd/modal';

import { ParagraphBase } from '@zeppelin/core';
import {
  InterpreterBindingItem,
  Note,
  ParagraphConfigResult,
  ParagraphItem,
  ParagraphIResultsMsgItem,
  textChecksum
} from '@zeppelin/sdk';
import {
  MessageService,
  NgZService,
  NoteStatusService,
  NoteVarShareService,
  ShortcutService
} from '@zeppelin/services';

import {
  AngularKeyboardEventHandler,
  KeyBinder,
  NullableKeyboardEvent,
  ParagraphActions,
  ParagraphActionToHandlerName
} from '@zeppelin/key-binding';
import { NzResizeEvent } from 'ng-zorro-antd/resizable';
import { NotebookParagraphResultComponent } from '../../share/result/result.component';
import { NotebookParagraphCodeEditorComponent } from './code-editor/code-editor.component';
import { OfflineParagraphDraftService } from './offline-paragraph-draft.service';
import { makeParagraphPatch } from './paragraph-patch';

type Mode = 'edit' | 'command';

const shallowEquals = (a: Record<string, unknown>, b: Record<string, unknown>): boolean => {
  const aKeys = Object.keys(a);
  const bKeys = Object.keys(b);
  return aKeys.length === bKeys.length && aKeys.every(key => Object.is(a[key], b[key]));
};

@Component({
  selector: 'zeppelin-notebook-paragraph',
  templateUrl: './paragraph.component.html',
  styleUrls: ['./paragraph.component.less'],
  changeDetection: ChangeDetectionStrategy.OnPush,
  standalone: false
})
export class NotebookParagraphComponent
  extends ParagraphBase
  implements OnInit, OnChanges, OnDestroy, AfterViewInit, AngularKeyboardEventHandler
{
  @HostBinding('attr.tabindex') tabindex = '-1';
  @ViewChildren(NotebookParagraphResultComponent)
  notebookParagraphResultComponents!: QueryList<NotebookParagraphResultComponent>;
  @Input() paragraph!: ParagraphItem;
  @Input() note!: Exclude<Note['note'], undefined>;
  @Input() looknfeel!: string;
  @Input() revisionView!: boolean;
  @Input() select: boolean = false;
  @Input() scrolled: boolean = false;
  @Input() index: number = -1;
  @Input() viewOnly!: boolean;
  @Input() last!: boolean;
  @Input() collaborativeMode = false;
  @Input() first!: boolean;
  @Input() interpreterBindings: InterpreterBindingItem[] = [];
  @Input() useReactFooter = false;
  reactFooterFailed = false;

  protected get currentNoteId(): string | undefined {
    return this.note?.id;
  }

  get shouldUseReactFooter(): boolean {
    return this.useReactFooter && !this.reactFooterFailed;
  }

  readonly onReactFooterError = (error: unknown): void => {
    console.error('React footer error', error);
    this.reactFooterFailed = true;
    this.cdr.markForCheck();
  };

  private lastReactFooterProps: Record<string, unknown> | null = null;

  // Memoized so the template binding keeps a stable object identity when
  // nothing changed; otherwise every change-detection pass would hand
  // ReactMountDirective a fresh object and trigger handle.update().
  get reactFooterProps(): Record<string, unknown> {
    const next: Record<string, unknown> = !this.paragraph
      ? { onError: this.onReactFooterError }
      : {
          dateStarted: this.paragraph.dateStarted,
          dateFinished: this.paragraph.dateFinished,
          dateUpdated: this.paragraph.dateUpdated,
          showExecutionTime: !this.paragraph.config.tableHide && !this.viewOnly,
          showElapsedTime: this.paragraph.status === 'RUNNING',
          user: this.paragraph.user,
          onError: this.onReactFooterError
        };
    const prev = this.lastReactFooterProps;
    if (prev !== null && shallowEquals(prev, next)) {
      return prev;
    }
    this.lastReactFooterProps = next;
    return next;
  }

  @Output() readonly saveNoteTimer = new EventEmitter();
  @Output() readonly triggerSaveParagraph = new EventEmitter<string>();
  @Output() readonly selected = new EventEmitter<string>();
  @Output() readonly selectAtIndex = new EventEmitter<number>();
  @Output() readonly openSearchMenu = new EventEmitter();

  private destroy$ = new Subject<void>();
  private searchTerm = '';

  private mode: Mode = 'command';
  waitConfirmFromEdit = false;
  notebookParagraphCodeEditorComponent?: NotebookParagraphCodeEditorComponent;

  private keyBinderService: KeyBinder;

  updateParagraphResult(resultIndex: number, config: ParagraphConfigResult, result: ParagraphIResultsMsgItem): void {
    const resultComponent = this.notebookParagraphResultComponents.toArray()[resultIndex];
    if (resultComponent) {
      resultComponent.updateResult(config, result);
    }
  }

  switchMode(mode: Mode): void {
    if (mode === this.mode) {
      return;
    }
    this.mode = mode;
    if (mode === 'edit') {
      this.focusEditor();
    } else {
      this.blurEditor();
    }
  }

  // The code editor sits behind an @if on `config.editorHide`, so it can mount long after the
  // search term arrived, and it mounts as a fresh instance that knows nothing about the term.
  // Setter injection replays the retained term the moment the editor becomes available.
  @ViewChild(NotebookParagraphCodeEditorComponent, { static: false })
  set codeEditorComponent(component: NotebookParagraphCodeEditorComponent | undefined) {
    this.notebookParagraphCodeEditorComponent = component;
    component?.highlightMatches(this.searchTerm);
  }

  @ViewChild(NotebookParagraphCodeEditorComponent, { read: ElementRef })
  private codeEditorElement?: ElementRef<HTMLElement>;

  highlightMatches(searchText: string) {
    this.searchTerm = searchText;
    this.notebookParagraphCodeEditorComponent?.highlightMatches(searchText);
  }

  textChanged(text: string) {
    this.dirtyText = text;
    this.paragraph.text = text;
    if (this.dirtyText !== this.originalText) {
      if (this.collaborativeMode) {
        this.sendPatch();
      } else {
        this.startSaveTimer();
      }
    }
  }

  sendPatch() {
    const { patch, patches, originalText, baseChecksum, afterChecksum } = makeParagraphPatch(
      this.diffMatchPatch,
      this.originalText,
      this.dirtyText
    );
    this.originalText = originalText;
    this.recordOwnPatch(patches);
    this.messageService.patchParagraph(this.paragraph.id, this.note.id, patch, baseChecksum, afterChecksum);
  }

  startSaveTimer() {
    this.saveNoteTimer.emit();
  }

  @HostListener('focusin')
  onFocus() {
    this.selected.emit(this.paragraph.id);
  }

  focusEditor() {
    this.paragraph.focus = true;
    this.saveParagraph();
    this.cdr.markForCheck();
  }

  blurEditor() {
    this.paragraph.focus = false;
    this.saveParagraph();
    this.cdr.markForCheck();
  }

  onEditorFocus() {
    this.switchMode('edit');
  }

  onEditorBlur() {
    // Ignore events triggered by open the confirm box in edit mode
    if (!this.waitConfirmFromEdit) {
      this.switchMode('command');
    }
  }

  toggleEditorShow() {
    this.setEditorHide(!this.paragraph.config.editorHide);
    this.commitParagraph();
  }

  saveParagraph() {
    const dirtyText = this.paragraph.text;
    if (dirtyText === undefined || dirtyText === this.originalText) {
      return;
    }
    this.commitParagraph();
    this.originalText = dirtyText;
    this.dirtyText = undefined;
    this.cdr.markForCheck();
  }

  removeParagraph() {
    if (!this.isEntireNoteRunning) {
      if (this.note.paragraphs.length === 1) {
        this.nzModalService.warning({
          nzTitle: `Warning`,
          nzContent: `All the paragraphs can't be deleted`
        });
      } else {
        this.nzModalService
          .confirm({
            nzTitle: 'Delete Paragraph',
            nzContent: 'Do you want to delete this paragraph?',
            nzAutofocus: null,
            nzOnOk: () => true
          })
          .afterClose.pipe(takeUntil(this.destroy$))
          .subscribe(result => {
            // In the modal, clicking "Cancel" makes result undefined.
            // Clicking "OK" makes result defined and passes the condition below.
            if (result) {
              this.messageService.paragraphRemove(this.paragraph.id, this.note.id);
              this.cdr.markForCheck();
            }
          });
      }
    }
  }

  runAllAbove() {
    const index = this.note.paragraphs.findIndex(p => p.id === this.paragraph.id);
    const toRunParagraphs = this.note.paragraphs.filter((p, i) => i < index);

    const paragraphs = toRunParagraphs.map(p => ({
      id: p.id,
      title: p.title,
      paragraph: p.text,
      config: p.config,
      params: p.settings.params
    }));
    this.nzModalService
      .confirm({
        nzTitle: 'Run all above?',
        nzContent: 'Are you sure to run all above paragraphs?',
        nzOnOk: () => {
          this.messageService.runAllParagraphs(this.note.id, paragraphs);
        }
      })
      .afterClose.pipe(takeUntil(this.destroy$))
      .subscribe(() => {
        this.waitConfirmFromEdit = false;
        this.notebookParagraphCodeEditorComponent?.setRestorePosition();
      });
  }

  doubleClickParagraph() {
    if (!this.paragraph.config.editorSetting) {
      throw new Error('editorSetting is required');
    }
    if (this.paragraph.config.editorSetting.editOnDblClick && !this.revisionView) {
      this.paragraph.config.editorHide = false;
      this.paragraph.config.tableHide = true;
      this.focusEditor();
      this.cdr.detectChanges();
      this.notebookParagraphCodeEditorComponent?.setCursorPositionToEnd();
    }
  }

  runAllBelowAndCurrent() {
    const index = this.note.paragraphs.findIndex(p => p.id === this.paragraph.id);
    const toRunParagraphs = this.note.paragraphs.filter((p, i) => i >= index);

    const paragraphs = toRunParagraphs.map(p => ({
      id: p.id,
      title: p.title,
      paragraph: p.text,
      config: p.config,
      params: p.settings.params
    }));
    this.nzModalService
      .confirm({
        nzTitle: 'Run current and all below?',
        nzContent: 'Are you sure to run current and all below?',
        nzOnOk: () => {
          this.messageService.runAllParagraphs(this.note.id, paragraphs);
        }
      })
      .afterClose.pipe(takeUntil(this.destroy$))
      .subscribe(() => {
        this.waitConfirmFromEdit = false;
        this.notebookParagraphCodeEditorComponent?.setRestorePosition();
      });
  }

  cloneParagraph(position: string = 'below', newText?: string) {
    let newIndex = -1;
    for (let i = 0; i < this.note.paragraphs.length; i++) {
      if (this.note.paragraphs[i].id === this.paragraph.id) {
        // determine position of where to add new paragraph; default is below
        if (position === 'above') {
          newIndex = i;
        } else {
          newIndex = i + 1;
        }
        break;
      }
    }

    if (newIndex < 0 || newIndex > this.note.paragraphs.length) {
      return;
    }

    const config = this.paragraph.config;
    config.editorHide = false;

    this.messageService.copyParagraph(
      newIndex,
      this.paragraph.title,
      newText || this.paragraph.text,
      config,
      this.paragraph.settings.params
    );
  }

  runParagraphAfter(text: string) {
    if (!this.paragraph.config.editorSetting) {
      throw new Error('editorSetting is required');
    }
    this.originalText = text;
    this.dirtyText = undefined;

    if (this.paragraph.config.editorSetting.editOnDblClick) {
      this.setEditorHide(true);
      this.paragraph.config.tableHide = false;
      this.commitParagraph();
    } else if (this.editorSetting.isOutputHidden && !this.paragraph.config.editorSetting.editOnDblClick) {
      // %md/%angular repl make output to be hidden by default after running
      // so should open output if repl changed from %md/%angular to another
      this.setEditorHide(false);
      this.paragraph.config.tableHide = false;
      this.commitParagraph();
    }
    this.editorSetting.isOutputHidden = this.paragraph.config.editorSetting.editOnDblClick;
  }

  runParagraph(paragraphText?: string) {
    const text = paragraphText || this.paragraph.text;
    if (text && !this.isParagraphRunning) {
      if (!this.messageService.canSendImmediately) {
        // A queued run can be cancelled, so persist editor changes independently of it.
        this.saveParagraph();
      }
      this.runParagraphUsingBackendInterpreter(text);
      this.runParagraphAfter(text);
    }
  }

  insertParagraph(position: string) {
    if (this.revisionView) {
      return;
    }
    let newIndex = -1;
    for (let i = 0; i < this.note.paragraphs.length; i++) {
      if (this.note.paragraphs[i].id === this.paragraph.id) {
        // determine position of where to add new paragraph; default is below
        if (position === 'above') {
          newIndex = i;
        } else {
          newIndex = i + 1;
        }
        break;
      }
    }

    if (newIndex < 0 || newIndex > this.note.paragraphs.length) {
      return;
    }
    this.messageService.insertParagraph(newIndex);
    this.cdr.markForCheck();
  }

  setTitle(title: string) {
    this.paragraph.title = title;
    this.commitParagraph();
  }

  setEditorHide(editorHide: boolean) {
    if (editorHide && !this.paragraph.config.editorHide && this.select) {
      const editor = this.codeEditorElement?.nativeElement;
      if (editor?.contains(editor.ownerDocument.activeElement)) {
        this.getElement().focus({ preventScroll: true });
      }
    }
    this.paragraph.config.editorHide = editorHide;
    this.cdr.markForCheck();
  }

  editorHideChange(event: boolean) {
    this.setEditorHide(event);
    this.commitParagraph();
  }

  setTitleShow(titleShow: boolean) {
    this.paragraph.config.title = titleShow;
    this.cdr.markForCheck();
  }

  titleShowChange(event: boolean) {
    this.setTitleShow(event);
    this.commitParagraph();
  }

  setEnabled(enabled: boolean) {
    this.paragraph.config.enabled = enabled;
    this.cdr.markForCheck();
  }

  enabledChange(event: boolean) {
    this.setEnabled(event);
    this.commitParagraph();
  }

  setTableHide(tableHide: boolean) {
    this.paragraph.config.tableHide = tableHide;
    this.cdr.markForCheck();
  }

  tableHideChange(event: boolean) {
    this.setTableHide(event);
    this.commitParagraph();
  }

  setRunOnSelection(runOnSelection: boolean) {
    this.paragraph.config.runOnSelectionChange = runOnSelection;
    this.cdr.markForCheck();
  }

  runOnSelectionChange(event: boolean) {
    this.setRunOnSelection(event);
    this.commitParagraph();
  }

  setShowLineNumbers(showLineNumbers: boolean) {
    this.paragraph.config.lineNumbers = showLineNumbers;
    this.cdr.markForCheck();
  }

  showLineNumbersChange(event: boolean) {
    this.setShowLineNumbers(event);
    this.commitParagraph();
  }

  colWidthChange(colWidth: number, needCommit: boolean, updateResult = true) {
    this.paragraph.config.colWidth = colWidth;
    this.changeColWidth(needCommit, updateResult);
  }

  fontSizeChange(fontSize: number) {
    this.paragraph.config.fontSize = fontSize;
    this.commitParagraph();
  }

  commitParagraph() {
    const {
      id,
      title,
      text,
      config,
      settings: { params }
    } = this.paragraph;
    const queued = !this.messageService.canSendImmediately;
    // A queued commit can be stale even when the editor was not in collaborative mode.
    const baseChecksum = queued || this.collaborativeMode ? textChecksum(this.originalText ?? '') : undefined;
    const msgId = this.messageService.commitParagraph(id, title, text, config, params, this.note.id, baseChecksum);
    this.trackParagraphSave(msgId, baseChecksum !== undefined);
    if (queued && text !== undefined && text !== this.originalText) {
      // The next queued commit follows this one, including commits from settings controls.
      this.offlineDrafts.confirmQueuedSave(this.note, id, text);
      this.originalText = text;
      this.dirtyText = undefined;
    }
    this.cdr.markForCheck();
  }

  moveParagraphUp() {
    const newIndex = this.note.paragraphs.findIndex(p => p.id === this.paragraph.id) - 1;
    if (newIndex < 0 || newIndex >= this.note.paragraphs.length) {
      return;
    }
    this.messageService.moveParagraph(this.paragraph.id, newIndex);
  }

  moveParagraphDown() {
    const newIndex = this.note.paragraphs.findIndex(p => p.id === this.paragraph.id) + 1;
    if (newIndex < 0 || newIndex >= this.note.paragraphs.length) {
      return;
    }
    this.messageService.moveParagraph(this.paragraph.id, newIndex);
  }

  clearParagraphOutput() {
    if (!this.isEntireNoteRunning) {
      this.messageService.paragraphClearOutput(this.paragraph.id);
    }
  }

  changeColWidth(needCommit: boolean, updateResult = true) {
    if (needCommit) {
      this.commitParagraph();
    }
    if (this.notebookParagraphCodeEditorComponent) {
      this.notebookParagraphCodeEditorComponent.layout();
    }

    if (updateResult) {
      this.notebookParagraphResultComponents.forEach(comp => {
        comp.setGraphConfig();
      });
    }
  }

  onSizeChange(resize: NzResizeEvent) {
    this.paragraph.config.colWidth = resize.col;
    this.changeColWidth(true, false);
    this.cdr.markForCheck();
  }

  onConfigChange(configResult: ParagraphConfigResult, index: number) {
    if (!this.paragraph.config.results) {
      throw new Error('paragraph.config.results is required');
    }
    this.paragraph.config.results[index] = configResult;
    this.commitParagraph();
  }

  openSingleParagraph(paragraphId: string): void {
    const noteId = this.note.id;
    const redirectToUrl = `${location.protocol}//${location.host}${location.pathname}#/notebook/${noteId}/paragraph/${paragraphId}`;
    window.open(redirectToUrl);
  }

  trackByIndexFn(index: number) {
    return index;
  }

  constructor(
    public messageService: MessageService,
    private host: ElementRef,
    private noteVarShareService: NoteVarShareService,
    private nzModalService: NzModalService,
    private shortcutService: ShortcutService,
    private readonly offlineDrafts: OfflineParagraphDraftService,
    noteStatusService: NoteStatusService,
    cdr: ChangeDetectorRef,
    ngZService: NgZService
  ) {
    super(messageService, noteStatusService, ngZService, cdr);
    this.keyBinderService = new KeyBinder(this.destroy$, this.host, this.shortcutService);
  }

  private handleKeyEvent(action: ParagraphActions, event: NullableKeyboardEvent) {
    const target = (event?.target || null) as HTMLElement | null;

    // Skip handling shortcut if focused element is an input (by Dynamic form)
    if (target?.tagName === 'INPUT') {
      return; // ignore shortcut to make input work
    }

    const handlerFn = this[ParagraphActionToHandlerName[action] as keyof AngularKeyboardEventHandler];
    if (!handlerFn) {
      return;
    }
    event?.preventDefault();
    handlerFn.call(this);
  }

  initKeyBindingsOnMonaco(editor: MonacoEditor.IStandaloneCodeEditor) {
    this.keyBinderService.initKeyBindingsOnMonaco(editor);
  }

  ngOnInit() {
    this.keyBinderService.initKeyBindingsOnAngular();
    this.keyBinderService
      .keyEvent()
      .pipe(takeUntil(this.destroy$))
      .subscribe(event => {
        this.handleKeyEvent(event.action, event.event);
        this.notebookParagraphCodeEditorComponent?.handleKeyEvent(event.action);
      });
    this.setParagraphSnapshot(this.paragraph);
    this.originalText = this.paragraph.text;
    this.isEntireNoteRunning = this.noteStatusService.isEntireNoteRunning(this.note);
    this.isParagraphRunning = this.noteStatusService.isParagraphRunning(this.paragraph);
    this.noteVarShareService.set(`${this.paragraph.id}_paragraphScope`, this);
    this.initializeDefault(this.paragraph.config, this.paragraph.settings);
    this.angularContextManager
      .runParagraphAction()
      .pipe(takeUntil(this.destroy$))
      .subscribe(id => {
        if (id === this.paragraph.id) {
          this.runParagraph();
        }
      });
    this.angularContextManager
      .contextChanged()
      .pipe(takeUntil(this.destroy$))
      .subscribe(change => {
        if (change.noteId === this.note.id && change.paragraphId === this.paragraph.id && change.emit) {
          if (change.set) {
            if (change.binding?.interpreterGroupId !== undefined) {
              this.messageService.angularObjectUpdate(
                this.note.id,
                change.binding.paragraphId,
                change.key,
                change.value,
                change.binding.interpreterGroupId
              );
            } else {
              this.messageService.angularObjectClientBind(this.note.id, change.key, change.value, change.paragraphId);
            }
          } else {
            this.messageService.angularObjectClientUnbind(this.note.id, change.key, change.paragraphId);
          }
        }
      });
  }

  scrollIfNeeded(): void {
    if (this.scrolled && this.host.nativeElement) {
      setTimeout(() => {
        this.host.nativeElement.scrollIntoView();
      });
    }
  }

  handleRun() {
    this.runParagraph();
  }

  handleRunAbove() {
    this.waitConfirmFromEdit = true;
    this.runAllAbove();
  }

  handleRunBelow() {
    this.waitConfirmFromEdit = true;
    this.runAllBelowAndCurrent();
  }

  handleCancel() {
    this.cancelParagraph();
  }

  handleDelete() {
    this.removeParagraph();
  }

  handleInsertAbove() {
    this.insertParagraph('above');
  }

  handleInsertBelow() {
    this.insertParagraph('below');
  }

  handleInsertCopyOfParagraphBelow() {
    this.cloneParagraph('below');
  }

  handleMoveParagraphUp() {
    this.moveParagraphUp();
  }

  handleMoveParagraphDown() {
    this.moveParagraphDown();
  }

  handleSwitchEnable() {
    this.paragraph.config.enabled = !this.paragraph.config.enabled;
    this.commitParagraph();
  }

  handleSwitchOutputShow() {
    this.setTableHide(!this.paragraph.config.tableHide);
    this.commitParagraph();
  }

  handleSwitchLineNumber() {
    this.paragraph.config.lineNumbers = !this.paragraph.config.lineNumbers;
    this.commitParagraph();
  }

  handleSwitchTitleShow() {
    this.paragraph.config.title = !this.paragraph.config.title;
    this.commitParagraph();
  }

  handleClear() {
    this.clearParagraphOutput();
  }

  handleLink() {
    this.openSingleParagraph(this.paragraph.id);
  }

  handleReduceWidth() {
    if (!this.paragraph.config.colWidth) {
      throw new Error('colWidth is required');
    }
    this.paragraph.config.colWidth = Math.max(1, this.paragraph.config.colWidth - 1);
    this.cdr.markForCheck();
    this.changeColWidth(true);
  }

  handleIncreaseWidth() {
    if (!this.paragraph.config.colWidth) {
      throw new Error('colWidth is required');
    }
    this.paragraph.config.colWidth = Math.min(12, this.paragraph.config.colWidth + 1);
    this.cdr.markForCheck();
    this.changeColWidth(true);
  }

  handleFindInCode() {
    this.openSearchMenu.emit();
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes.paragraph || changes.note) {
      this.setParagraphSnapshot(this.paragraph);
    }
    const { index, select, scrolled } = changes;
    if (
      (index && index.currentValue !== index.previousValue && this.select) ||
      (select && select.currentValue === true && select.previousValue !== true)
    ) {
      setTimeout(() => {
        const host = this.getElement();
        if (this.mode === 'command' && this.select && host && !host.contains(document.activeElement)) {
          host.focus();
        }
      });
    }
    if (scrolled) {
      this.scrollIfNeeded();
    }
  }

  getElement(): HTMLElement {
    return this.host && this.host.nativeElement;
  }

  ngAfterViewInit(): void {
    this.scrollIfNeeded();
  }

  ngOnDestroy(): void {
    super.ngOnDestroy();
    this.destroy$.next();
    this.destroy$.complete();
  }
}
