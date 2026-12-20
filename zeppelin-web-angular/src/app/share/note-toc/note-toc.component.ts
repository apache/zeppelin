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

import { Component, EventEmitter, Input, OnChanges, Output } from '@angular/core';
import { DatasetType, Note } from '@zeppelin/sdk';

interface TocResult {
  paragraphId: string;
  resultData: string;
}

interface TocRow {
  paragraphId: string;
  level: number;
  title: string;
}

@Component({
  selector: 'zeppelin-note-toc',
  templateUrl: './note-toc.component.html',
  styleUrls: ['./note-toc.component.less'],
  standalone: false
})
export class NoteTocComponent implements OnChanges {
  @Input() note!: Exclude<Note['note'], undefined>;
  @Input() resultsVersion = 0;
  @Output() readonly scrollToParagraph = new EventEmitter<string>();
  Arr = Array;
  rows: TocRow[] = [];
  private htmlResults: TocResult[] = [];

  onRowClick(id: string) {
    this.scrollToParagraph.emit(id);
  }

  ngOnChanges(): void {
    // The note is mutated in place. Snapshot the HTML values and their destinations
    // so an unrelated output update does not cause a full DOM parse.
    const results: TocResult[] = [];
    for (const paragraph of this.note.paragraphs) {
      for (const result of paragraph.results?.msg ?? []) {
        if (result.type === DatasetType.HTML) {
          results.push({ paragraphId: paragraph.id, resultData: result.data });
        }
      }
    }
    if (
      results.length === this.htmlResults.length &&
      results.every(
        (result, index) =>
          result.paragraphId === this.htmlResults[index].paragraphId &&
          result.resultData === this.htmlResults[index].resultData
      )
    ) {
      return;
    }
    this.htmlResults = results;
    this.computeRows();
  }

  unpackNodes(element: Element) {
    element.querySelectorAll('*').forEach(subElements => (subElements.outerHTML = subElements.innerHTML));
    return element.innerHTML;
  }

  private computeRows() {
    const rows: TocRow[] = [];
    const parser = new DOMParser();
    for (const result of this.htmlResults) {
      const resultDOM = parser.parseFromString(result.resultData, 'text/html');
      resultDOM.querySelectorAll('h1, h2, h3, h4, h5, h6').forEach(heading => {
        rows.push({
          level: parseInt(heading.nodeName[1], 10),
          title: this.unpackNodes(heading),
          paragraphId: result.paragraphId
        });
      });
    }
    const levelsSet: Set<number> = new Set();
    rows.forEach(row => levelsSet.add(row.level));
    const levels = Array.from(levelsSet).sort();
    const headingLevelToTocLevelMap: Record<number, number> = {};
    levels.forEach((level, index) => (headingLevelToTocLevelMap[level] = index + 1));
    this.rows = rows.map(heading => ({ ...heading, level: headingLevelToTocLevelMap[heading.level] }));
  }
}
