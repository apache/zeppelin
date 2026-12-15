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

import {
  AfterViewInit,
  ChangeDetectionStrategy,
  ChangeDetectorRef,
  Component,
  ElementRef,
  Inject,
  OnInit,
  ViewChild
} from '@angular/core';
import * as G2 from '@antv/g2';
import { GraphConfig } from '@zeppelin/sdk';

import { get } from 'lodash';

import {
  G2VisualizationComponentBase,
  resolveTableColumnKey,
  TableData,
  Visualization,
  VISUALIZATION
} from '@zeppelin/visualization';

import { VisualizationScatterSettingComponent } from '../common/scatter-setting/scatter-setting.component';
import { calcTickCount } from '../common/util/calc-tick-count';

@Component({
  selector: 'zeppelin-scatter-chart-visualization',
  templateUrl: './scatter-chart-visualization.component.html',
  styleUrls: ['./scatter-chart-visualization.component.less'],
  changeDetection: ChangeDetectionStrategy.OnPush,
  standalone: false
})
export class ScatterChartVisualizationComponent extends G2VisualizationComponentBase implements OnInit, AfterViewInit {
  @ViewChild('container', { static: false }) container!: ElementRef<HTMLDivElement>;
  @ViewChild(VisualizationScatterSettingComponent, { static: false })
  scatterSettingComponent!: VisualizationScatterSettingComponent;

  constructor(
    @Inject(VISUALIZATION) public visualization: Visualization,
    private cdr: ChangeDetectorRef
  ) {
    super(visualization);
  }

  refreshSetting(_config: GraphConfig) {
    this.scatterSettingComponent.init();
    this.cdr.markForCheck();
  }

  setScale(chart: G2.Chart) {
    const key = this.getKey();
    const tickCount = calcTickCount(this.container.nativeElement);
    chart.scale(key, {
      tickCount,
      type: 'cat'
    });
  }

  renderBefore(config: GraphConfig, chart: G2.Chart) {
    const key = this.getKey();
    const sizeItem = get(config.setting, 'scatterChart.size');
    const tableData = this.visualization.getTransformation?.().dataset as TableData | null | undefined;
    const size = sizeItem ? (tableData ? resolveTableColumnKey(tableData, sizeItem) : sizeItem.name) : undefined;
    this.setScale(chart);
    chart.tooltip({
      crosshairs: {
        type: 'cross'
      }
    });
    chart.legend('__value__', false);
    // point
    const geom = chart
      .point()
      .position(`${key}*__value__`)
      .color('__key__')
      // .adjust('jitter')
      .opacity(0.65)
      .shape('circle');

    if (size) {
      this.setPointSize(geom, size);
      chart.legend(size, false);
      geom.tooltip('__key__*__value__', (name: string, value: number) => ({ name, value: String(value) }));
    }
  }

  private setPointSize(geom: G2.Geom, field: string): void {
    const rows: ReadonlyArray<Record<string, unknown>> = this.visualization.transformed.rows;
    let min = Infinity;
    let max = -Infinity;
    for (const row of rows) {
      let value = row[field];
      // The categorical X axis keeps numeric values as strings.
      if (typeof value === 'string') {
        const text = value.trim();
        value = text === '' ? NaN : Number(text);
      }
      if (typeof value !== 'number' || !Number.isFinite(value)) {
        // Keep G2's existing mapping for nonnumeric fields.
        geom.size(field);
        return;
      }
      min = Math.min(min, value);
      max = Math.max(max, value);
    }

    if (min >= max) {
      geom.size(field);
      return;
    }

    // G2 receives a radius. Interpolate its square so that the area changes linearly
    // while keeping the existing 1–10 px radius range.
    const minRadiusSquared = 1;
    const maxRadiusSquared = 100;
    geom.size(field, (value: number | string) => {
      const fraction = (Number(value) - min) / (max - min);
      return Math.sqrt(minRadiusSquared + fraction * (maxRadiusSquared - minRadiusSquared));
    });
  }

  ngOnInit() {
    // The settings panel binds to config before the chart renders in ngAfterViewInit.
    this.config = this.visualization.getConfig();
  }

  ngAfterViewInit() {
    this.render();
  }
}
