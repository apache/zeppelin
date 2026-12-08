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

import { VISUALIZATION } from '@zeppelin/visualization';

import { TableVisualizationComponent } from './table-visualization.component';
import template from './table-visualization.component.html?raw';

const mountTable = async () => {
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
      { provide: VISUALIZATION, useValue: { transformed: { columns: ['city', 'sales'], rows } } }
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
});
