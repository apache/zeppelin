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

import { ChangeDetectorRef, NO_ERRORS_SCHEMA, provideZoneChangeDetection } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { FormsModule } from '@angular/forms';
import { NZ_MODAL_DATA, NzModalRef } from 'ng-zorro-antd/modal';
import { EMPTY, Subject } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { InterpreterItem, Note, NotesInfo, OP } from '@zeppelin/sdk';
import { MessageService, NoteListService } from '@zeppelin/services';

import { NoteCreateComponent } from './note-create.component';
import template from './note-create.component.html?raw';

const interpreter = (name: string): InterpreterItem => ({
  id: name,
  name,
  group: name,
  properties: {},
  status: 'READY',
  interpreterGroup: [],
  dependencies: [],
  option: {
    remote: true,
    port: -1,
    isExistingProcess: false,
    setPermission: false,
    owners: [],
    isUserImpersonate: false
  }
});

const sourceNote = (path: string): NonNullable<Note['note']> => ({
  id: 'source-note',
  name: path.slice(path.lastIndexOf('/') + 1),
  path,
  paragraphs: [],
  defaultInterpreterGroup: 'spark',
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

const createComponent = (notePaths: string[] = [], data: ConstructorParameters<typeof NoteCreateComponent>[4] = {}) => {
  const markForCheck = vi.fn();
  const notes = notePaths.map((path, index) => ({ path, id: String(index) }));
  const notesInfo = new Subject<NotesInfo>();
  const listNodes = vi.fn();
  const cloneNote = vi.fn();
  const component = new NoteCreateComponent(
    {
      receive: (op: OP) => (op === OP.NOTES_INFO ? notesInfo : EMPTY),
      listNodes,
      cloneNote,
      getInterpreterSettings: vi.fn()
    } as unknown as MessageService,
    { markForCheck } as unknown as ChangeDetectorRef,
    { notes: { flatList: notes } } as unknown as NoteListService,
    {} as NzModalRef,
    data
  );
  return { component, markForCheck, notesInfo, listNodes, cloneNote };
};

describe('NoteCreateComponent', () => {
  let component: NoteCreateComponent;

  afterEach(() => component?.ngOnDestroy());

  it('leaves the default unset when no interpreters are available', () => {
    const fixture = createComponent();
    component = fixture.component;

    component.getInterpreterSettings({ interpreterSettings: [] });

    expect(component.defaultInterpreter).toBeUndefined();
    expect(fixture.markForCheck).toHaveBeenCalled();
  });

  it('selects the first available interpreter', () => {
    ({ component } = createComponent());

    component.getInterpreterSettings({ interpreterSettings: [interpreter('spark'), interpreter('python')] });

    expect(component.defaultInterpreter).toBe('spark');
  });

  it('clears an unavailable selection and selects from a later nonempty response', () => {
    ({ component } = createComponent());
    component.getInterpreterSettings({ interpreterSettings: [interpreter('spark')] });

    component.getInterpreterSettings({ interpreterSettings: [] });

    expect(component.defaultInterpreter).toBeUndefined();

    component.getInterpreterSettings({ interpreterSettings: [interpreter('python')] });

    expect(component.defaultInterpreter).toBe('python');
  });

  describe('new note naming', () => {
    it.each([
      { path: '', expected: 'Untitled Note 1' },
      { path: '/Projects/Reports', expected: '/Projects/Reports/Untitled Note 1' }
    ])('initializes the note name for path "$path"', ({ path, expected }) => {
      ({ component } = createComponent([], { path }));

      component.ngOnInit();

      expect(component.noteName).toBe(expected);
    });

    it('uses the highest existing note number regardless of list order', () => {
      ({ component } = createComponent(
        ['/Untitled Note 8', '/Untitled Note 2', '/Untitled Note 5', '/Other 99', '/Untitled Note 20 draft'],
        { path: '' }
      ));

      component.ngOnInit();

      expect(component.noteName).toBe('Untitled Note 9');
    });
  });

  describe('clone note naming', () => {
    it('adds a copy suffix to an unnumbered source name', () => {
      ({ component } = createComponent(['/Sales 2025', '/Sales 2025 1'], { cloneNote: sourceNote('/Sales 2025') }));

      component.ngOnInit();

      expect(component.noteName).toBe('Sales 2025 (1)');
    });

    it('counts only "(n)" copies in the source folder', () => {
      ({ component } = createComponent(
        [
          '/team/Sales Report',
          '/team/Sales Report (10)',
          '/team/Sales Report (20) draft',
          '/team/Sales Report 30',
          '/other/Sales Report (40)'
        ],
        { cloneNote: sourceNote('/team/Sales Report') }
      ));

      component.ngOnInit();

      expect(component.noteName).toBe('/team/Sales Report (11)');
    });

    it('can clone with the default name before any note list reply', () => {
      const fixture = createComponent([], { cloneNote: sourceNote('/team/Report') });
      component = fixture.component;

      component.ngOnInit();
      component.createNote();

      expect(fixture.listNodes).toHaveBeenCalledOnce();
      expect(component.noteName).toBe('/team/Report (1)');
      expect(fixture.cloneNote).toHaveBeenCalledWith('source-note', '/team/Report (1)');
    });

    it('refreshes an untouched cached suggestion from the note list reply', () => {
      const fixture = createComponent(['/team/Report (1)'], { cloneNote: sourceNote('/team/Report') });
      component = fixture.component;

      component.ngOnInit();
      expect(component.noteName).toBe('/team/Report (2)');

      fixture.notesInfo.next({ notes: [{ id: 'copy', path: '/team/Report (4)' }] });

      expect(component.noteName).toBe('/team/Report (5)');
      expect(fixture.markForCheck).toHaveBeenCalled();
    });

    it.each(['/team/Custom', '/team/Report (1)'])('preserves the edited name "%s" after the reply', typedName => {
      const fixture = createComponent([], { cloneNote: sourceNote('/team/Report') });
      component = fixture.component;
      component.ngOnInit();

      component.setNoteName(typedName);
      fixture.notesInfo.next({ notes: [{ id: 'copy', path: '/team/Report (4)' }] });

      expect(component.noteName).toBe(typedName);
    });

    it('clones a trashed note into its original folder', () => {
      ({ component } = createComponent(['/~Trash/team/Report (9)', '/team/Report (2)'], {
        cloneNote: sourceNote('/~Trash/team/Report')
      }));

      component.ngOnInit();

      expect(component.noteName).toBe('/team/Report (3)');
    });

    it('increments past existing copies without appending a second suffix', () => {
      ({ component } = createComponent(
        ['/Sales Report (17)', '/Sales Report (12)', '/Sales Report (4)', '/Other (99)'],
        { cloneNote: sourceNote('/Sales Report (12)') }
      ));

      component.ngOnInit();

      expect(component.noteName).toBe('Sales Report (18)');
    });

    it('keeps regex metacharacters in source names literal', () => {
      ({ component } = createComponent(
        ['/Revenue (USD)', '/Revenue (USD) (2)', '/Revenue (USD) (4)', '/Revenue USD (9)'],
        { cloneNote: sourceNote('/Revenue (USD) (2)') }
      ));

      component.ngOnInit();

      expect(component.noteName).toBe('Revenue (USD) (5)');
    });
  });
});

describe('NoteCreateComponent clone dialog (TestBed)', () => {
  it('enables Clone before the reply and keeps the input text after a late reply', async () => {
    const notesInfo = new Subject<NotesInfo>();
    await TestBed.configureTestingModule({
      declarations: [NoteCreateComponent],
      imports: [FormsModule],
      providers: [
        provideZoneChangeDetection(),
        { provide: NZ_MODAL_DATA, useValue: { cloneNote: sourceNote('/team/Report') } },
        { provide: NzModalRef, useValue: {} },
        { provide: NoteListService, useValue: { notes: { flatList: [] } } },
        {
          provide: MessageService,
          useValue: { receive: (op: OP) => (op === OP.NOTES_INFO ? notesInfo : EMPTY), listNodes: vi.fn() }
        }
      ],
      schemas: [NO_ERRORS_SCHEMA]
    })
      .overrideComponent(NoteCreateComponent, { set: { template, templateUrl: undefined, styles: [], styleUrls: [] } })
      .compileComponents();

    const fixture = TestBed.createComponent(NoteCreateComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    const element = fixture.nativeElement as HTMLElement;
    const input = element.querySelector<HTMLInputElement>('input[name=noteName]')!;
    const cloneButton = element.querySelector<HTMLButtonElement>('button')!;
    expect(input.value).toBe('/team/Report (1)');
    expect(cloneButton.disabled).toBe(false);

    input.value = '/team/Custom';
    input.dispatchEvent(new Event('input', { bubbles: true }));
    notesInfo.next({ notes: [{ id: 'copy', path: '/team/Report (4)' }] });
    fixture.detectChanges();
    await fixture.whenStable();

    expect(input.value).toBe('/team/Custom');
    expect(fixture.componentInstance.noteName).toBe('/team/Custom');
  });
});
