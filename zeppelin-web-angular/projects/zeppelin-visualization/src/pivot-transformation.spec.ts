/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { describe, expect, it } from 'vitest';

import { GraphConfig } from '@zeppelin/sdk';

import { PivotTransformation } from './pivot-transformation';
import { TableData } from './table-data';

const column = (name: string, index: number) => ({ name, index, aggr: 'sum' });

describe('PivotTransformation', () => {
  it('keeps group values apart when they only start with the same number', () => {
    const tableData = new TableData();
    tableData.columns = ['store', 'month', 'sales'];
    tableData.rows = [
      { store: 'A', month: '2019-01', sales: '10' },
      { store: 'A', month: '2019-02', sales: '20' }
    ];
    const config = {
      mode: 'multiBarChart',
      keys: [column('store', 0)],
      groups: [column('month', 1)],
      values: [column('sales', 2)]
    } as unknown as GraphConfig;

    const view = new PivotTransformation(config).transform(tableData);

    expect(view.rows.map((row: { __key__: string; __value__: number }) => [row.__key__, row.__value__])).toEqual([
      ['sales(sum).2019-01', 10],
      ['sales(sum).2019-02', 20]
    ]);
  });
});
