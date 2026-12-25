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

import { ElementRef } from '@angular/core';
import * as G2 from '@antv/g2';
import { GraphConfig } from '@zeppelin/sdk';
import { PivotTransformation, TableData, Visualization } from '@zeppelin/visualization';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { VisualizationPivotSettingComponent } from '../common/pivot-setting/pivot-setting.component';
import { PieChartVisualizationComponent } from './pie-chart-visualization.component';

describe('PieChartVisualizationComponent', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('keeps inherited object names in the legend with distinct slice colors', () => {
    vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue({
      save: vi.fn(),
      restore: vi.fn(),
      measureText: (text: string) => ({ width: text.length * 7 })
    } as unknown as CanvasRenderingContext2D);

    const config = new GraphConfig();
    config.mode = 'pieChart';
    config.keys = [{ name: 'category', index: 0, aggr: 'sum' }];
    config.values = [{ name: 'sales', index: 1, aggr: 'sum' }];
    const table = new TableData();
    table.columns = ['category', 'sales'];
    table.rows = [
      { category: 'constructor', sales: '10' },
      { category: 'toString', sales: '20' },
      { category: 'normal', sales: '30' }
    ];

    const visualization = {
      getConfig: () => config,
      transformed: new PivotTransformation(config).transform(table)
    } as Visualization;
    const component = new PieChartVisualizationComponent(visualization);
    component.pivotSettingComponent = { init: vi.fn() } as unknown as VisualizationPivotSettingComponent;
    const container = document.createElement('div');
    component.container = new ElementRef(container);
    const chart = new G2.Chart({ container, width: 600, height: 400, renderer: 'svg', animate: false });
    component.chart = chart;

    try {
      component.render();
      const legends = chart.get('legendController').legends;
      const entries = Object.values(legends)
        .flat()
        .flatMap(legend => legend.get('items'));
      expect.soft(entries).toMatchObject([{ value: 'constructor' }, { value: 'toString' }, { value: 'normal' }]);
      const colors = chart
        .get('geoms')[0]
        .get('dataArray')
        ?.flat()
        .map(point => point.color);
      expect(colors).toEqual([expect.any(String), expect.any(String), expect.any(String)]);
      expect(new Set(colors).size).toBe(3);
    } finally {
      component.ngOnDestroy();
    }
  });
});
