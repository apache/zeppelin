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

import { expect, Locator, Page, test } from '@playwright/test';
import { NotebookParagraphPage } from 'e2e/models/notebook-paragraph-page';
import { NotebookVisualizationPage, TABLE_PARAGRAPH } from 'e2e/models/notebook-visualization-page';
import {
  addPageAnnotationBeforeEach,
  createTestNotebook,
  PAGES,
  setParagraphText,
  waitForZeppelinReady
} from '../../../utils';

let visualizationPage: NotebookVisualizationPage;
let paragraphUrl: string;

const readSavedGraph = async (page: Page): Promise<unknown> => {
  const response = await page.request.get(paragraphUrl);
  await expect(response).toBeOK();
  const { body } = await response.json();
  return body.config?.results?.[0]?.graph;
};

const reloadChart = async (page: Page, mode: Locator, panel: Locator): Promise<void> => {
  await page.reload();
  await waitForZeppelinReady(page);
  await expect(visualizationPage.modeRadio(mode)).toBeChecked({ timeout: 30000 });
  await panel.waitFor({ state: 'attached' });
  // JUSTIFIED: the mounted panel may already be open. Only toggle it when closed.
  if (await panel.isHidden()) {
    await visualizationPage.settingTrigger.click();
  }
  await expect(panel).toBeVisible();
};

test.beforeEach(async ({ page }) => {
  await test.step('Given a notebook paragraph that produces city, sales and cost columns', async () => {
    visualizationPage = new NotebookVisualizationPage(page);
    await page.goto('/#/');
    await waitForZeppelinReady(page);
    const { noteId, paragraphId } = await createTestNotebook(page);
    paragraphUrl = `/api/notebook/${noteId}/paragraph/${paragraphId}`;
    await setParagraphText(page, noteId, paragraphId, TABLE_PARAGRAPH);

    const paragraphPage = new NotebookParagraphPage(page);
    await page.goto(`/#/notebook/${noteId}`);
    await waitForZeppelinReady(page);
    await paragraphPage.runParagraph();
    await expect(visualizationPage.tableHeaders).toHaveText(['city', 'sales', 'cost'], { timeout: 30000 });
  });
});

test.describe('Pivot Settings', () => {
  addPageAnnotationBeforeEach(PAGES.VISUALIZATIONS.COMMON.PIVOT_SETTING);

  for (const slot of ['keys', 'groups']) {
    test(`copies a field into ${slot} only once and allows removing it`, async () => {
      const { pivotSetting: panel, barChartMode, settingTrigger } = visualizationPage;
      const available = visualizationPage.fields(panel, 'available-fields');
      const assigned = panel.getByTestId(slot).getByText('cost', { exact: true });

      await test.step('Given the three original columns in Available Fields', async () => {
        await visualizationPage.selectChartMode(barChartMode);
        await settingTrigger.click();
        await expect(panel.getByText('Available Fields', { exact: true })).toBeVisible();
        await expect(available).toHaveText(['city', 'sales', 'cost']);
        await expect(assigned).toHaveCount(0);
      });

      await test.step('When copying cost twice, the original remains and the destination has one copy', async () => {
        await visualizationPage.dragField(panel, 'cost', slot);
        await expect(assigned).toBeVisible();
        await visualizationPage.dragField(panel, 'cost', slot);
        await expect(assigned).toHaveCount(1);
        await expect(available).toHaveText(['city', 'sales', 'cost']);
      });

      await test.step('Then dragging back is rejected but the remove control clears the assignment', async () => {
        await visualizationPage.dragField(panel, 'cost', 'available-fields', slot);
        await expect(available).toHaveText(['city', 'sales', 'cost']);
        await expect(assigned).toBeVisible();
        await visualizationPage.removeField(panel, slot, 'cost');
        await expect(assigned).toHaveCount(0);
        await expect(panel.getByTestId(slot)).toBeVisible();
      });
    });
  }

  test('saves the removal of the last line chart key and subsequent Force Y changes', async ({ page }) => {
    const { lineChartMode, pivotSetting, settingTrigger } = visualizationPage;
    const keys = visualizationPage.fields(pivotSetting, 'keys');
    const forceY = page.getByRole('checkbox', { name: 'Force Y to 0', exact: true });

    await test.step('Given a line chart with city as its only key', async () => {
      await visualizationPage.selectChartMode(lineChartMode);
      await settingTrigger.click();
      await expect(keys).toHaveText(['city']);
      await expect(forceY).not.toBeChecked();
    });

    await test.step('When city is removed, the paragraph saves the empty keys before closing settings', async () => {
      await visualizationPage.removeField(pivotSetting, 'keys', 'city');
      await expect(keys).toHaveCount(0);
      await expect
        .poll(() => readSavedGraph(page))
        .toMatchObject({ mode: 'lineChart', keys: [], optionOpen: true, setting: { lineChart: { forceY: false } } });
    });

    await test.step('Then Force Y also persists while settings remain open and the chart has no key', async () => {
      await forceY.check();
      await expect(forceY).toBeChecked();
      await expect
        .poll(() => readSavedGraph(page))
        .toMatchObject({ mode: 'lineChart', keys: [], optionOpen: true, setting: { lineChart: { forceY: true } } });
    });
  });

  test('allows duplicate values and removes individual assignments', async () => {
    const { pivotSetting: panel, barChartMode, settingTrigger } = visualizationPage;
    const values = visualizationPage.fields(panel, 'values');

    await test.step('Given sales as the initial value', async () => {
      await visualizationPage.selectChartMode(barChartMode);
      await settingTrigger.click();
      await expect(values).toHaveText(['sales SUM']);
    });

    await test.step('When adding and removing cost, sales stays assigned', async () => {
      await visualizationPage.dragField(panel, 'cost', 'values');
      await expect(values.filter({ hasText: 'cost' })).toHaveCount(1);
      await visualizationPage.removeField(panel, 'values', 'cost');
      await expect(values).toHaveText(['sales SUM']);
    });

    await test.step('Then adding sales again keeps two sales values', async () => {
      await visualizationPage.dragField(panel, 'sales', 'values');
      await expect(values).toHaveText(['sales SUM', 'sales SUM']);
    });
  });

  test('saves the selected aggregation for a bar-chart value', async ({ page }) => {
    const { barChartMode, pivotSetting, settingTrigger } = visualizationPage;
    const values = visualizationPage.fields(pivotSetting, 'values');

    await test.step('Given a bar chart with sales aggregated by sum', async () => {
      await visualizationPage.selectChartMode(barChartMode);
      await settingTrigger.click();
      await expect(values).toHaveText(['sales SUM']);
    });

    await test.step('When changing the sales aggregation to count', async () => {
      await values.getByTestId('aggregation').hover();
      const menu = page.getByTestId('aggregation-menu');
      for (const name of ['sum', 'count', 'avg', 'min', 'max']) {
        await expect(menu.getByRole('menuitem', { name, exact: true })).toBeVisible();
      }
      await menu.getByRole('menuitem', { name: 'count', exact: true }).click();
    });

    await test.step('Then the field shows COUNT and the paragraph stores that aggregation', async () => {
      await expect(values).toHaveText(['sales COUNT']);
      await expect
        .poll(() => readSavedGraph(page))
        .toMatchObject({
          mode: 'multiBarChart',
          values: [{ name: 'sales', aggr: 'count' }]
        });
    });

    await test.step('Then the reloaded bar chart still counts sales', async () => {
      await reloadChart(page, barChartMode, pivotSetting);
      await expect(values).toHaveText(['sales COUNT']);
    });
  });
});

test.describe('Scatter Settings', () => {
  addPageAnnotationBeforeEach(PAGES.VISUALIZATIONS.COMMON.SCATTER_SETTING);

  test.beforeEach(async () => {
    const { scatterSetting: panel, scatterChartMode, settingTrigger } = visualizationPage;

    await test.step('Given a scatter chart with the default column assignments', async () => {
      await visualizationPage.selectChartMode(scatterChartMode);
      await settingTrigger.click();
      await expect(panel.getByText('Available Fields', { exact: true })).toBeVisible();
      await expect(visualizationPage.fields(panel, 'available-fields')).toHaveText(['city', 'sales', 'cost']);
      await expect(visualizationPage.fields(panel, 'x-axis')).toHaveText(['city']);
      await expect(visualizationPage.fields(panel, 'y-axis')).toHaveText(['sales']);
      await expect(visualizationPage.fields(panel, 'group')).toHaveCount(0);
      await expect(visualizationPage.fields(panel, 'size')).toHaveCount(0);
    });
  });

  for (const [axis, defaultField] of [
    ['x-axis', 'city'],
    ['y-axis', 'sales']
  ]) {
    test(`removing the replacement from ${axis} restores ${defaultField}`, async () => {
      const panel = visualizationPage.scatterSetting;
      const fields = visualizationPage.fields(panel, axis);

      await test.step(`When cost replaces ${defaultField} on ${axis}`, async () => {
        await visualizationPage.dragField(panel, 'cost', axis);
        await expect(fields).toHaveText(['cost']);
      });

      await test.step(`Then removing cost restores ${defaultField}`, async () => {
        await visualizationPage.removeField(panel, axis, 'cost');
        await expect(panel.getByTestId(axis)).toBeVisible();
        await expect(fields).toHaveText([defaultField]);
      });
    });
  }

  for (const [slot, initial] of [
    ['group', 'city'],
    ['size', 'sales']
  ]) {
    test(`removing the replacement from ${slot} leaves the slot empty`, async () => {
      const panel = visualizationPage.scatterSetting;
      const fields = visualizationPage.fields(panel, slot);

      await test.step(`When ${initial} is assigned to ${slot} and replaced with cost`, async () => {
        await visualizationPage.dragField(panel, initial, slot);
        await expect(fields).toHaveText([initial]);
        await visualizationPage.dragField(panel, 'cost', slot);
        await expect(fields).toHaveText(['cost']);
      });

      await test.step(`Then removing cost leaves ${slot} empty`, async () => {
        await visualizationPage.removeField(panel, slot, 'cost');
        await expect(panel.getByTestId(slot)).toBeVisible();
        await expect(fields).toHaveCount(0);
      });
    });
  }

  test('replaces and saves the assigned Y-axis field', async ({ page }) => {
    const { scatterChartMode, scatterSetting } = visualizationPage;
    const yAxis = visualizationPage.fields(scatterSetting, 'y-axis');

    await test.step('When dragging cost from Available Fields to the Y axis', async () => {
      await visualizationPage.dragField(scatterSetting, 'cost', 'y-axis');
    });

    await test.step('Then cost is visible and saved before closing the panel', async () => {
      await expect(yAxis).toHaveText(['cost']);
      await expect
        .poll(() => readSavedGraph(page))
        .toMatchObject({
          mode: 'scatterChart',
          optionOpen: true,
          setting: { scatterChart: { yAxis: { name: 'cost', index: 2 } } }
        });
    });

    await test.step('When closing the panel before reloading', async () => {
      // Reloading an open panel leaves it hidden and the first click closes it.
      // TODO(ZEPPELIN-6799): Remove this workaround and verify the panel stays open after reload.
      await visualizationPage.settingTrigger.click();
      await expect(scatterSetting).toBeHidden();
      await expect.poll(() => readSavedGraph(page)).toMatchObject({ optionOpen: false });
    });

    await test.step('Then the reloaded scatter chart still uses cost on the Y axis', async () => {
      await reloadChart(page, scatterChartMode, scatterSetting);
      await expect(yAxis).toHaveText(['cost']);
    });
  });
});

test.describe('X-Axis Settings', () => {
  addPageAnnotationBeforeEach(PAGES.VISUALIZATIONS.COMMON.X_AXIS_SETTING);

  test('saves the rotation angle and can hide the x-axis labels', async ({ page }) => {
    const { barChartMode, xAxisSetting, settingTrigger } = visualizationPage;
    const degree = xAxisSetting.getByPlaceholder('degree', { exact: true });

    await test.step('Given a bar chart using the default x-axis labels', async () => {
      await visualizationPage.selectChartMode(barChartMode);
      await settingTrigger.click();
      await expect(xAxisSetting.getByRole('radio', { name: 'Default', exact: true })).toBeChecked();
      await expect(degree).toBeHidden();
    });

    await test.step('When rotating the labels to 30 degrees', async () => {
      await expect(xAxisSetting.getByText('xAxis', { exact: true })).toBeVisible();
      await xAxisSetting.getByText('Rotate', { exact: true }).click();
      await expect(degree).toBeVisible();
      await expect(degree).toHaveValue('-45');
      await degree.fill('30');
      await degree.press('Enter');
      await expect(xAxisSetting.getByRole('radio', { name: 'Rotate', exact: true })).toBeChecked();
      await expect(degree).toHaveValue('30');
      await expect
        .poll(() => readSavedGraph(page))
        .toMatchObject({
          mode: 'multiBarChart',
          setting: { multiBarChart: { xLabelStatus: 'rotate', rotate: { degree: '30' } } }
        });
    });

    await test.step('Then the reloaded chart still rotates labels by 30 degrees', async () => {
      await reloadChart(page, barChartMode, xAxisSetting);
      await expect(xAxisSetting.getByRole('radio', { name: 'Rotate', exact: true })).toBeChecked();
      await expect(degree).toHaveValue('30');
    });

    await test.step('When an invalid angle loses focus, the previous value is restored', async () => {
      await degree.fill('abc');
      await degree.blur();
      await expect(degree).toHaveValue('30');
    });

    await test.step('Then hiding labels removes the rotation control and saves Hide mode', async () => {
      await xAxisSetting.getByText('Hide', { exact: true }).click();
      await expect(xAxisSetting.getByRole('radio', { name: 'Hide', exact: true })).toBeChecked();
      await expect(degree).toBeHidden();
      await expect
        .poll(() => readSavedGraph(page))
        .toMatchObject({
          mode: 'multiBarChart',
          setting: { multiBarChart: { xLabelStatus: 'hide' } }
        });
    });

    await test.step('Then the reloaded chart still hides x-axis labels', async () => {
      await reloadChart(page, barChartMode, xAxisSetting);
      await expect(xAxisSetting.getByRole('radio', { name: 'Hide', exact: true })).toBeChecked();
      await expect(degree).toBeHidden();
    });
  });
});
