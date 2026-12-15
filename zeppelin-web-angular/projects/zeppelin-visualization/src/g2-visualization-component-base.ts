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

import { Component, ElementRef, OnDestroy } from '@angular/core';

import * as G2 from '@antv/g2';

import { GraphConfig } from '@zeppelin/sdk';
import { resolveTableColumnKey, TableData } from './table-data';
import { Visualization } from './visualization';

@Component({
  template: '',
  standalone: false
})
export abstract class G2VisualizationComponentBase implements OnDestroy {
  abstract container: ElementRef<HTMLDivElement>;
  chart?: G2.Chart | null;
  config?: GraphConfig;

  constructor(public visualization: Visualization) {}

  abstract renderBefore(config: GraphConfig, chart: G2.Chart): void;

  abstract refreshSetting(config: GraphConfig): void;
  abstract setScale(chart: G2.Chart): void;

  render() {
    this.config = this.visualization.getConfig();
    this.refreshSetting(this.config);
    const chart = this.initChart(this.config);
    chart.source(this.visualization.transformed);
    // Without a type, G2 reads date-like series such as '2019-01-01' as a time axis and draws no legend.
    chart.scale('__key__', { type: 'cat' });
    this.renderBefore(this.config, chart);
    chart.render();
    this.recordGeometry(chart);
    this.renderAfter(this.config);
  }

  /** Records the geometry types G2 drew, so tests can check the chart kind instead of the hosting component. */
  private recordGeometry(chart: G2.Chart): void {
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    const geoms: Array<{ get(prop: 'type'): string }> = (chart as any).get('geoms') || [];
    this.container.nativeElement.dataset.chartGeometry = geoms.map(geom => geom.get('type')).join(' ');
  }

  renderAfter(_config: GraphConfig): void {}

  getKey(): string {
    if (!this.config) {
      throw new Error(`Can't find the config, Please make sure on correct assignment.`);
    }
    const tableData = this.visualization.getTransformation?.().dataset as TableData | null | undefined;
    if (this.config.mode === 'scatterChart') {
      const xAxis = this.config.setting?.scatterChart?.xAxis;
      if (xAxis) {
        return tableData ? resolveTableColumnKey(tableData, xAxis) : xAxis.name;
      }
    }
    let key = '';
    if (this.config.keys && this.config.keys[0]) {
      key = tableData ? resolveTableColumnKey(tableData, this.config.keys[0]) : this.config.keys[0].name;
    }
    return key;
  }

  refresh(): void {
    if (!this.chart) {
      throw new Error(`Can't find the chart, Please make sure on correct assignment.`);
    }
    this.config = this.visualization.getConfig();
    this.chart.changeHeight(this.config.height || 400);
    setTimeout(() => {
      if (!this.chart) {
        throw new Error('Can not refresh the chart, Please make sure on correct assignment.');
      }
      this.setScale(this.chart);
      this.chart.forceFit();
    });
  }

  initChart(config: GraphConfig) {
    if (this.chart) {
      this.chart.clear();
    } else {
      if (this.container && this.container.nativeElement) {
        this.chart = new G2.Chart({
          forceFit: true,
          container: this.container.nativeElement,
          height: config.height || 400,
          padding: {
            top: 80,
            left: 50,
            right: 50,
            bottom: 50
          }
        });
        this.chart.legend({
          position: 'top-right'
          // eslint-disable-next-line
        } as any);
      } else {
        throw new Error(`Can't find the container, Please make sure on correct assignment.`);
      }
    }
    return this.chart;
  }

  ngOnDestroy(): void {
    if (this.chart) {
      this.chart.destroy();
      this.chart = null;
    }
  }
}
