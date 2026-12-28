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

import { DatasetType } from '@zeppelin/sdk';
import { describe, expect, it } from 'vitest';

import { resolveTableColumnKey, TableData } from './table-data';

const toTsv = (rows: string[][], lineEnding = '\n'): string => {
  const lines = rows.map(row => row.join('\t'));
  return `${lines.join(lineEnding)}${lineEnding}`;
};

describe('TableData', () => {
  it('preserves distinct values for duplicate column names without key collisions', () => {
    const tableData = new TableData();
    tableData.loadParagraphResult({
      type: DatasetType.TABLE,
      data: 'a\ta\ta__1\n1\t2\t3\n4\t5\t6\n'
    });

    expect(tableData.columns).toEqual(['a', 'a', 'a__1']);
    expect(new Set(tableData.columnKeys).size).toBe(3);
    expect(tableData.columnKeys[0]).toBe('a');
    expect(tableData.columnKeys[2]).toBe('a__1');
    expect(tableData.rows.map(row => tableData.columnKeys.map(key => row[key]))).toEqual([
      ['1', '2', '3'],
      ['4', '5', '6']
    ]);
    expect(resolveTableColumnKey(tableData, { name: 'a', index: 0 })).toBe(tableData.columnKeys[0]);
    expect(resolveTableColumnKey(tableData, { name: 'a', index: 1 })).toBe(tableData.columnKeys[1]);
    expect(resolveTableColumnKey(tableData, { name: 'a__1', index: 2 })).toBe('a__1');
  });

  it('keeps unique column keys intact and handles quoted TSV fields and empty input', () => {
    const rows = [
      ['city', 'note'],
      ['"Seoul\tKR"', '"say ""hi"""'],
      ['"Busan"', '""']
    ];
    const tableData = new TableData();
    tableData.loadParagraphResult({
      type: DatasetType.TABLE,
      data: toTsv(rows, '\r\n')
    });

    expect(tableData.columns).toEqual(['city', 'note']);
    expect(tableData.columnKeys).toEqual(['city', 'note']);
    expect(tableData.rows).toEqual([
      { city: 'Seoul\tKR', note: 'say "hi"' },
      { city: 'Busan', note: '' }
    ]);

    tableData.loadParagraphResult({ type: DatasetType.TABLE, data: '' });
    expect(tableData.columns).toEqual([]);
    expect(tableData.columnKeys).toEqual([]);
    expect(tableData.rows).toEqual([]);
  });

  it('preserves the entire cell when text follows a closing quote', () => {
    const rows = [
      ['name', 'note'],
      ['bob', '"quoted" text'],
      ['"a""b"c', '"first\nsecond"'],
      ['alice', '"a" and "b"'],
      ['charlie', '"hello" ']
    ];
    const tableData = new TableData();
    tableData.loadParagraphResult({
      type: DatasetType.TABLE,
      data: toTsv(rows)
    });

    expect(tableData.rows).toEqual([
      { name: 'bob', note: '"quoted" text' },
      { name: '"a""b"c', note: 'first\nsecond' },
      { name: 'alice', note: '"a" and "b"' },
      { name: 'charlie', note: '"hello" ' }
    ]);
  });
});
