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

import { CdkPortalOutlet } from '@angular/cdk/portal';
import { ChangeDetectorRef, ViewContainerRef } from '@angular/core';
import { GraphConfig } from '@zeppelin/sdk';
import { TableData } from '@zeppelin/visualization';
import { describe, expect, it, vi } from 'vitest';

import { ScatterChartVisualization } from '../../scatter-chart/scatter-chart-visualization';
import { VisualizationScatterSettingComponent } from './scatter-setting.component';

describe('VisualizationScatterSettingComponent', () => {
  function setup(table: TableData) {
    const config = new GraphConfig();
    config.mode = 'scatterChart';
    const visualization = new ScatterChartVisualization({} as CdkPortalOutlet, {} as ViewContainerRef, config);
    const pivot = visualization.getTransformation();
    pivot.setTableData(table);
    const settings = new VisualizationScatterSettingComponent({
      markForCheck: vi.fn()
    } as unknown as ChangeDetectorRef);
    settings.visualization = visualization;
    visualization.configChanged().subscribe(updated => {
      const saved = JSON.parse(JSON.stringify(updated));
      visualization.setConfig(saved);
      pivot.setConfig(saved);
      settings.init();
    });

    settings.init();
    return { settings, pivot };
  }

  it('defaults a newly available Y axis after setting a group on a one-column result', () => {
    const table = new TableData();
    table.columns = ['city'];
    table.rows = [{ city: 'Seoul' }];
    const { settings, pivot } = setup(table);
    expect(settings.field.yAxis).toEqual([]);
    settings.field.group = [settings.columns[0]];
    settings.updateConfig();

    table.columns = ['city', 'sales'];
    table.rows = [{ city: 'Seoul', sales: '30' }];
    pivot.setTableData(table);
    settings.init();

    expect(settings.field.group[0].name).toBe('city');
    expect(settings.field.yAxis).toEqual([settings.columns[1]]);
    expect(pivot.transform(table).rows).toHaveLength(1);
  });

  it('remembers a cleared X axis without suppressing a later Y default', () => {
    const table = new TableData();
    table.columns = ['city'];
    const { settings, pivot } = setup(table);
    settings.clean(settings.field.xAxis);

    table.columns = ['city', 'sales'];
    table.rows = [{ city: 'Seoul', sales: '30' }];
    pivot.setTableData(table);
    settings.init();

    expect(settings.field.xAxis).toEqual([]);
    expect(settings.field.yAxis).toEqual([settings.columns[1]]);
    expect(pivot.transform(table).rows).toEqual([]);

    settings.field.xAxis = [settings.columns[0]];
    settings.updateConfig();
    expect(pivot.transform(table).rows).toHaveLength(1);
  });

  it.each(['xAxis', 'yAxis'] as const)('keeps a cleared %s empty across refresh and saved config reload', axis => {
    const table = new TableData();
    table.columns = ['city', 'sales', 'cost'];
    table.rows = [{ city: 'Seoul', sales: '30', cost: '12' }];
    const { settings, pivot } = setup(table);
    expect(settings.field.xAxis[0].name).toBe('city');
    expect(settings.field.yAxis[0].name).toBe('sales');

    settings.field[axis] = [settings.columns[2]];
    settings.updateConfig();
    expect(settings.field[axis][0].name).toBe('cost');

    settings.clean(settings.field[axis]);
    expect.soft(settings.field[axis]).toEqual([]);
    expect(settings.field[axis === 'xAxis' ? 'yAxis' : 'xAxis']).toHaveLength(1);
    expect(pivot.transform(table).rows).toEqual([]);

    settings.field[axis] = [settings.columns[2]];
    settings.updateConfig();
    expect(settings.field[axis][0].name).toBe('cost');
    expect(pivot.transform(table).rows).toHaveLength(1);
  });
});
