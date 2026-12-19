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
import { GraphConfig } from '@zeppelin/sdk';

// @ts-ignore: TODO - Should write type declaration file.
import { DataSet } from '@antv/data-set';
import { get } from 'lodash';

import { TableData } from './table-data';
import { Transformation } from './transformation';

/**
 * A series ID is the series name and its group values, JSON-encoded so that two different
 * combinations never share an ID. This turns an ID into the text shown for the series.
 */
const seriesLabel = (seriesId: string): string => {
  const [name, ...groupValues] = JSON.parse(seriesId);
  const groupName = groupValues.join('-');
  return groupName ? `${name}.${groupName}` : `${name}`;
};

/**
 * The label of every series ID. A legend finds its items by label, so no two series may share one.
 * Series that would share a label get their group values quoted instead: `('1-2', '3')` and
 * `('1', '2-3')` both read `1-2-3`, and become `"1-2"-"3"` and `"1"-"2-3"`. A quoted label that
 * another series already has is quoted again until it is free.
 */
export const seriesLabels = (seriesIds: string[]): Map<string, string> => {
  const ids = [...new Set(seriesIds)];
  const count = new Map<string, number>();
  ids.forEach(id => count.set(seriesLabel(id), (count.get(seriesLabel(id)) ?? 0) + 1));
  // labels that stay as they are come first, so that a generated label never takes one of them
  const used = new Set(ids.map(seriesLabel).filter(label => count.get(label) === 1));
  return new Map(
    ids.map(id => {
      let label = seriesLabel(id);
      if (count.get(label) === 1) {
        return [id, label];
      }
      let [name, ...groupValues] = JSON.parse(id);
      do {
        // a series without group values has only its name to quote
        if (groupValues.length) {
          groupValues = groupValues.map((value: unknown) => JSON.stringify(value));
          label = `${name}.${groupValues.join('-')}`;
        } else {
          label = name = JSON.stringify(name);
        }
      } while (used.has(label));
      used.add(label);
      return [id, label];
    })
  );
};

export class PivotTransformation extends Transformation {
  constructor(config: GraphConfig) {
    super(config);
  }

  removeUnknown(array: Array<{ name: string }>, tableData: TableData): void {
    for (let i = 0; i < array.length; i++) {
      // remove non existing column
      let found = false;
      const a = array[i];
      for (const b of tableData.columns) {
        if (a.name === b) {
          found = true;
          break;
        }
      }
      if (!found) {
        array.splice(i, 1);
        i--;
      }
    }
  }

  setDefaultConfig(tableData: TableData) {
    const config = this.getConfig();
    config.keys = config.keys || [];
    config.groups = config.groups || [];
    config.values = config.values || [];
    this.removeUnknown(config.keys, tableData);
    this.removeUnknown(config.values, tableData);
    this.removeUnknown(config.groups, tableData);
    if (config.keys.length === 0 && config.groups.length === 0 && config.values.length === 0) {
      if (config.keys.length === 0 && tableData.columns[0]) {
        config.keys = [
          {
            name: tableData.columns[0],
            index: 0,
            aggr: 'sum'
          }
        ];
      }

      if (config.values.length === 0 && tableData.columns[1]) {
        config.values = [
          {
            name: tableData.columns[1],
            index: 1,
            aggr: 'sum'
          }
        ];
      }
    }
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  transform(tableData: TableData): any {
    const config = this.getConfig();
    this.setDefaultConfig(tableData);
    const ds = new DataSet();
    let dv = ds.createView().source(tableData.rows);

    let firstKey = '';
    if (config.keys && config.keys[0]) {
      firstKey = config.keys[0].name;
    }
    let keys: string[];
    let groups: string[];
    let values: string[];
    let aggregates: string[];

    // set values from config
    if (config.mode !== 'scatterChart') {
      keys = config.keys.map(e => e.name);
      groups = config.groups.map(e => e.name);
      values = config.values.map(v => `${v.name}(${v.aggr})`);
      aggregates = config.values.map(v => (v.aggr === 'avg' ? 'mean' : v.aggr));
    } else {
      const scatter = config.setting.scatterChart;
      if (scatter?.axesInitialized && (!scatter.xAxis || !scatter.yAxis)) {
        return ds.createView().source([]);
      }
      const xAxis = get(config.setting, 'scatterChart.xAxis.name', tableData.columns[0]);
      const yAxis = get(config.setting, 'scatterChart.yAxis.name', tableData.columns[1]);
      const group = get(config.setting, 'scatterChart.group.name');
      keys = xAxis ? [xAxis] : [];
      values = yAxis ? [yAxis] : [];
      groups = group ? [group] : [];
      aggregates = [];
    }

    // keys and groups are categories: parseFloat would merge '2019-01' and '2019-02' into 2019.
    // Scatter mode takes its axes from the setting, so it keeps coercing everything but config.keys.
    const categoryColumns = config.mode !== 'scatterChart' ? [...keys, ...groups] : config.keys.map(e => e.name);
    // Helper columns get names that no column of the result uses.
    const unusedName = (name: string): string =>
      tableData.columns.indexOf(name) === -1 ? name : unusedName(`_${name}`);
    // a category column that is also a value is aggregated from a numeric copy
    const numericCopy = (name: string) => unusedName(`__number__${name}`);
    // AntV keys a group by joining its group-by values with '-', so ('1-2', '3') and ('1', '2-3') would
    // share a key. A JSON-encoded tuple in front of the values keeps every combination apart.
    const keyTuple = unusedName('__keys__');
    const groupTuple = unusedName('__groups__');

    // try coercion to number type
    dv.transform({
      type: 'map',
      // @ts-ignore: TODO - Should write type declaration file.
      callback: row => {
        Object.keys(row).forEach(k => {
          const numberValue = Number.parseFloat(row[k]);
          const coerced = Number.isFinite(numberValue) ? numberValue : row[k];
          if (categoryColumns.indexOf(k) === -1) {
            row[k] = coerced;
          } else if (config.values.some(v => v.name === k)) {
            row[numericCopy(k)] = coerced;
          }
        });
        row[keyTuple] = JSON.stringify(keys.map(k => row[k]));
        row[groupTuple] = JSON.stringify(groups.map(g => row[g]));
        return row;
      }
    });

    // not applicable with type scatter chart
    if (config.mode !== 'scatterChart') {
      // aggregate values
      dv.transform({
        type: 'aggregate',
        fields: config.values.map(v => (categoryColumns.indexOf(v.name) === -1 ? v.name : numericCopy(v.name))),
        operations: aggregates,
        as: values,
        groupBy: [keyTuple, groupTuple, ...keys, ...groups]
      });

      // fill the rows to keep the charts is continuity
      dv.transform({
        type: 'fill-rows',
        groupBy: [keyTuple, groupTuple, ...keys, ...groups],
        fillBy: 'group'
      });

      /**
       * fill the field to keep the charts is continuity
       *
       * before
       * ```
       * [
       *  { x: 0, y: 1 },
       *  { x: 0, y: 2 },
       *  { x: 0, y: 3 },
       *  { x: 0 }
       * ]
       * ```
       * after
       * ```
       * [
       *  { x: 0, y: 1 },
       *  { x: 0, y: 2 },
       *  { x: 0, y: 3 },
       *  { x: 0, y: 0 }
       * //      ^^^^^ filled this
       * ]
       * ```
       */
      config.values
        .map(v => `${v.name}(${v.aggr})`)
        .forEach(field => {
          dv.transform({
            field,
            type: 'impute',
            groupBy: [keyTuple, ...keys],
            method: 'value',
            value: config.mode === 'stackedAreaChart' ? 0 : null
          });
        });
    }

    dv.transform({
      type: 'fold',
      fields: values,
      key: '__key__',
      value: '__value__'
    });

    dv.transform({
      type: 'partition',
      groupBy: [groupTuple, ...groups]
    });

    const groupsData: Array<Record<string, unknown> & { __key__: string }> = [];
    Object.keys(dv.rows).forEach(groupKey => {
      // @ts-ignore: TODO - Should write type declaration file.
      dv.rows[groupKey].forEach(row => {
        const name = config.mode !== 'pieChart' ? row.__key__ : keys.map(k => row[k]).join('.');
        groupsData.push({
          ...row,
          __key__: JSON.stringify([name, ...groups.map(g => row[g])])
        });
      });
    });

    // G2 highlights the series whose __key__ equals the hovered legend text, so __key__ is the label itself.
    const labels = seriesLabels(groupsData.map(row => row.__key__));
    groupsData.forEach(row => (row.__key__ = labels.get(row.__key__)!));

    groupsData.sort(
      (a, b) =>
        // @ts-ignore: TODO - Should write type declaration file.
        dv.origin.findIndex(o => o[firstKey] === a[firstKey]) - dv.origin.findIndex(o => o[firstKey] === b[firstKey])
    );

    // @ts-ignore: TODO - Should write type declaration file.
    console.log(groupsData);
    dv = ds
      .createView({
        state: {
          filterData: null
        }
      })
      // @ts-ignore: TODO - Should write type declaration file.
      .source(groupsData);

    if (config.mode === 'stackedAreaChart' || config.mode === 'pieChart') {
      dv.transform({
        type: 'percent',
        field: '__value__',
        dimension: '__key__',
        groupBy: [keyTuple, ...keys],
        as: '__percent__'
      });
    }
    return dv;
  }
}
