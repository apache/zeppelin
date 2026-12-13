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

import { getTableColumnKeys, resolveTableColumnKey, TableData } from './table-data';
import { Transformation } from './transformation';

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
      if (config.keys.length === 0 && tableData.columns.length > 0) {
        config.keys = [
          {
            name: tableData.columns[0],
            index: 0,
            aggr: 'sum'
          }
        ];
      }

      if (config.values.length === 0 && tableData.columns.length > 1) {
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

    let keys: string[];
    let groups: string[];
    let valueFields: string[];
    let values: string[];
    let aggregates: string[];
    let scatterYLabel: string | undefined;
    const aggregationLabels = new Map<string, string>();

    // set values from config
    if (config.mode !== 'scatterChart') {
      keys = config.keys.map(e => resolveTableColumnKey(tableData, e));
      groups = config.groups.map(e => resolveTableColumnKey(tableData, e));
      valueFields = config.values.map(v => resolveTableColumnKey(tableData, v));
      const usedFields = new Set(getTableColumnKeys(tableData));
      values = config.values.map((v, index) => {
        let key = JSON.stringify([valueFields[index], v.aggr]);
        while (usedFields.has(key)) {
          key = `_${key}`;
        }
        usedFields.add(key);
        aggregationLabels.set(key, `${v.name}(${v.aggr})`);
        return key;
      });
      aggregates = config.values.map(v => (v.aggr === 'avg' ? 'mean' : v.aggr));
    } else {
      const columnKeys = getTableColumnKeys(tableData);
      const xAxisItem = get(config.setting, 'scatterChart.xAxis');
      const yAxisItem = get(config.setting, 'scatterChart.yAxis');
      const groupItem = get(config.setting, 'scatterChart.group');
      const xAxis = xAxisItem ? resolveTableColumnKey(tableData, xAxisItem) : columnKeys[0];
      const yAxis = yAxisItem ? resolveTableColumnKey(tableData, yAxisItem) : columnKeys[1];
      const group = groupItem ? resolveTableColumnKey(tableData, groupItem) : undefined;
      scatterYLabel = yAxisItem ? yAxisItem.name : tableData.columns[1];
      keys = xAxis !== undefined ? [xAxis] : [];
      valueFields = yAxis !== undefined ? [yAxis] : [];
      values = valueFields;
      groups = group !== undefined ? [group] : [];
      aggregates = [];
    }

    const firstKey = keys[0] ?? '';

    // try coercion to number type
    dv.transform({
      type: 'map',
      // @ts-ignore: TODO - Should write type declaration file.
      callback: row => {
        Object.keys(row).forEach(k => {
          if (keys.indexOf(k) === -1) {
            const numberValue = Number.parseFloat(row[k]);
            row[k] = Number.isFinite(numberValue) ? numberValue : row[k];
          }
        });
        return row;
      }
    });

    // not applicable with type scatter chart
    if (config.mode !== 'scatterChart') {
      // aggregate values
      dv.transform({
        type: 'aggregate',
        fields: valueFields,
        operations: aggregates,
        as: values,
        groupBy: [...keys, ...groups]
      });

      // fill the rows to keep the charts is continuity
      dv.transform({
        type: 'fill-rows',
        groupBy: [...keys, ...groups],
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
      values.forEach(field => {
        dv.transform({
          field,
          type: 'impute',
          groupBy: keys,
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
      groupBy: groups
    });

    // @ts-ignore: TODO - Should write type declaration file.
    const groupsData = [];
    const seriesLabels = new Map<string, string>();
    const usedSeriesLabels = new Set<string>();
    Object.keys(dv.rows).forEach(groupKey => {
      const groupName = groupKey.replace(/^_/, '');
      // @ts-ignore: TODO - Should write type declaration file.
      dv.rows[groupKey].forEach(row => {
        const getKey = () => {
          if (config.mode === 'pieChart') {
            const keyName = keys.map(k => row[k]).join('.');
            return groupName ? `${keyName}.${groupName}` : keyName;
          }
          if (config.mode === 'scatterChart') {
            const label = scatterYLabel ?? row.__key__;
            return groupName ? `${label}.${groupName}` : label;
          }

          const key = JSON.stringify([row.__key__, groupKey]);
          if (!seriesLabels.has(key)) {
            const aggregationLabel = aggregationLabels.get(row.__key__) ?? row.__key__;
            const baseLabel = groupName ? `${aggregationLabel}.${groupName}` : aggregationLabel;
            let label = baseLabel;
            let suffix = 2;
            // G2 uses formatted labels for legend filtering, so those must be distinct too.
            while (usedSeriesLabels.has(label)) {
              label = `${baseLabel} (${suffix++})`;
            }
            usedSeriesLabels.add(label);
            seriesLabels.set(key, label);
          }
          return key;
        };
        groupsData.push({
          ...row,
          __key__: getKey()
        });
      });
    });

    // @ts-ignore: TODO - Should write type declaration file.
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
        groupBy: keys,
        as: '__percent__'
      });
    }
    return Object.assign(dv, { seriesLabels });
  }
}
