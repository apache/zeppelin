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

import { BehaviorSubject, NEVER, Subject } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { ElementRef, QueryList, type ChangeDetectorRef } from '@angular/core';
import type { Title } from '@angular/platform-browser';
import { convertToParamMap, type ActivatedRoute, type Router } from '@angular/router';
import type { NzModalService } from 'ng-zorro-antd/modal';
import { OP, type MessageReceiveDataTypeMap, type WebSocketMessage } from '@zeppelin/sdk';

import type {
  MessageService,
  NoteStatusService,
  NoteVarShareService,
  ReactFeatureService,
  SecurityService,
  ShortcutService,
  ThemeService,
  TicketService
} from '@zeppelin/services';
import { NgZService } from '../../../services/ng-z.service';
import type { AssistantHostComponent } from './assistant/assistant-host.component';
import type { NotebookParagraphComponent } from './paragraph/paragraph.component';

vi.mock('./paragraph/paragraph.component', () => ({
  NotebookParagraphComponent: class NotebookParagraphComponent {}
}));

import { NotebookComponent } from './notebook.component';

const createNote = (): NonNullable<MessageReceiveDataTypeMap[OP.NOTE]['note']> => ({
  id: 'note-b',
  name: 'Notebook',
  path: '/Notebook',
  defaultInterpreterGroup: 'spark',
  paragraphs: [],
  noteParams: {},
  noteForms: {},
  angularObjects: {},
  config: {
    releaseresource: false,
    isZeppelinNotebookCronEnable: false,
    looknfeel: 'default',
    personalizedMode: 'false'
  },
  info: {}
});

const createComponent = () => {
  const messageService = {
    receive: vi.fn(() => NEVER),
    receiveEnvelope: vi.fn(() => NEVER),
    consumeLocalAddFocusMsgId: vi.fn(() => false),
    getInterpreterBindings: vi.fn(),
    getNote: vi.fn(() => 'live-get-msg'),
    noteRevision: vi.fn(() => 'revision-msg'),
    listRevisionHistory: vi.fn(),
    connectedStatus: true,
    connectedStatus$: new Subject<boolean>()
  };

  const router = {
    navigate: vi.fn(() => Promise.resolve(true))
  } as unknown as Router;
  const ngZService = new NgZService();
  const routeParams: Record<string, string> = { noteId: 'note-b' };
  const params = new BehaviorSubject({ ...routeParams });
  const queryParamMap = new BehaviorSubject(convertToParamMap({}));

  const component = new NotebookComponent(
    messageService as unknown as MessageService,
    ngZService,
    {
      params,
      queryParamMap,
      snapshot: {
        params: routeParams,
        queryParamMap: queryParamMap.value
      }
    } as unknown as ActivatedRoute,
    {
      markForCheck: vi.fn()
    } as unknown as ChangeDetectorRef,
    {} as NoteStatusService,
    { clear: vi.fn() } as unknown as NoteVarShareService,
    {} as TicketService,
    { getPermissions: () => NEVER } as unknown as SecurityService,
    router,
    { setTitle: vi.fn() } as unknown as Title,
    { updateMonacoTheme: vi.fn() } as unknown as ThemeService,
    {
      isEnabled: (feature, map) => map?.get(feature === 'assistantPanel' ? 'reactAssistant' : 'reactFooter') === 'true'
    } as ReactFeatureService
  );

  return {
    component,
    router,
    messageService,
    ngZService,
    routeParams,
    params,
    queryParamMap
  };
};

afterEach(() => {
  vi.restoreAllMocks();
});

describe('NotebookComponent', () => {
  it('groups live-note history with the GET_NOTE msgId', () => {
    const { component, messageService } = createComponent();

    component.ngOnInit();

    expect(messageService.getNote).toHaveBeenCalledWith('note-b');
    expect(messageService.listRevisionHistory).toHaveBeenCalledWith('note-b', 'live-get-msg');
    component.ngOnDestroy();
  });

  it('groups revision-view history with the NOTE_REVISION msgId', () => {
    const { component, messageService, params, routeParams } = createComponent();
    routeParams.revisionId = 'revision-1';
    params.next({ ...routeParams });

    component.ngOnInit();

    expect(messageService.noteRevision).toHaveBeenCalledWith('note-b', 'revision-1');
    expect(messageService.listRevisionHistory).toHaveBeenCalledWith('note-b', 'revision-msg');
    component.ngOnDestroy();
  });

  it('ignores stale interpreter bindings replies', () => {
    const { component } = createComponent();

    const originalBindings = [{ id: 'existing', name: 'Existing', selected: true, interpreters: [] }];
    component.interpreterBindings = originalBindings;

    const data: MessageReceiveDataTypeMap[OP.INTERPRETER_BINDINGS] = {
      noteId: 'note-a',
      interpreterBindings: [{ id: 'stale', name: 'Stale', selected: false, interpreters: [] }]
    };

    component.loadInterpreterBindings(data);

    expect(component.interpreterBindings).toBe(originalBindings);
  });

  it('ignores stale revision history replies', () => {
    const { component } = createComponent();

    const originalRevisions = [{ id: 'Head', message: 'Head' }];
    component.noteRevisions = originalRevisions;
    component.currentRevision = 'Head';

    const data: MessageReceiveDataTypeMap[OP.LIST_REVISION_HISTORY] = {
      noteId: 'note-a',
      revisionList: [{ id: 'rev-1', message: 'stale revision' }]
    };

    component.listRevisionHistory(data);

    expect(component.noteRevisions).toBe(originalRevisions);
    expect(component.currentRevision).toBe('Head');
  });

  it('ignores stale set note revision replies', () => {
    const { component, router } = createComponent();

    const data: MessageReceiveDataTypeMap[OP.SET_NOTE_REVISION] = {
      noteId: 'note-a',
      status: true
    };

    component.setNoteRevision(data);

    expect(router.navigate).not.toHaveBeenCalled();
  });

  it('applies interpreter bindings for the active note', () => {
    const { component } = createComponent();

    const data: MessageReceiveDataTypeMap[OP.INTERPRETER_BINDINGS] = {
      noteId: 'note-b',
      interpreterBindings: [{ id: 'current', name: 'Current', selected: true, interpreters: [] }]
    };

    component.loadInterpreterBindings(data);

    expect(component.interpreterBindings).toEqual([
      { id: 'current', name: 'Current', selected: true, interpreters: [] }
    ]);
  });

  it('applies revision history for the active note', () => {
    const { component } = createComponent();

    const data: MessageReceiveDataTypeMap[OP.LIST_REVISION_HISTORY] = {
      noteId: 'note-b',
      revisionList: [{ id: 'rev-1', message: 'current revision' }]
    };

    component.listRevisionHistory(data);

    expect(component.noteRevisions).toEqual([
      { id: 'Head', message: 'Head' },
      { id: 'rev-1', message: 'current revision' }
    ]);

    expect(component.currentRevision).toBe('Head');
  });

  it('navigates after setting a revision for the active note', () => {
    const { component, router } = createComponent();

    const data: MessageReceiveDataTypeMap[OP.SET_NOTE_REVISION] = {
      noteId: 'note-b',
      status: true
    };

    component.setNoteRevision(data);

    expect(router.navigate).toHaveBeenCalledWith(['/notebook', 'note-b']);
  });

  it('uses the paragraph added envelope msgId for local focus', () => {
    const { component, messageService } = createComponent();

    component.note = createNote();

    const message: WebSocketMessage<MessageReceiveDataTypeMap, OP.PARAGRAPH_ADDED> = {
      op: OP.PARAGRAPH_ADDED,
      msgId: 'local-add-msg',
      data: {
        index: 0,
        paragraph: {
          id: 'paragraph-1'
        } as MessageReceiveDataTypeMap[OP.PARAGRAPH_ADDED]['paragraph']
      }
    };

    const focusEditor = vi.fn();
    const setRestorePosition = vi.fn();
    component.listOfNotebookParagraphComponent = new QueryList<NotebookParagraphComponent>();
    messageService.consumeLocalAddFocusMsgId.mockReturnValue(true);
    vi.useFakeTimers();
    try {
      component.addParagraph(message);
      component.listOfNotebookParagraphComponent.reset([
        {
          paragraph: message.data!.paragraph,
          focusEditor,
          notebookParagraphCodeEditorComponent: { setRestorePosition }
        } as unknown as NotebookParagraphComponent
      ]);
      vi.runOnlyPendingTimers();
      expect(messageService.consumeLocalAddFocusMsgId).toHaveBeenCalledWith('local-add-msg');
      expect(focusEditor).toHaveBeenCalledOnce();
      expect(setRestorePosition).toHaveBeenCalledOnce();
    } finally {
      vi.useRealTimers();
    }
  });

  it('does not refocus the first paragraph when note metadata changes', () => {
    const { component } = createComponent();
    const note = createNote();
    note.paragraphs = [{ id: 'A', focus: false } as (typeof note.paragraphs)[number]];
    component.note = note;
    component.noteUpdated({ name: 'Renamed', config: note.config, info: note.info });
    expect(note.name).toBe('Renamed');
    expect(note.paragraphs[0].focus).toBe(false);
  });

  it('retains the active editor and its unsaved text when a NOTE adds another paragraph', async () => {
    const { component, messageService, ngZService } = createComponent();
    const { NotebookParagraphComponent } = await vi.importActual<typeof import('./paragraph/paragraph.component')>(
      './paragraph/paragraph.component'
    );
    const makeNote = (text: string) =>
      ({
        ...createNote(),
        paragraphs: ['first', text].map((value, index) => ({
          id: String(index),
          text: value,
          config: {},
          settings: { params: {}, forms: {} }
        }))
      }) as NonNullable<typeof component.note>;
    const initial = makeNote('saved');
    component.getNote({ op: OP.NOTE, msgId: 'initial-read', data: { note: initial } });
    expect(initial.paragraphs[0].focus).toBe(true);

    const editor = new NotebookParagraphComponent(
      messageService as unknown as MessageService,
      new ElementRef(document.createElement('div')),
      {} as NoteVarShareService,
      {} as NzModalService,
      {} as ShortcutService,
      { isParagraphRunning: () => false } as unknown as NoteStatusService,
      { markForCheck: vi.fn() } as unknown as ChangeDetectorRef,
      ngZService
    );
    editor.notebookParagraphResultComponents = new QueryList();
    editor.note = initial;
    editor.paragraph = initial.paragraphs[1];
    editor.originalText = 'saved';
    editor.paragraph.focus = true;
    const commit = vi.spyOn(editor, 'commitParagraph');
    editor.textChanged('draft');
    component.listOfNotebookParagraphComponent = new QueryList<NotebookParagraphComponent>();
    component.listOfNotebookParagraphComponent.reset([editor]);

    const update = makeNote('saved');
    const added = { ...update.paragraphs[0], id: 'new', text: 'added' };
    update.paragraphs.unshift(added);
    component.getNote({ op: OP.NOTE, data: { note: update } });

    expect(component.note?.paragraphs[0].focus).toBeFalsy();
    expect(component.note?.paragraphs[2]).toBe(editor.paragraph);
    expect(editor.paragraph.text).toBe('draft');
    expect(editor.paragraph.focus).toBe(true);
    expect(editor.dirtyText).toBe('draft');

    component.getNote({ op: OP.NOTE, data: { note: makeNote('remote') } });
    expect(editor.paragraph.text).toBe('remote');
    expect(editor.originalText).toBe('remote');
    expect(editor.dirtyText).toBeUndefined();
    const read = makeNote('reloaded');
    component.getNote({ op: OP.NOTE, msgId: 'reload', data: { note: read } });
    expect(component.note).toBe(read);
    expect(read.paragraphs[0].focus).toBe(true);
    expect(commit).not.toHaveBeenCalled();
    editor.ngOnDestroy();
  });

  it('clears models missing from a reconnected NOTE snapshot without disconnecting existing outputs', () => {
    const { component, ngZService } = createComponent();
    const note = {
      id: 'note-b',
      name: 'Notebook',
      config: {},
      paragraphs: [{ id: 'A', config: {} }]
    } as NonNullable<MessageReceiveDataTypeMap[OP.NOTE]['note']>;
    component.note = note;
    ngZService.registerParagraphBindings(note.id, 'A');
    const context: Record<string, unknown> = {};
    ngZService.bindParagraphContext('A', context);
    const binding = { noteId: note.id, paragraphId: null, interpreterGroupId: 'spark' };
    ngZService.setContextValue('controlValue', 'deleted-while-disconnected', 'A', false, binding);

    component.getNote({ op: OP.NOTE, data: { note } });
    expect(context.controlValue).toBe('deleted-while-disconnected');

    component.getNote({ op: OP.NOTE, msgId: 'reload-read', data: { note } });

    expect(context.controlValue).toBeUndefined();
    ngZService.setContextValue('currentValue', 'replayed', 'A', false, binding);
    expect(context.currentValue).toBe('replayed');
    expect(context.controlValue).toBeUndefined();
  });

  it('cleans up removed paragraph state when a revision replaces the notebook snapshot', () => {
    const { component, ngZService } = createComponent();
    component.note = {
      id: 'note-b',
      config: {},
      paragraphs: [{ id: 'removed', config: {} }]
    } as NonNullable<typeof component.note>;
    ngZService.registerParagraphBindings('note-b', 'removed');
    ngZService.setContextValue('localValue', 'old-paragraph', 'removed');

    component.getNoteRevision({
      noteId: 'note-b',
      revisionId: 'r1',
      note: { ...component.note, paragraphs: [] }
    });

    ngZService.registerParagraphBindings('note-b', 'removed');
    const context: Record<string, unknown> = {};
    ngZService.bindParagraphContext('removed', context);
    expect(context.localValue).toBeUndefined();
  });

  it('releases bindings outside the visible snapshot when switching a single-paragraph route', () => {
    const { component, ngZService, routeParams } = createComponent();
    const note = {
      id: 'note-b',
      name: 'Notebook',
      config: {},
      paragraphs: [
        { id: 'A', config: {} },
        { id: 'B', config: {} }
      ]
    } as NonNullable<typeof component.note>;
    component.note = { ...note, paragraphs: [note.paragraphs[0]] };
    ngZService.registerParagraphBindings(note.id, 'A');
    ngZService.setContextValue('privateValue', 'previous-output', 'A');
    routeParams.paragraphId = 'B';

    component.getNote({ op: OP.NOTE, msgId: 'single-paragraph-read', data: { note } });

    expect(component.note?.paragraphs.map(paragraph => paragraph.id)).toEqual(['B']);
    const staleOutput: Record<string, unknown> = {};
    ngZService.bindParagraphContext('A', staleOutput);
    ngZService.setContextValue('privateValue', 'late-old-output', 'A');
    expect(staleOutput.privateValue).toBeUndefined();
  });

  it('keeps a revision and its forms intact until returning to the live note', () => {
    const { component } = createComponent();
    const snapshot = {
      id: 'note-b',
      name: 'Notebook',
      config: {},
      paragraphs: [{ id: 'A', config: {}, text: 'saved' }]
    } as NonNullable<typeof component.note>;
    snapshot.noteParams = { city: 'London' };
    const live = { ...snapshot, paragraphs: [...snapshot.paragraphs, { ...snapshot.paragraphs[0], id: 'B' }] };
    const formsData = { forms: {}, params: { city: 'Paris' } };

    component.revisionView = true;
    component.getNoteRevision({ noteId: snapshot.id, revisionId: 'r1', note: snapshot });
    component.saveNoteForms({ formsData });
    component.getNote({ op: OP.NOTE, data: { note: live } });

    expect(component.note).toBe(snapshot);
    expect(component.note?.noteParams).toEqual({ city: 'London' });

    component.revisionView = false;
    component.getNote({ op: OP.NOTE, data: { note: live } });
    component.saveNoteForms({ formsData });
    expect(component.note).toBe(live);
    expect(component.note?.noteParams).toEqual({ city: 'Paris' });
  });

  it('preserves bindings while viewing a revision and reconciles them only on a live read', () => {
    const { component, ngZService } = createComponent();
    const note = {
      id: 'note-b',
      name: 'Notebook',
      config: {},
      paragraphs: [{ id: 'A', config: {} }]
    } as NonNullable<typeof component.note>;
    component.note = note;
    ngZService.registerParagraphBindings(note.id, 'A');
    const context: Record<string, unknown> = {};
    const release = ngZService.bindParagraphContext('A', context);
    const binding = { noteId: note.id, paragraphId: null, interpreterGroupId: 'spark' };
    ngZService.setContextValue('controlValue', 'before-revision', 'A', false, binding);
    ngZService.setContextValue('localValue', 'client-local', 'A');

    component.getNoteRevision({ noteId: note.id, revisionId: 'r1', note });

    expect(context.controlValue).toBe('before-revision');
    expect(context.localValue).toBe('client-local');
    release();
    const recreatedOutput: Record<string, unknown> = {};
    ngZService.bindParagraphContext('A', recreatedOutput);
    expect(recreatedOutput.controlValue).toBe('before-revision');
    expect(recreatedOutput.localValue).toBe('client-local');

    component.getNote({ op: OP.NOTE, msgId: 'return-to-live', data: { note } });

    expect(recreatedOutput.controlValue).toBeUndefined();
    expect(recreatedOutput.localValue).toBeUndefined();
    ngZService.setContextValue('controlValue', 'live-model', 'A', false, binding);
    expect(recreatedOutput.controlValue).toBe('live-model');
  });

  it('selects referenced paragraphs and reissues scrolling when the same paragraph is activated again', () => {
    const { component, router } = createComponent();
    component.note = {
      id: 'note-b',
      config: {},
      paragraphs: [{ id: 'A', config: {} }]
    } as NonNullable<typeof component.note>;
    const scrollIfNeeded = vi.fn();
    component.listOfNotebookParagraphComponent = new QueryList<NotebookParagraphComponent>();
    component.listOfNotebookParagraphComponent.reset([
      { paragraph: { id: 'A' }, scrollIfNeeded } as unknown as NotebookParagraphComponent
    ]);
    component.openAssistantParagraph('A');
    expect(component.selectId).toBe('A');
    expect(component.scrolledId).toBe('A');
    expect(scrollIfNeeded).not.toHaveBeenCalled();
    component.openAssistantParagraph('A');
    expect(scrollIfNeeded).toHaveBeenCalledOnce();
    component.openAssistantParagraph('missing');
    expect(component.selectId).toBe('A');
    expect(router.navigate).not.toHaveBeenCalled();
  });

  it('retires the assistant before the next route note loads and ignores old NOTE replies', () => {
    const { component, params, routeParams, messageService } = createComponent();
    const oldNote = createNote();
    component.note = oldNote;
    const retire = vi.fn();
    component.assistantHost = { retire } as unknown as AssistantHostComponent;
    component.ngOnInit();
    routeParams.noteId = 'note-c';
    params.next({ ...routeParams });
    expect(retire).toHaveBeenCalledOnce();
    expect(component.note).toBeUndefined();
    expect(messageService.getNote).toHaveBeenLastCalledWith('note-c');
    component.getNote({ op: OP.NOTE, data: { note: oldNote } });
    expect(component.note).toBeUndefined();
    component.ngOnDestroy();
  });
});
