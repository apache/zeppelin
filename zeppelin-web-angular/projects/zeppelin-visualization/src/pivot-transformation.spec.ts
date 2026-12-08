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

const salesByStore = () => {
  const tableData = new TableData();
  tableData.columns = ['store', 'sales'];
  tableData.rows = [
    { store: 'A', sales: '5' },
    { store: 'A', sales: '5' },
    { store: 'B', sales: '20' }
  ];
  return tableData;
};

const keysAndValues = (view: { rows: Array<{ __key__: string; __value__: number }> }) =>
  view.rows.map(row => [row.__key__, row.__value__]);

describe('PivotTransformation', () => {
  it('sums a column as numbers when it is both a group and a value', () => {
    const config = {
      mode: 'multiBarChart',
      keys: [column('store', 0)],
      groups: [column('sales', 1)],
      values: [column('sales', 1)]
    } as unknown as GraphConfig;

    const view = new PivotTransformation(config).transform(salesByStore());

    expect(keysAndValues(view)).toEqual(
      expect.arrayContaining([
        ['sales(sum).5', 10],
        ['sales(sum).20', 20]
      ])
    );
  });

  it('sums a column as numbers when it is both a key and a value', () => {
    const config = {
      mode: 'multiBarChart',
      keys: [column('sales', 1)],
      groups: [],
      values: [column('sales', 1)]
    } as unknown as GraphConfig;

    const view = new PivotTransformation(config).transform(salesByStore());

    expect(keysAndValues(view)).toEqual([
      ['sales(sum)', 10],
      ['sales(sum)', 20]
    ]);
  });

  it('keeps two groups apart when their values join to the same text', () => {
    const tableData = new TableData();
    tableData.columns = ['store', 'region', 'zone', 'sales'];
    tableData.rows = [
      { store: 'A', region: '1-2', zone: '3', sales: '10' },
      { store: 'A', region: '1', zone: '2-3', sales: '20' }
    ];
    const config = {
      mode: 'multiBarChart',
      keys: [column('store', 0)],
      groups: [column('region', 1), column('zone', 2)],
      values: [column('sales', 3)]
    } as unknown as GraphConfig;

    const view = new PivotTransformation(config).transform(tableData);

    expect(keysAndValues(view)).toEqual([
      ['sales(sum).1-2-3', 10],
      ['sales(sum).1-2-3', 20]
    ]);
  });

  it('does not overwrite a result column that is named like a helper column', () => {
    const tableData = new TableData();
    tableData.columns = ['store', 'sales', '__number__sales'];
    tableData.rows = [
      { store: 'A', sales: '5', __number__sales: '100' },
      { store: 'A', sales: '5', __number__sales: '200' }
    ];
    const config = {
      mode: 'multiBarChart',
      keys: [column('store', 0)],
      groups: [column('sales', 1)],
      values: [column('sales', 1), column('__number__sales', 2)]
    } as unknown as GraphConfig;

    const view = new PivotTransformation(config).transform(tableData);

    expect(keysAndValues(view)).toEqual([
      ['sales(sum).5', 10],
      ['__number__sales(sum).5', 300]
    ]);
  });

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
