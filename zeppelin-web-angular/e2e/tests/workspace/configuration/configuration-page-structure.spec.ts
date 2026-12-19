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

import { expect, test } from '@playwright/test';
import { CONFIGURATION_BRANCHES, ConfigurationPage } from '../../../models/configuration-page';
import { addPageAnnotationBeforeEach, PAGES, waitForZeppelinReady } from '../../../utils';

for (const branch of CONFIGURATION_BRANCHES) {
  test.describe(`Configuration Page - Structure (${branch.label})`, () => {
    addPageAnnotationBeforeEach(PAGES.WORKSPACE.CONFIGURATION);

    let configurationPage: ConfigurationPage;

    test.beforeEach(async ({ page }) => {
      await test.step('Given the configuration page is open', async () => {
        await page.goto('/#/');
        await waitForZeppelinReady(page);
        configurationPage = new ConfigurationPage(page);
        await configurationPage.navigate(branch.query);
        await configurationPage.expectBranch(branch);
      });
    });

    test('should display page header with correct title and description', async () => {
      await test.step('Then the header identifies the page and explains hidden values', async () => {
        await expect(configurationPage.zeppelinPageHeader).toBeVisible();
        await expect(configurationPage.zeppelinPageHeader).toContainText('Configurations');
        await expect(configurationPage.pageDescription).toBeVisible();
        await expect(configurationPage.zeppelinPageHeader).toContainText(
          'Note: For security reasons, some key/value pairs including passwords would not be shown.'
        );
      });
    });

    test('should display the entries in a Name and Value table', async () => {
      await test.step('Then the table lists entries under Name and Value', async () => {
        await expect(configurationPage.headerCells).toHaveText(['Name', 'Value']);
        await expect(configurationPage.rows).not.toHaveCount(0);
      });
    });

    test('should sort the entries by name', async () => {
      await test.step('Then configuration names are sorted alphabetically', async () => {
        const names = (await configurationPage.readEntries()).map(([name]) => name);

        expect(names).toEqual([...names].sort((a, b) => a.localeCompare(b)));
      });
    });

    test('should name every entry, allowing an empty value', async () => {
      await test.step('Then each entry has a nonempty name', async () => {
        const entries = await configurationPage.readEntries();

        // A configuration key is always present; its value can legitimately be
        // empty, either unset or withheld as a secret.
        expect(entries.every(([name]) => name.length > 0)).toBe(true);
      });
    });

    test('should keep the table on a reload', async ({ page }) => {
      const before = await configurationPage.readEntries();

      await test.step('When the page is reloaded', async () => {
        await page.reload();
        await waitForZeppelinReady(page);
      });

      await test.step('Then the same table displays the original entries', async () => {
        await configurationPage.expectBranch(branch);
        expect(await configurationPage.readEntries()).toEqual(before);
      });
    });
  });

  test.describe(`Configuration Page - Direct URL (${branch.label})`, () => {
    addPageAnnotationBeforeEach(PAGES.WORKSPACE.CONFIGURATION);

    test('should reach the page from a direct URL without going through the menu', async ({ page }) => {
      const configurationPage = new ConfigurationPage(page);

      await test.step('When the configuration URL is opened directly', async () => {
        await page.goto(`/#/configuration${branch.query}`);
        await waitForZeppelinReady(page);
      });

      await test.step('Then the requested table and page header appear', async () => {
        await configurationPage.expectBranch(branch);
        await expect(configurationPage.zeppelinPageHeader).toContainText('Configurations');
      });
    });
  });
}
