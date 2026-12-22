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

import { ChangeDetectorRef, ElementRef } from '@angular/core';
import * as G2 from '@antv/g2';
import { GraphConfig } from '@zeppelin/sdk';
import { PivotTransformation, TableData, Visualization } from '@zeppelin/visualization';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { VisualizationPivotSettingComponent } from '../common/pivot-setting/pivot-setting.component';
import { VisualizationXAxisSettingComponent } from '../common/x-axis-setting/x-axis-setting.component';
import { LineChartVisualizationComponent } from './line-chart-visualization.component';

describe('LineChartVisualizationComponent', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('clears the line after its last key is removed and redraws when a key is added', () => {
    vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue({
      save: vi.fn(),
      restore: vi.fn(),
      measureText: (text: string) => ({ width: text.length * 7 })
    } as unknown as CanvasRenderingContext2D);

    const config = new GraphConfig();
    config.mode = 'lineChart';
    const key = { name: 'k', index: 0, aggr: 'sum' };
    config.keys = [key];
    config.values = [{ name: 'v', index: 1, aggr: 'sum' }];
    const table = new TableData();
    table.columns = ['k', 'v'];
    table.rows = [
      { k: 'a', v: '1' },
      { k: 'b', v: '3' }
    ];
    const pivot = new PivotTransformation(config);
    const visualization = { getConfig: () => config, transformed: pivot.transform(table) } as Visualization;
    const component = new LineChartVisualizationComponent(visualization, {
      markForCheck: vi.fn()
    } as unknown as ChangeDetectorRef);
    component.pivotSettingComponent = { init: vi.fn() } as unknown as VisualizationPivotSettingComponent;
    component.xAxisSettingComponent = { init: vi.fn() } as unknown as VisualizationXAxisSettingComponent;
    const container = document.createElement('div');
    component.container = new ElementRef(container);
    const chart = new G2.Chart({ container, width: 600, height: 400, renderer: 'svg', animate: false });
    component.chart = chart;

    try {
      component.render();
      expect(chart.get('geoms')).toHaveLength(1);
      config.keys = [];
      visualization.transformed = pivot.transform(table);
      component.render();
      expect(chart.get('geoms')).toHaveLength(0);
      config.keys = [key];
      visualization.transformed = pivot.transform(table);
      component.render();
      expect(chart.get('geoms')[0].get('dataArray')?.flat()).toHaveLength(2);
    } finally {
      component.ngOnDestroy();
    }
  });
});
