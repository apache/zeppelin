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

/**
 * How a TABLE result is read into columns and rows. It imports nothing, so a table can be read without Angular and
 * without the chart library.
 */

const TAB = 9;
const LF = 10;
const CR = 13;
const QUOTE = 34;

export interface TableColumnRef {
  name: string;
  index?: number;
}

export interface TableColumns {
  columns: string[];
  /** Missing, or of another length, when the rows are kept under the column names. */
  columnKeys?: string[];
}

export type TableRow = Record<string, string | number | null | undefined>;

interface ParsedTable {
  columns: string[];
  columnKeys: string[];
  rows: Array<Record<string, string | undefined>>;
}

/** The rows of cells of a TSV text: quoted cells, CRLF, short rows as they are. */
const parseTsvRows = (text: string): string[][] => {
  let end = text.length;
  if (end === 0) {
    return [];
  }
  if (text.charCodeAt(end - 1) === LF) {
    end--;
  }
  if (end > 0 && text.charCodeAt(end - 1) === CR) {
    end--;
  }

  const rows: string[][] = [];
  let row: string[] = [];
  let i = 0;

  while (i <= end) {
    if (i === end) {
      row.push('');
      break;
    }

    let field: string;
    if (text.charCodeAt(i) === QUOTE) {
      i++;
      const start = i;
      let hasEscapedQuote = false;
      while (i < end) {
        if (text.charCodeAt(i) === QUOTE) {
          if (i + 1 < end && text.charCodeAt(i + 1) === QUOTE) {
            hasEscapedQuote = true;
            i += 2;
            continue;
          }
          break;
        }
        i++;
      }
      const raw = text.slice(start, i);
      field = hasEscapedQuote ? raw.replace(/""/g, '"') : raw;
      if (i < end && text.charCodeAt(i) === QUOTE) {
        i++;
      }
      const trailingTextStart = i;
      while (i < end) {
        const c = text.charCodeAt(i);
        if (c === TAB || c === LF || c === CR) {
          break;
        }
        i++;
      }
      if (i > trailingTextStart) {
        field = text.slice(start - 1, i);
      }
    } else {
      const start = i;
      while (i < end) {
        const c = text.charCodeAt(i);
        if (c === TAB || c === LF || c === CR) {
          break;
        }
        i++;
      }
      field = text.slice(start, i);
    }

    row.push(field);

    if (i >= end) {
      break;
    }

    const sep = text.charCodeAt(i);
    i++;
    if (sep === TAB) {
      continue;
    }
    if (sep === CR && i < end && text.charCodeAt(i) === LF) {
      i++;
    }
    rows.push(row);
    row = [];
  }

  if (row.length > 0) {
    rows.push(row);
  }
  return rows;
};

const buildColumnKeys = (columns: string[]): string[] => {
  const reserved = new Set<string>(columns);
  const used = new Set<string>();
  return columns.map((col, index) => {
    if (!used.has(col)) {
      used.add(col);
      return col;
    }
    let suffix = index;
    let key = `${col}__${suffix}`;
    while (reserved.has(key) || used.has(key)) {
      suffix++;
      key = `${col}__${suffix}`;
    }
    used.add(key);
    return key;
  });
};

/** The key under which each column's cells are kept in the rows: its name, or another key for a repeated name. */
export const getTableColumnKeys = (tableData: TableColumns): string[] =>
  tableData.columnKeys && tableData.columnKeys.length === tableData.columns.length
    ? tableData.columnKeys
    : tableData.columns;

export const resolveTableColumnKey = (tableData: TableColumns, column: TableColumnRef): string => {
  const columnKeys = getTableColumnKeys(tableData);
  if (
    typeof column.index === 'number' &&
    column.index >= 0 &&
    column.index < tableData.columns.length &&
    tableData.columns[column.index] === column.name
  ) {
    return columnKeys[column.index];
  }
  const firstMatch = tableData.columns.indexOf(column.name);
  return firstMatch !== -1 ? columnKeys[firstMatch] : column.name;
};

/** Parses a TABLE result as TSV with a header row. Columns that share a name keep their own values. */
export const parseTable = (data: string): ParsedTable => {
  const [columns = [], ...dataRows] = parseTsvRows(data || '');
  const columnKeys = buildColumnKeys(columns);
  const rows = dataRows.map(cells => {
    const row: Record<string, string | undefined> = {};
    for (let i = 0; i < columnKeys.length; i++) {
      Object.defineProperty(row, columnKeys[i], {
        value: cells[i],
        enumerable: true,
        writable: true,
        configurable: true
      });
    }
    return row;
  });
  return { columns, columnKeys, rows };
};
