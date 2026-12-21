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

import { CdkDragDrop } from '@angular/cdk/drag-drop';
import { ChangeDetectionStrategy, ChangeDetectorRef, Component, Input, OnInit } from '@angular/core';

import { GraphConfig, VisualizationScatterChart } from '@zeppelin/sdk';
import { TableData, Visualization } from '@zeppelin/visualization';

@Component({
  selector: 'zeppelin-visualization-scatter-setting',
  templateUrl: './scatter-setting.component.html',
  styleUrls: ['./scatter-setting.component.less'],
  changeDetection: ChangeDetectionStrategy.OnPush,
  standalone: false
})
export class VisualizationScatterSettingComponent implements OnInit {
  @Input() visualization!: Visualization;

  config!: GraphConfig;
  columns: Array<NonNullable<VisualizationScatterChart['xAxis']>> = [];

  field: {
    xAxis: Array<Exclude<VisualizationScatterChart['xAxis'], undefined>>;
    yAxis: Array<Exclude<VisualizationScatterChart['yAxis'], undefined>>;
    group: Array<Exclude<VisualizationScatterChart['group'], undefined>>;
    size: Array<Exclude<VisualizationScatterChart['size'], undefined>>;
  } = {
    xAxis: [],
    yAxis: [],
    group: [],
    size: []
  };

  // eslint-disable-next-line
  drop(event: CdkDragDrop<any[]>) {
    this.clean(event.container.data, false);
    event.container.data.push(event.previousContainer.data[event.previousIndex]);
    this.cdr.markForCheck();
    this.updateConfig();
  }

  clean(data: unknown[], update = true): void {
    const hadField = data.length > 0;
    data.length = 0;
    if (update && hadField) {
      this.updateConfig(data);
    }
    this.cdr.markForCheck();
  }

  noReturnPredicate() {
    return false;
  }

  updateConfig(clearedField?: unknown[]) {
    if (!this.visualization.configChange$) {
      throw new Error('configChange$ is not defined');
    }
    if (!this.config.setting.scatterChart) {
      this.config.setting.scatterChart = {};
    }
    const scatterSetting = this.config.setting.scatterChart;
    scatterSetting.xAxis = this.field.xAxis[0];
    scatterSetting.yAxis = this.field.yAxis[0];
    scatterSetting.xAxisCleared =
      !scatterSetting.xAxis && (clearedField === this.field.xAxis || scatterSetting.xAxisCleared);
    scatterSetting.yAxisCleared =
      !scatterSetting.yAxis && (clearedField === this.field.yAxis || scatterSetting.yAxisCleared);
    scatterSetting.size = this.field.size[0];
    scatterSetting.group = this.field.group[0];
    this.visualization.configChange$.next(this.config);
  }

  constructor(private cdr: ChangeDetectorRef) {}

  init() {
    const tableData = this.visualization.getTransformation().getTableData() as TableData;
    this.config = this.visualization.getConfig();
    this.columns = tableData.columns.map((name, index) => ({
      name,
      index,
      aggr: 'sum'
    }));

    const scatter = this.config.setting.scatterChart;
    const xAxis = scatter?.xAxisCleared ? undefined : (scatter?.xAxis ?? this.columns[0]);
    const yAxis = scatter?.yAxisCleared ? undefined : (scatter?.yAxis ?? this.columns[1]);
    this.field.xAxis = xAxis ? [xAxis] : [];
    this.field.yAxis = yAxis ? [yAxis] : [];
    this.field.group = scatter?.group ? [scatter.group] : [];
    this.field.size = scatter?.size ? [scatter.size] : [];
    this.cdr.markForCheck();
  }

  ngOnInit() {
    this.init();
  }
}
