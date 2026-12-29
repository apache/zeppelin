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

import { removeUnknownFields, setDefaultPivotConfig, transformConfiguredPivot } from './pivot-core';
import { TableData } from './table-data';
import { Transformation } from './transformation';

export { seriesLabels } from './pivot-core';

/** The pivot as a Transformation. The pivot itself lives in pivot-core. */
export class PivotTransformation extends Transformation {
  constructor(config: GraphConfig) {
    super(config);
  }

  removeUnknown(array: Array<{ name: string }>, tableData: TableData): void {
    removeUnknownFields(array, tableData);
  }

  setDefaultConfig(tableData: TableData) {
    setDefaultPivotConfig(this.getConfig(), tableData, fields => this.removeUnknown(fields, tableData));
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  transform(tableData: TableData): any {
    const config = this.getConfig();
    this.setDefaultConfig(tableData);
    return transformConfiguredPivot(config, tableData);
  }
}
