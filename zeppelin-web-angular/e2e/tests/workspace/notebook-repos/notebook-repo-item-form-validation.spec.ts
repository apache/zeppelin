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
  test.describe(`Notebook Repository Item - Form Validation (${branch.label})`, () => {
    addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_REPOS_ITEM);

    let repo: NotebookRepo;
    let repoItemPage: NotebookRepoItemPage;

    test.beforeEach(async ({ page }) => {
      await test.step('Given the repository settings have loaded', async () => {
        await page.goto('/#/');
        await waitForZeppelinReady(page);
        [repo] = await new NotebookReposPage(page).navigateWithSettings(branch);
        repoItemPage = new NotebookRepoItemPage(page, repo.name);
      });
    });

    test('disables Save for an empty input and enables it after correction', async () => {
      const inputs = repo.settings.filter(setting => setting.type === 'INPUT');
      expect(inputs.length).toBeGreaterThan(0);
      const input = repoItemPage.settingInput(inputs[0].name);

      await test.step('When a required setting is cleared', async () => {
        await repoItemPage.clickEdit();
        await input.clear();
      });

      await test.step('Then Save is disabled', async () => {
        await expect(repoItemPage.saveButton).toBeDisabled();
      });

      await test.step('When the setting is corrected', () => input.fill('valid-value'));

      await test.step('Then Save is enabled', async () => {
        await expect(repoItemPage.saveButton).toBeEnabled();
      });
    });
  });
}
