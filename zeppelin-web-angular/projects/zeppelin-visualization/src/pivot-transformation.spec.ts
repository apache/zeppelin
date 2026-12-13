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

import { DatasetType, GraphConfig } from '@zeppelin/sdk';
import { describe, expect, it } from 'vitest';

import { PivotTransformation } from './pivot-transformation';
import { TableData } from './table-data';

describe('PivotTransformation duplicate columns', () => {
  it('resolves duplicate columns by index for pivot aggregation', () => {
    const tableData = new TableData();
    tableData.loadParagraphResult({
      type: DatasetType.TABLE,
      data: 'a\ta\n1\t10\n2\t20'
    });

    const config = new GraphConfig();
    config.mode = 'multiBarChart';
    const transformed = new PivotTransformation(config).transform(tableData);

    expect(transformed.rows).toMatchObject([
      { a: '1', __value__: 10 },
      { a: '2', __value__: 20 }
    ]);
    expect([...transformed.seriesLabels.values()]).toEqual(['a(sum)']);
  });

  it('keeps both same-named SUM values as distinct bar chart series', () => {
    const tableData = new TableData();
    tableData.loadParagraphResult({
      type: DatasetType.TABLE,
      data: 'group\ta\ta\nx\t1\t10'
    });

    const config = new GraphConfig();
    config.mode = 'multiBarChart';
    config.keys = [{ name: 'group', index: 0, aggr: 'sum' }];
    config.values = [
      { name: 'a', index: 1, aggr: 'sum' },
      { name: 'a', index: 2, aggr: 'sum' }
    ];

    const {
      rows,
      seriesLabels
    }: {
      rows: Array<{ group: string; __key__: string; __value__: number }>;
      seriesLabels: Map<string, string>;
    } = new PivotTransformation(config).transform(tableData);

    expect(rows.map(row => [row.group, row.__value__])).toEqual([
      ['x', 1],
      ['x', 10]
    ]);
    expect(new Set(rows.map(row => row.__key__)).size).toBe(2);
    expect(rows.map(row => seriesLabels.get(row.__key__))).toEqual(['a(sum)', 'a(sum) (2)']);
  });

  it('keeps the original display label for duplicate Y axis in scatter chart', () => {
    const tableData = new TableData();
    tableData.loadParagraphResult({
      type: DatasetType.TABLE,
      data: 'a\ta\n1\t2'
    });

    const config = new GraphConfig();
    config.mode = 'scatterChart';
    const transformed = new PivotTransformation(config).transform(tableData);

    expect(transformed.rows).toEqual([{ a: '1', __key__: 'a', __value__: 2 }]);
  });
});
