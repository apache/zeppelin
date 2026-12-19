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
import type { NotebookRepo } from '../../../../src/app/interfaces/notebook-repo';
import { NOTEBOOK_REPOS_BRANCHES, NotebookReposPage, NotebookRepoItemPage } from '../../../models/notebook-repos-page';
import { addPageAnnotationBeforeEach, waitForZeppelinReady, PAGES } from '../../../utils';

for (const branch of NOTEBOOK_REPOS_BRANCHES) {
  test.describe(`Notebook Repository Item - Settings (${branch.label})`, () => {
    addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_REPOS_ITEM);

    let repo: NotebookRepo;
    let inputs: string[];
    let repoItemPage: NotebookRepoItemPage;

    test.beforeEach(async ({ page }) => {
      await test.step('Given the configured repository settings are available', async () => {
        await page.goto('/#/');
        await waitForZeppelinReady(page);
        [repo] = await new NotebookReposPage(page).navigateWithSettings(branch);
        inputs = repo.settings.filter(setting => setting.type === 'INPUT').map(setting => setting.name);
        repoItemPage = new NotebookRepoItemPage(page, repo.name);
      });
    });

    test('should display settings table with headers', async () => {
      await test.step('Then the settings table has Name and Value columns', async () => {
        await expect(repoItemPage.settingTable).toBeVisible();

        await expect(repoItemPage.settingHeaders).toHaveText(['Name', 'Value']);
      });
    });

    test('shows all settings and a text box for each INPUT in edit mode', async () => {
      expect(inputs.length).toBeGreaterThan(0);

      await test.step('When Edit is clicked', () => repoItemPage.clickEdit());

      await test.step('Then every setting has a row and each INPUT shows a text box', async () => {
        await expect(repoItemPage.settingRows).toHaveCount(repo.settings.length);
        for (const setting of inputs) {
          await expect(repoItemPage.settingInput(setting)).toBeVisible();
        }
      });
    });

    test('should update input value in edit mode', async () => {
      expect(inputs.length).toBeGreaterThan(0);
      const input = repoItemPage.settingInput(inputs[0]);
      const testValue = 'test-value';

      await test.step('When the first input is edited', async () => {
        await repoItemPage.clickEdit();
        await input.fill(testValue);
      });

      await test.step('Then the input displays the new value', async () => {
        await expect(input).toHaveValue(testValue);
      });
    });

    test('should display setting name and value in display mode', async () => {
      await test.step('Then the first setting shows both its name and its value', async () => {
        // JUSTIFIED: any row is sufficient — testing Name/Value column structure shared by all rows
        const firstRow = repoItemPage.settingRows.first();
        // JUSTIFIED: td.first() = Name column in the fixed 2-column settings table
        const nameCell = firstRow.getByRole('cell').first();
        // JUSTIFIED: td.nth(1) = Value column in the fixed 2-column settings table
        const valueCell = firstRow.getByRole('cell').nth(1);

        await expect(nameCell).toBeVisible();
        await expect(valueCell).toBeVisible();

        await expect(nameCell).toHaveText(/\S/);
        await expect(valueCell).toHaveText(/\S/);
      });
    });
  });

  test.describe(`Notebook Repository Item - Dropdown (${branch.label})`, () => {
    addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_REPOS_ITEM);

    test('shows a selector for a DROPDOWN setting in edit mode', async ({ page }) => {
      const setting = { name: 'Storage type', type: 'DROPDOWN', value: ['Local', 'Remote'], selected: 'Local' };

      const repoItemPage = await test.step('Given a repository with a DROPDOWN setting', async () => {
        await page.goto('/#/');
        await waitForZeppelinReady(page);
        await page.route('**/api/notebook-repositories', async route => {
          const response = await route.fetch();
          const json = await response.json();
          const [repo]: NotebookRepo[] = json.body;
          repo.settings.push(setting);
          await route.fulfill({ response, json });
        });

        const [repo] = await new NotebookReposPage(page).navigateWithSettings(branch);
        return new NotebookRepoItemPage(page, repo.name);
      });

      await test.step('When Edit is clicked', () => repoItemPage.clickEdit());

      await test.step('Then the DROPDOWN setting shows a selector', async () => {
        await expect(repoItemPage.settingDropdown(setting.name)).toBeVisible();
      });
    });
  });
}
