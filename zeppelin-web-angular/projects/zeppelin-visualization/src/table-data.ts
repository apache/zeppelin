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

import { DatasetType, ParagraphIResultsMsgItem } from '@zeppelin/sdk';
import { DataSet } from './data-set';
import { parseTable } from './table-columns';

export { getTableColumnKeys, resolveTableColumnKey } from './table-columns';
export type { TableColumnRef } from './table-columns';

export class TableData extends DataSet {
  columns: string[] = [];
  columnKeys: string[] = [];
  rows: ReturnType<typeof parseTable>['rows'] = [];

  loadParagraphResult({ data, type }: ParagraphIResultsMsgItem): void {
    if (type !== DatasetType.TABLE) {
      console.error('Can not load paragraph result');
      return;
    }
    const { columns, columnKeys, rows } = parseTable(data);
    this.columns = columns;
    this.columnKeys = columnKeys;
    this.rows = rows;
  }
}
