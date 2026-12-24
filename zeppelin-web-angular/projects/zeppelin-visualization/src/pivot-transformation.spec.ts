/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { DatasetType, GraphConfig } from '@zeppelin/sdk';
import { describe, expect, it } from 'vitest';

import { PivotTransformation, seriesLabels } from './pivot-transformation';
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

  it.each(['multiBarChart', 'pieChart', 'stackedAreaChart'])(
    'keeps two groups apart in %s when their values join to the same text',
    mode => {
      const tableData = new TableData();
      tableData.columns = ['store', 'region', 'zone', 'sales'];
      tableData.rows = [
        { store: 'A', region: '1-2', zone: '3', sales: '10' },
        { store: 'A', region: '1', zone: '2-3', sales: '20' }
      ];
      const config = {
        mode,
        keys: [column('store', 0)],
        groups: [column('region', 1), column('zone', 2)],
        values: [column('sales', 3)]
      } as unknown as GraphConfig;

      const view = new PivotTransformation(config).transform(tableData);

      const [first, second] = view.rows;
      expect(view.rows).toHaveLength(2);
      expect(first.__key__).not.toBe(second.__key__);
      expect([first.__value__, second.__value__]).toEqual([10, 20]);
    }
  );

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

    expect(keysAndValues(view)).toEqual([
      ['sales(sum).2019-01', 10],
      ['sales(sum).2019-02', 20]
    ]);
  });

  it('gives series that would share a label their own label, and leaves the others as they were', () => {
    const tableData = new TableData();
    tableData.columns = ['store', 'region', 'month', 'sales'];
    tableData.rows = [
      { store: 'A', region: '1-2', month: '3', sales: '10' },
      { store: 'A', region: '1', month: '2-3', sales: '20' },
      { store: 'A', region: '4', month: '5', sales: '30' }
    ];

    const config = {
      mode: 'multiBarChart',
      keys: [column('store', 0)],
      groups: [column('region', 1), column('month', 2)],
      values: [column('sales', 3)]
    } as unknown as GraphConfig;

    const view = new PivotTransformation(config).transform(tableData);

    expect(view.rows.map((row: { __key__: string }) => row.__key__)).toEqual([
      'sales(sum)."1-2"-"3"',
      'sales(sum)."1"-"2-3"',
      'sales(sum).4-5'
    ]);
  });

  it('keeps two key combinations apart in stackedAreaChart when their values join to the same text', () => {
    const tableData = new TableData();
    tableData.columns = ['region', 'zone', 'sales'];
    tableData.rows = [
      { region: '1-2', zone: '3', sales: '10' },
      { region: '1', zone: '2-3', sales: '20' }
    ];
    const config = {
      mode: 'stackedAreaChart',
      keys: [column('region', 0), column('zone', 1)],
      groups: [],
      values: [column('sales', 2)]
    } as unknown as GraphConfig;

    const view = new PivotTransformation(config).transform(tableData);

    expect(
      view.rows.map((row: { __value__: number; __percent__: number }) => [row.__value__, row.__percent__])
    ).toEqual([
      [10, 1],
      [20, 1]
    ]);
  });

  it('keeps a generated label off a label that another series already has', () => {
    const tableData = new TableData();
    tableData.columns = ['store', 'region', 'month', 'sales'];
    tableData.rows = [
      { store: 'A', region: '1-2', month: '3', sales: '10' },
      { store: 'A', region: '1', month: '2-3', sales: '20' },
      { store: 'A', region: '"1-2"', month: '"3"', sales: '30' }
    ];
    const config = {
      mode: 'multiBarChart',
      keys: [column('store', 0)],
      groups: [column('region', 1), column('month', 2)],
      values: [column('sales', 3)]
    } as unknown as GraphConfig;

    const view = new PivotTransformation(config).transform(tableData);

    expect(view.rows.map((row: { __key__: string }) => row.__key__)).toEqual([
      'sales(sum)."\\"1-2\\""-"\\"3\\""',
      'sales(sum)."1"-"2-3"',
      'sales(sum)."1-2"-"3"'
    ]);
  });

  it.each([
    [
      'an empty, a missing and a "null" group value',
      [
        ['sales(sum)', ''],
        ['sales(sum)', null],
        ['sales(sum)', 'null']
      ]
    ],
    ['a name that reads like another name and its group', [['a.b'], ['a', 'b'], ['"a.b"']]],
    [
      'three series with one label',
      [
        ['v', '1-2', '3'],
        ['v', '1', '2-3'],
        ['v', '1-2-3']
      ]
    ]
  ])('gives every series its own label for %s', (_case, series) => {
    const labels = seriesLabels(series.map(parts => JSON.stringify(parts)));

    expect(new Set(labels.values()).size).toBe(series.length);
  });
});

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
    expect(transformed.rows.map((row: { __key__: string }) => row.__key__)).toEqual(['a(sum)', 'a(sum)']);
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
      rows
    }: {
      rows: Array<{ group: string; __key__: string; __value__: number }>;
    } = new PivotTransformation(config).transform(tableData);

    expect(rows.map(row => [row.group, row.__value__])).toEqual([
      ['x', 1],
      ['x', 10]
    ]);
    expect(new Set(rows.map(row => row.__key__)).size).toBe(2);
    expect(rows.map(row => row.__key__)).toEqual(['a(sum)', 'a(sum) (2)']);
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

    expect(transformed.rows).toMatchObject([{ a: '1', __key__: 'a', __value__: 2 }]);
  });
});
