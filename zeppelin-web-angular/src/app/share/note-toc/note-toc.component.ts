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

import { ChangeDetectorRef, Component, DoCheck, EventEmitter, Input, OnChanges, Output } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  DatasetType,
  MessageReceiveDataTypeMap,
  Note,
  OP,
  ParagraphAppendOutput,
  ParagraphUpdateOutput
} from '@zeppelin/sdk';
import { MessageService } from '@zeppelin/services';

const tocUpdates = new Set<OP>([
  OP.PARAGRAPH,
  OP.PARAGRAPH_ADDED,
  OP.PARAGRAPH_REMOVED,
  OP.PARAGRAPH_MOVED,
  OP.PARAGRAPH_UPDATE_OUTPUT,
  OP.PARAGRAPH_APPEND_OUTPUT
]);

interface TocResult {
  resultData: string;
  headings: TocRow[];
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
export class NoteTocComponent implements OnChanges, DoCheck {
  @Input() note!: Exclude<Note['note'], undefined>;
  @Output() readonly scrollToParagraph = new EventEmitter<string>();
  Arr = Array;
  rows: TocRow[] = [];
  private slots = new Map<string, (TocResult | undefined)[]>();
  private htmlResults: TocResult[] = [];
  private refreshPending = true;

  constructor(messages: MessageService, cdr: ChangeDetectorRef) {
    messages
      .received()
      .pipe(takeUntilDestroyed())
      .subscribe(({ op, data }) => {
        if (this.refreshPending || !tocUpdates.has(op)) {
          return;
        }
        if (data && (op === OP.PARAGRAPH_APPEND_OUTPUT || op === OP.PARAGRAPH_UPDATE_OUTPUT)) {
          if (!this.affectsHeadings(data as MessageReceiveDataTypeMap[typeof op])) {
            return;
          }
        }
        // Other subscribers may apply the output later in the same dispatch.
        // Read the note once on the next Angular check, after all of them have run.
        this.refreshPending = true;
        cdr.markForCheck();
      });
  }

  onRowClick(id: string) {
    this.scrollToParagraph.emit(id);
  }

  private affectsHeadings(output: ParagraphAppendOutput | ParagraphUpdateOutput): boolean {
    if (output.noteId !== this.note.id) {
      return false;
    }
    // Compare against the last render. Appends carry no type, and replacing
    // HTML with text must remove its headings. A new slot may unblock later ones.
    const previous = this.slots.get(output.paragraphId);
    return (
      !previous ||
      output.index >= previous.length ||
      !!previous[output.index] ||
      ('type' in output && output.type === DatasetType.HTML)
    );
  }

  ngOnChanges(): void {
    this.refreshPending = true;
  }

  ngDoCheck(): void {
    if (!this.refreshPending) {
      return;
    }
    this.refreshPending = false;
    this.refresh();
  }

  private refresh(): void {
    const slots = new Map<string, (TocResult | undefined)[]>();
    const results: TocResult[] = [];
    for (const paragraph of this.note.paragraphs) {
      const previous = this.slots.get(paragraph.id);
      const messages = paragraph.results?.msg ?? [];
      const current = messages.map((result, index) => {
        if (result.type !== DatasetType.HTML) {
          return undefined;
        }
        const cached = previous?.[index];
        const item =
          cached?.resultData === result.data
            ? cached
            : {
                resultData: result.data,
                headings: this.parseHeadings(paragraph.id, result.data)
              };
        results.push(item);
        return item;
      });
      slots.set(paragraph.id, current);
    }
    this.slots = slots;
    if (results.length === this.htmlResults.length && results.every((result, i) => result === this.htmlResults[i])) {
      return;
    }
    this.htmlResults = results;
    this.computeRows();
  }

  unpackNodes(element: Element) {
    element.querySelectorAll('*').forEach(subElements => (subElements.outerHTML = subElements.innerHTML));
    return element.innerHTML;
  }

  private parseHeadings(paragraphId: string, data: string): TocRow[] {
    const document = new DOMParser().parseFromString(data, 'text/html');
    return Array.from(document.querySelectorAll('h1, h2, h3, h4, h5, h6'), heading => ({
      level: parseInt(heading.nodeName[1], 10),
      title: this.unpackNodes(heading),
      paragraphId
    }));
  }

  private computeRows() {
    const rows: TocRow[] = [];
    const levelsSet = new Set<number>();
    for (const result of this.htmlResults) {
      for (const heading of result.headings) {
        rows.push(heading);
        levelsSet.add(heading.level);
      }
    }
    const levels = Array.from(levelsSet).sort();
    const headingLevelToTocLevelMap: Record<number, number> = {};
    levels.forEach((level, index) => (headingLevelToTocLevelMap[level] = index + 1));
    this.rows = rows.map(heading => ({ ...heading, level: headingLevelToTocLevelMap[heading.level] }));
  }
}
