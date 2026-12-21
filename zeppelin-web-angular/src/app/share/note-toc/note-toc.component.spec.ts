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

import { provideZoneChangeDetection } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { DatasetType, type ParagraphItem } from '@zeppelin/sdk';
import { describe, expect, it, vi } from 'vitest';

import { NoteTocComponent } from './note-toc.component';

const paragraph = (id: string, data: string) =>
  ({ id, results: { msg: [{ type: DatasetType.HTML, data }] } }) as ParagraphItem;

function render(paragraphs: ParagraphItem[]) {
  TestBed.configureTestingModule({
    declarations: [NoteTocComponent],
    providers: [provideZoneChangeDetection()]
  }).overrideComponent(NoteTocComponent, { set: { template: '', styleUrls: [] } });
  const fixture = TestBed.createComponent(NoteTocComponent);
  fixture.componentRef.setInput('note', { id: 'note', config: {}, paragraphs });
  fixture.detectChanges();
  return fixture;
}

describe('NoteTocComponent result changes', () => {
  it('does not visit paragraph results on unrelated change detection ticks', () => {
    const item = paragraph('a', '<h2>Title</h2>');
    const read = vi.fn(() => item.results);
    const fixture = render([
      {
        ...item,
        get results() {
          return read();
        }
      }
    ]);
    expect(fixture.componentInstance.rows).toEqual([{ paragraphId: 'a', level: 1, title: 'Title' }]);
    read.mockClear();
    fixture.detectChanges();
    fixture.detectChanges();
    expect(read).not.toHaveBeenCalled();
  });

  it('parses only changed HTML and recomputes heading levels across cached results', () => {
    const a = paragraph('a', '<h2>A</h2>');
    const b = paragraph('b', '<h3>B</h3>');
    const fixture = render([a, b]);
    const parse = vi.spyOn(DOMParser.prototype, 'parseFromString');
    try {
      a.results!.msg![0].data = '<h4>Updated</h4>';
      fixture.componentRef.setInput('resultsVersion', 1);
      fixture.detectChanges();
      expect(parse).toHaveBeenCalledTimes(1);
      expect(fixture.componentInstance.rows).toEqual([
        { paragraphId: 'a', level: 2, title: 'Updated' },
        { paragraphId: 'b', level: 1, title: 'B' }
      ]);
    } finally {
      parse.mockRestore();
    }
  });

  it('removes the last heading when a new note snapshot is shorter', () => {
    const a = paragraph('a', '<h1>A</h1>');
    const fixture = render([a, paragraph('b', '<h2>B</h2>')]);
    fixture.componentRef.setInput('note', { id: 'note', paragraphs: [a] });
    fixture.detectChanges();
    expect(fixture.componentInstance.rows.map(row => row.title)).toEqual(['A']);
  });

  it('refreshes in-place edits, reorders identical headings and drops non-HTML output', () => {
    const a = paragraph('a', '<h3>Same</h3>');
    const b = paragraph('b', '<h3>Same</h3>');
    const paragraphs = [a, b];
    const fixture = render(paragraphs);
    paragraphs.reverse();
    fixture.componentRef.setInput('resultsVersion', 1);
    fixture.detectChanges();
    expect(fixture.componentInstance.rows.map(row => row.paragraphId)).toEqual(['b', 'a']);
    b.results!.msg![0].data = '<h2>New <em>title</em></h2><h5>Child</h5>';
    a.results!.msg![0].type = DatasetType.TEXT;
    fixture.componentRef.setInput('resultsVersion', 2);
    fixture.detectChanges();
    expect(fixture.componentInstance.rows).toEqual([
      { paragraphId: 'b', level: 1, title: 'New title' },
      { paragraphId: 'b', level: 2, title: 'Child' }
    ]);
    const rows = fixture.componentInstance.rows;
    fixture.componentRef.setInput('resultsVersion', 3);
    fixture.detectChanges();
    expect(fixture.componentInstance.rows).toBe(rows);
    paragraphs.length = 0;
    fixture.componentRef.setInput('resultsVersion', 4);
    fixture.detectChanges();
    expect(fixture.componentInstance.rows).toEqual([]);
  });
});
