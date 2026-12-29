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

import { describe, expect, it } from 'vitest';

import { GraphConfig } from '@zeppelin/sdk';

import { getSetting, pivotTransform, PivotConfig } from './pivot-core';
import { PivotTransformation } from './pivot-transformation';
import { parseTable } from './table-columns';
import { TableData } from './table-data';

const SALES = 'day\tregion\tsales\tunits\nmon\teast\t10\t1\nmon\twest\t20\t2\ntue\teast\t30\t3\ntue\teast\t50\t5\n';

const config = (mode: string, fields: Partial<PivotConfig> = {}): PivotConfig => ({
  mode,
  keys: [],
  groups: [],
  values: [],
  ...fields
});
const field = (name: string, index: number, aggr = 'sum') => ({ name, index, aggr });
// eslint-disable-next-line @typescript-eslint/no-explicit-any
const rows = (dv: any) => dv.rows.map((row: any) => ({ ...row }));

describe('pivotTransform', () => {
  it('maps the first column to the key and the second to a summed value when nothing is saved', () => {
    const graph = config('lineChart');
    const dv = pivotTransform(graph, parseTable('x\ty\n1\t3\n2\t5\n'));
    expect(graph.keys).toEqual([field('x', 0)]);
    expect(graph.values).toEqual([field('y', 1)]);
    expect(rows(dv).map((r: Record<string, unknown>) => [r.x, r.__key__, r.__value__])).toEqual([
      ['1', 'y(sum)', 3],
      ['2', 'y(sum)', 5]
    ]);
  });

  it('drops saved fields whose column is gone and keeps the defaults off while one field remains', () => {
    const graph = config('lineChart', { keys: [field('gone', 0)], values: [field('sales', 2)] });
    pivotTransform(graph, parseTable(SALES));
    expect(graph.keys).toEqual([]);
    expect(graph.values).toEqual([field('sales', 2)]);
  });

  it('aggregates values per key and group and names each series value(aggr).group', () => {
    const graph = config('multiBarChart', {
      keys: [field('day', 0)],
      groups: [field('region', 1)],
      values: [field('sales', 2)]
    });
    const result = rows(pivotTransform(graph, parseTable(SALES))).map((r: Record<string, unknown>) => [
      r.day,
      r.__key__,
      r.__value__
    ]);
    expect(result).toEqual(
      expect.arrayContaining([
        ['mon', 'sales(sum).east', 10],
        ['mon', 'sales(sum).west', 20],
        ['tue', 'sales(sum).east', 80]
      ])
    );
  });

  it('computes avg as the mean', () => {
    const graph = config('lineChart', { keys: [field('day', 0)], values: [field('sales', 2, 'avg')] });
    const result = rows(pivotTransform(graph, parseTable(SALES)));
    expect(result.map((r: Record<string, unknown>) => [r.day, r.__key__, r.__value__])).toEqual([
      ['mon', 'sales(avg)', 15],
      ['tue', 'sales(avg)', 40]
    ]);
  });

  it('takes the scatter axes and group from the scatter setting without aggregating', () => {
    const graph = config('scatterChart', {
      setting: {
        scatterChart: { xAxis: field('units', 3), yAxis: field('sales', 2), group: field('region', 1) }
      }
    });
    const result = rows(pivotTransform(graph, parseTable(SALES)));
    expect(result).toHaveLength(4);
    expect(result.map((r: Record<string, unknown>) => [r.__keys__, r.units, r.__key__, r.__value__])).toEqual(
      expect.arrayContaining([
        ['[1]', 1, 'sales.east', 10],
        ['[2]', 2, 'sales.west', 20],
        ['[3]', 3, 'sales.east', 30],
        ['[5]', 5, 'sales.east', 50]
      ])
    );
  });

  it('keys a pie slice by the key values', () => {
    const graph = config('pieChart', { keys: [field('day', 0)], values: [field('sales', 2)] });
    const result = rows(pivotTransform(graph, parseTable(SALES)));
    expect(result.map((r: Record<string, unknown>) => [r.__key__, r.__value__, r.__percent__])).toEqual([
      ['mon', 30, 1],
      ['tue', 80, 1]
    ]);
  });

  it('adds the percent of each series within a key for stacked areas', () => {
    const graph = config('stackedAreaChart', {
      keys: [field('day', 0)],
      groups: [field('region', 1)],
      values: [field('sales', 2)]
    });
    const mon = rows(pivotTransform(graph, parseTable(SALES))).filter((r: Record<string, unknown>) => r.day === 'mon');
    expect(mon.map((r: Record<string, unknown>) => [r.__key__, r.__percent__])).toEqual(
      expect.arrayContaining([
        ['sales(sum).east', 1 / 3],
        ['sales(sum).west', 2 / 3]
      ])
    );
  });
});

describe('getSetting', () => {
  it('falls back only when the value is undefined, like lodash get', () => {
    expect(getSetting(undefined, 'scatterChart.xAxis.name', 'x')).toBe('x');
    expect(getSetting({ scatterChart: { xAxis: null } }, 'scatterChart.xAxis.name', 'x')).toBe('x');
    expect(getSetting({ scatterChart: { xAxis: null } }, 'scatterChart.xAxis', 'x')).toBeNull();
    expect(getSetting({ scatterChart: { xAxis: { name: '' } } }, 'scatterChart.xAxis.name', 'x')).toBe('');
  });
});

describe('PivotTransformation', () => {
  it('uses a saved literal scatter axis key before a nested setting', () => {
    const table = new TableData();
    table.loadParagraphResult({ type: 'TABLE', data: 'x\ty\tz\n1\t2\t9' } as never);
    const graph = new GraphConfig();
    graph.mode = 'scatterChart';
    Object.assign(graph, {
      setting: {
        'scatterChart.yAxis': { name: 'z', index: 2 },
        scatterChart: { yAxis: { name: 'y', index: 1 } }
      }
    });
    expect(new PivotTransformation(graph).transform(table).rows).toMatchObject([{ __key__: 'z', __value__: 9 }]);
  });

  it('uses the default and field filtering hooks of a custom transformation', () => {
    class CustomPivot extends PivotTransformation {
      override setDefaultConfig(table: TableData) {
        this.getConfig().keys = [field('region', 1)];
        super.setDefaultConfig(table);
      }

      override removeUnknown(fields: Array<{ name: string }>, table: TableData) {
        super.removeUnknown(fields, table);
        const index = fields.findIndex(item => item.name === 'units');
        if (index >= 0) fields.splice(index, 1);
      }
    }
    const table = new TableData();
    table.loadParagraphResult({ type: 'TABLE', data: SALES } as never);
    const graph = { ...new GraphConfig(), mode: 'lineChart', values: [field('sales', 2), field('units', 3)] };
    new CustomPivot(graph).transform(table);
    expect(graph.keys).toEqual([field('region', 1)]);
    expect(graph.values).toEqual([field('sales', 2)]);
  });

  it('delegates to the shared pivot', () => {
    const table = new TableData();
    table.loadParagraphResult({ type: 'TABLE', data: SALES } as never);
    const graph = { ...new GraphConfig(), mode: 'lineChart', keys: [field('day', 0)], values: [field('sales', 2)] };
    const angular = rows(new PivotTransformation(graph).transform(table));
    const shared = rows(
      pivotTransform(config('lineChart', { keys: [field('day', 0)], values: [field('sales', 2)] }), table)
    );
    expect(angular).toEqual(shared);
    expect(table.columns).toEqual(['day', 'region', 'sales', 'units']);
  });
});
