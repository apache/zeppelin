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
import { afterEach, describe, expect, it } from 'vitest';

import { G2VisualizationComponentBase } from './g2-visualization-component-base';
import { Visualization } from './visualization';

class TestChartComponent extends G2VisualizationComponentBase {
  container = new ElementRef(document.createElement('div'));

  constructor(
    private draw: (chart: G2.Chart) => void,
    rows = [
      { x: 1, y: 3 },
      { x: 2, y: 5 }
    ]
  ) {
    super({
      getConfig: () => new GraphConfig(),
      transformed: rows
    } as unknown as Visualization);
    document.body.appendChild(this.container.nativeElement);
    this.chart = new G2.Chart({
      container: this.container.nativeElement,
      width: 400,
      height: 300,
      renderer: 'svg',
      animate: false
    });
  }

  renderBefore(_config: GraphConfig, chart: G2.Chart) {
    chart.axis(false);
    chart.legend(false);
    this.draw(chart);
  }

  refreshSetting() {}
  setScale() {}
}

describe('G2VisualizationComponentBase chart geometry', () => {
  let component: TestChartComponent;

  afterEach(() => {
    component.ngOnDestroy();
    component.container.nativeElement.remove();
  });

  it.each([
    ['line', (chart: G2.Chart) => chart.line().position('x*y')],
    ['interval', (chart: G2.Chart) => chart.interval().position('x*y')]
  ])('records the %s geometry it drew', (geometry, draw) => {
    component = new TestChartComponent(draw);
    component.render();

    expect(component.container.nativeElement.dataset.chartGeometry).toBe(geometry);
  });

  it('records no geometry when there are no rows to draw', () => {
    component = new TestChartComponent(chart => chart.line().position('x*y'), []);
    component.render();

    expect(component.container.nativeElement.dataset.chartGeometry).toBe('');
  });
});
