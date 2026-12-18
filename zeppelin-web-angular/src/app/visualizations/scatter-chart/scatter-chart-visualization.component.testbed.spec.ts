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

import { NO_ERRORS_SCHEMA, provideZoneChangeDetection } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { GraphConfig } from '@zeppelin/sdk';
import { VISUALIZATION } from '@zeppelin/visualization';
import { describe, expect, it, vi } from 'vitest';

import { ScatterChartVisualizationComponent } from './scatter-chart-visualization.component';
import template from './scatter-chart-visualization.component.html?raw';

describe('Scatter chart settings on first display', () => {
  it.each([true, false])('restores the panel with optionOpen=%s', async optionOpen => {
    const config = new GraphConfig();
    config.mode = 'scatterChart';
    config.optionOpen = optionOpen;

    await TestBed.configureTestingModule({
      declarations: [ScatterChartVisualizationComponent],
      providers: [provideZoneChangeDetection(), { provide: VISUALIZATION, useValue: { getConfig: () => config } }],
      schemas: [NO_ERRORS_SCHEMA]
    })
      .overrideComponent(ScatterChartVisualizationComponent, {
        set: { template, templateUrl: undefined, styles: [], styleUrls: [] }
      })
      .compileComponents();

    const fixture = TestBed.createComponent(ScatterChartVisualizationComponent);
    // The panel must reflect the saved state before G2 draws the chart.
    vi.spyOn(fixture.componentInstance, 'render').mockImplementation(() => undefined);
    fixture.detectChanges();

    const panel = (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>('.vis-tools');
    expect(panel?.hidden).toBe(!optionOpen);
  });
});
