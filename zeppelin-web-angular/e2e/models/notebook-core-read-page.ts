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

import { Locator, Page } from '@playwright/test';
import { BasePage } from './base-page';

const NOTEBOOK_CORE_READ_QUERY = 'notebookCoreRead';

/** The private read route once per renderer, with the `data-renderer` its entry settles on. */
export const NOTEBOOK_CORE_READ_BRANCHES = [
  { label: 'Angular', query: '', renderer: 'angular' },
  { label: 'React', query: 'notebookCoreReact', renderer: 'react-mounted' }
] as const;

/** The Angular component that hosts each chart mode of a TABLE result. */
const CHART_HOSTS: Record<string, string> = {
  multiBarChart: 'zeppelin-bar-chart-visualization',
  pieChart: 'zeppelin-pie-chart-visualization',
  lineChart: 'zeppelin-line-chart-visualization',
  stackedAreaChart: 'zeppelin-area-chart-visualization',
  scatterChart: 'zeppelin-scatter-chart-visualization'
};

export class NotebookCoreReadPage extends BasePage {
  readonly view: Locator;
  readonly title: Locator;
  readonly paragraphs: Locator;
  readonly paragraphTitles: Locator;
  readonly results: Locator;
  readonly unsupportedResults: Locator;
  readonly permissions: Locator;
  readonly error: Locator;
  readonly revisionBadge: Locator;
  readonly editableNotebook: Locator;
  readonly editableParagraphs: Locator;
  readonly entry: Locator;
  readonly skeleton: Locator;

  constructor(page: Page) {
    super(page);
    this.view = page.getByTestId('notebook-core-read');
    this.title = this.view.getByRole('heading', { level: 2 });
    this.paragraphs = page.getByTestId('notebook-core-read-paragraph');
    this.paragraphTitles = this.paragraphs.getByRole('heading', { level: 3 });
    this.results = page.getByTestId('notebook-core-read-result');
    this.unsupportedResults = page.getByTestId('notebook-core-read-unsupported-result');
    this.permissions = page.getByTestId('notebook-core-read-permissions');
    this.error = page.getByTestId('notebook-core-read-error');
    this.revisionBadge = page.getByTestId('notebook-core-read-revision');
    this.editableNotebook = page.locator('zeppelin-notebook');
    this.editableParagraphs = page.locator('zeppelin-notebook-paragraph');
    this.entry = page.getByTestId('notebook-core-entry');
    this.skeleton = page.getByTestId('notebook-read-skeleton');
  }

  /** The read status as either renderer shows it. */
  readStatus(status: string): Locator {
    return this.view
      .and(this.page.locator(`[data-status="${status}"]`))
      .or(this.skeleton.locator(`[data-read-status="${status}"]`));
  }

  /** A note or revision id as either renderer shows it. */
  shows(id: string): Locator {
    return this.view
      .and(this.page.locator(`[data-note-id="${id}"], [data-revision-id="${id}"]`))
      .or(this.skeleton.getByText(id, { exact: true }));
  }

  /** The rendered chart of a saved TABLE result; G2 draws into a canvas. */
  resultChart(index: number): Locator {
    return this.results.nth(index).locator('canvas').first();
  }

  /**
   * The visualization mode of the chart a saved TABLE result actually drew, or null when it drew none. The Angular
   * renderer hosts each chart mode in its own component; the React renderer must expose the mode it drew when
   * ZEPPELIN-6729 implements charts.
   */
  async resultChartMode(index: number): Promise<string | null> {
    const result = this.results.nth(index);
    for (const [mode, host] of Object.entries(CHART_HOSTS)) {
      if (await result.locator(host).locator('canvas').first().isVisible()) {
        return mode;
      }
    }
    return null;
  }

  resultTable(index: number): Locator {
    return this.results.nth(index).getByRole('table');
  }

  /**
   * Records every `status/connected` pair the view shows from now on. A state that lasts only until the
   * Shell reconnects can be gone before a polling assertion sees it.
   */
  async recordStates(): Promise<() => Promise<string[]>> {
    await this.view.evaluate(view => {
      const states: string[] = [];
      const record = () => states.push(`${view.dataset.status}/${view.dataset.connected}`);
      new MutationObserver(record).observe(view, {
        attributes: true,
        attributeFilter: ['data-status', 'data-connected']
      });
      Object.assign(window, { coreReadStates: states });
    });
    return () => this.page.evaluate(() => (window as unknown as { coreReadStates: string[] }).coreReadStates);
  }

  /**
   * Marks the current entry element. The returned check tells whether the entry on the page is still that
   * element.
   */
  async markEntry(): Promise<() => Promise<boolean>> {
    await this.entry.evaluate(entry => Object.assign(entry, { coreEntryMark: true }));
    return () => this.entry.evaluate(entry => 'coreEntryMark' in entry);
  }

  /** Changes only the hash, so the Shell and its socket stay up. */
  async open(noteId: string, revisionId?: string, query = ''): Promise<void> {
    const path = revisionId ? `/notebook/${noteId}/revision/${revisionId}` : `/notebook/${noteId}`;
    await this.page.goto(`/#${path}?${[NOTEBOOK_CORE_READ_QUERY, query].filter(Boolean).join('&')}`);
  }

  async openEditable(noteId: string, query = ''): Promise<void> {
    await this.page.goto(`/#/notebook/${noteId}${query ? `?${query}` : ''}`);
  }
}
