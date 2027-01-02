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
import { By } from '@angular/platform-browser';
import { NzTreeComponent, NzTreeModule } from 'ng-zorro-antd/tree';
import { EMPTY } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { TRASH_FOLDER_ID_TOKEN } from '@zeppelin/interfaces';
import { MessageService, NoteListService } from '@zeppelin/services';
import { NodeListComponent } from './node-list.component';
import template from './node-list.component.html?raw';
import { NoteActionService } from './note-action.service';

describe('NodeListComponent filter', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  const mount = async () => {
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
        { provide: NoteActionService, useValue: {} }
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
    fixture.componentInstance.nodes = ['Report', 'Readme', 'Sales'].map(title => ({
      title,
      key: title,
      id: title,
      nodeType: 'note',
      isLeaf: true
    }));
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const tree = fixture.debugElement.query(By.directive(NzTreeComponent)).injector.get(NzTreeComponent);
    const input = (fixture.nativeElement as HTMLElement).querySelector('input')!;
    const searches: string[] = [];
    tree.nzSearchValueChange.subscribe(() => searches.push(tree.nzSearchValue));
    const type = (text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    vi.useFakeTimers();
    return { fixture, input, searches, type };
  };

  it('filters once for a burst of typing and dims only unmatched notes', async () => {
    const { fixture, input, searches, type } = await mount();
    type('R');
    vi.advanceTimersByTime(90);
    type('Re');
    vi.advanceTimersByTime(90);
    type('Rep');
    expect(input.value).toBe('Rep');
    expect(searches).toEqual([]);

    vi.advanceTimersByTime(150);
    fixture.detectChanges();
    expect(searches).toEqual(['Rep']);
    const dimmed = (fixture.nativeElement as HTMLElement).querySelectorAll('.node.not-matched');
    expect(Array.from(dimmed, node => node.textContent?.trim())).toEqual(['Readme', 'Sales']);
  });

  it('applies each special character independently after clearing the previous filter', async () => {
    const { fixture, searches, type } = await mount();
    const dimmed = () => (fixture.nativeElement as HTMLElement).querySelectorAll('.node.not-matched').length;
    for (const char of ['#', '%', '"']) {
      type(char);
      expect(dimmed()).toBe(0);
      vi.advanceTimersByTime(150);
      fixture.detectChanges();
      expect(dimmed()).toBe(3);
      type('');
      expect(dimmed()).toBe(0);
    }
    expect(searches).toEqual(['#', '', '%', '', '"', '']);
  });

  it('clears the filter immediately and cancels pending input', async () => {
    const { fixture, searches, type } = await mount();
    type('Re');
    vi.advanceTimersByTime(150);
    fixture.detectChanges();
    type('Rep');
    type('');
    expect(searches).toEqual(['Re', '']);
    vi.advanceTimersByTime(300);
    fixture.detectChanges();
    expect(searches).toEqual(['Re', '']);
    expect((fixture.nativeElement as HTMLElement).querySelector('.not-matched')).toBeNull();
  });
});
