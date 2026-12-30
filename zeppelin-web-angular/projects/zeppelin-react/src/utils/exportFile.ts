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

import type { TableData } from './tableUtils';

const EXCEL_TYPE = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet;charset=UTF-8';
const EXCEL_EXTENSION = '.xlsx';

export const exportFile = async (tableData: TableData, type: 'csv' | 'xlsx') => {
  if (!tableData?.rows || tableData.rows.length === 0) {
    return;
  }

  const { saveAs } = await import('file-saver');

  if (type === 'xlsx') {
    const XLSX = await import('xlsx-js-style');

    const wb = XLSX.utils.book_new();
    const ws = XLSX.utils.aoa_to_sheet([tableData.columnNames, ...tableData.rows]);
    XLSX.utils.book_append_sheet(wb, ws, 'Sheet1');

    const excelBuffer = XLSX.write(wb, {
      bookType: 'xlsx',
      type: 'array'
    });

    const blob = new Blob([excelBuffer], { type: EXCEL_TYPE });
    saveAs(blob, `export${EXCEL_EXTENSION}`);
  } else {
    const escapeCell = (value: string) => (/[",\r\n]/.test(value) ? `"${value.replace(/"/g, '""')}"` : value);
    const csvRow = (row: string[]) => row.map(escapeCell).join(',');
    const content = [csvRow(tableData.columnNames), ...tableData.rows.map(csvRow)].join('\n');

    // Excel reads a CSV without a BOM in the system code page, garbling non-ASCII data. The
    // Angular and classic exports write one for the same reason (ZEPPELIN-672).
    const BOM = '\uFEFF';
    const blob = new Blob([BOM, content], { type: 'text/plain;charset=utf-8' });
    saveAs(blob, `export.${type}`);
  }
};
