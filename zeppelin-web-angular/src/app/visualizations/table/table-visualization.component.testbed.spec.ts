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

import { NO_ERRORS_SCHEMA, provideZoneChangeDetection } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { FormsModule } from '@angular/forms';
import { NzDropDownModule } from 'ng-zorro-antd/dropdown';
import { NzTableModule } from 'ng-zorro-antd/table';
import { describe, expect, it } from 'vitest';

import { DatasetType } from '@zeppelin/sdk';
import { TableData, VISUALIZATION } from '@zeppelin/visualization';

import { TableVisualizationComponent } from './table-visualization.component';
import template from './table-visualization.component.html?raw';

const mountTable = async (transformed?: {
  columns: string[];
  columnKeys?: string[];
  rows: Record<string, unknown>[];
}) => {
  const rows = [
    { city: 'City1', sales: '1' },
    { city: 'City2', sales: '2' },
    { city: 'City10', sales: '10' }
  ];
  await TestBed.configureTestingModule({
    declarations: [TableVisualizationComponent],
    imports: [FormsModule, NzDropDownModule, NzTableModule],
    providers: [
      provideZoneChangeDetection(),
      { provide: VISUALIZATION, useValue: { transformed: transformed ?? { columns: ['city', 'sales'], rows } } }
    ],
    schemas: [NO_ERRORS_SCHEMA]
  })
    .overrideComponent(TableVisualizationComponent, {
      set: { template, templateUrl: undefined, styles: [], styleUrls: [] }
    })
    .compileComponents();

  const fixture = TestBed.createComponent(TableVisualizationComponent);
  fixture.componentInstance.render();
  fixture.detectChanges();
  await fixture.whenStable();
  fixture.detectChanges();
  const cityHeader = (fixture.nativeElement as HTMLElement).querySelector('thead th') as HTMLElement;
  return { fixture, cityHeader };
};

describe('TableVisualizationComponent header clicks (TestBed)', () => {
  it('opens the filter menu without changing the sort order', async () => {
    const { fixture, cityHeader } = await mountTable();

    const filterIcon = cityHeader.querySelector('.filter-icon') as HTMLElement;
    filterIcon.click();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(filterIcon.classList).toContain('ant-table-filter-open');
    expect(fixture.componentInstance.getColOptionOrThrow('city').sort).toBe('');
    expect(fixture.componentInstance.rows.map(row => row.city)).toEqual(['City1', 'City2', 'City10']);
  });

  it('still sorts when the header itself is clicked', async () => {
    const { fixture, cityHeader } = await mountTable();

    cityHeader.click();
    fixture.detectChanges();

    expect(fixture.componentInstance.getColOptionOrThrow('city').sort).toBe('asc');
    expect(fixture.componentInstance.rows.map(row => row.city)).toEqual(['City1', 'City10', 'City2']);
  });

  it('renders and operates on duplicate column names independently', async () => {
    const tableData = new TableData();
    tableData.loadParagraphResult({ type: DatasetType.TABLE, data: 'a\ta\n1\t20\n2\t10' });
    const { fixture } = await mountTable(tableData);
    const component = fixture.componentInstance;
    const element = fixture.nativeElement as HTMLElement;

    const headers = Array.from(element.querySelectorAll('thead th')).map(th => th.textContent?.trim());
    const cells = () =>
      Array.from(element.querySelectorAll('tbody tr.ant-table-row td')).map(td => td.textContent?.trim());

    expect(headers).toEqual(['a', 'a']);
    expect(cells()).toEqual(['1', '20', '2', '10']);

    // Sort only the second duplicate column ascending
    const headerEls = element.querySelectorAll<HTMLElement>('thead th');
    headerEls[1].click();
    fixture.detectChanges();
    expect(cells()).toEqual(['2', '10', '1', '20']);

    // Filter only the first duplicate column
    component.onTermChange(component.columnDefs[0].key, '1');
    component.onSearch();
    fixture.detectChanges();
    expect(cells()).toEqual(['1', '20']);

    // Aggregate each duplicate column independently
    component.onChangeAggregation('sum', component.columnDefs[0].key);
    component.onChangeAggregation('max', component.columnDefs[1].key);
    expect(component.getColOptionOrThrow(component.columnDefs[0].key).aggregationValue).toBe(3);
    expect(component.getColOptionOrThrow(component.columnDefs[1].key).aggregationValue).toBe('20');
  });
});

describe('TableVisualizationComponent average footer', () => {
  it.each([
    { rows: [], expected: '' },
    { rows: [{ sales: '0' }], expected: '0' },
    { rows: [{ sales: '1' }, { sales: '2' }], expected: '1.5' }
  ])('renders the average as "$expected"', async ({ rows, expected }) => {
    const { fixture, cityHeader } = await mountTable({ columns: ['sales'], rows });
    const filterIcon = cityHeader.querySelector<HTMLElement>('.filter-icon')!;
    filterIcon.click();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const average = Array.from(document.querySelectorAll<HTMLElement>('.th-dropdown li[nz-menu-item]')).find(
      item => item.textContent?.trim() === 'Avg'
    );
    expect(average).toBeDefined();
    average!.click();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const value = (fixture.nativeElement as HTMLElement).querySelector('.aggregation-item > span');
    expect(value?.textContent?.trim()).toBe(expected);
  });
});
