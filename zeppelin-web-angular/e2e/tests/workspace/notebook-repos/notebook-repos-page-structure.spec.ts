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
import { NOTEBOOK_REPOS_BRANCHES, NotebookReposPage, NotebookRepoItemPage } from '../../../models/notebook-repos-page';
import { addPageAnnotationBeforeEach, waitForZeppelinReady, PAGES } from '../../../utils';

for (const branch of NOTEBOOK_REPOS_BRANCHES) {
  test.describe(`Notebook Repository Page - Structure (${branch.label})`, () => {
    addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_REPOS);

    let notebookReposPage: NotebookReposPage;
    let repoNames: string[];

    test.beforeEach(async ({ page }) => {
      await test.step('Given the repository list has loaded', async () => {
        await page.goto('/#/');
        await waitForZeppelinReady(page);
        notebookReposPage = new NotebookReposPage(page);
        const repositories = await notebookReposPage.navigateWithSettings(branch);
        repoNames = repositories.map(repo => repo.name);
      });
    });

    test('should display page header with correct title and description', async () => {
      await test.step('Then the header explains repository management', async () => {
        await expect(notebookReposPage.zeppelinPageHeader).toBeVisible();
        await expect(notebookReposPage.zeppelinPageHeader).toContainText('Notebook Repository');
        await expect(notebookReposPage.pageDescription).toContainText("Manage your Notebook Repositories' settings.");
      });
    });

    test('should display all repository items with names', async ({ page }) => {
      await test.step('Then each configured repository has a named card', async () => {
        await expect(notebookReposPage.repositoryItems).toHaveCount(repoNames.length);
        for (const name of repoNames) {
          const item = new NotebookRepoItemPage(page, name);
          await expect(item.repositoryName).toBeVisible();
        }
      });
    });
  });
}
