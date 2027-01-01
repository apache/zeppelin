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

// @antv/data-set 0.10 ships JavaScript only. Describe the operations used by the notebook pivot.
declare module '@antv/data-set' {
  type Row = import('./table-columns').TableRow;
  type FoldedRow = import('./pivot-core').PivotRow;

  type Transform =
    | { type: 'map'; callback: (row: Row) => Row }
    | { type: 'aggregate'; fields: string[]; operations: string[]; as: string[]; groupBy: string[] }
    | { type: 'fill-rows'; groupBy: string[]; fillBy: 'group' }
    | { type: 'impute'; field: string; groupBy: string[]; method: 'value'; value: number | null }
    | { type: 'percent'; field: string; dimension: string; groupBy: string[]; as: string };

  interface View<R extends Row> {
    rows: R[];
    origin: Row[];
    transform(options: Transform): this;
    transform(options: { type: 'fold'; fields: string[]; key: '__key__'; value: '__value__' }): View<FoldedRow>;
    transform(options: { type: 'partition'; groupBy: string[] }): { rows: Record<string, R[]> };
  }

  export class DataSet {
    createView(options?: { state: Record<string, unknown> }): {
      source<R extends Row>(rows: R[]): View<R>;
    };
  }
}
