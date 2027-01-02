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
import { HomePage } from '../../models/home-page';
import { addPageAnnotationBeforeEach, createTestNotebookWithName, waitForZeppelinReady, PAGES } from '../../utils';

addPageAnnotationBeforeEach(PAGES.WORKSPACE.HOME);

test.describe('Home Page Notebook Actions', () => {
  let homePage: HomePage;

  test.beforeEach(async ({ page }) => {
    homePage = new HomePage(page);
    await page.goto('/#/');
    await waitForZeppelinReady(page);
  });

  test.describe('Given notebook list is displayed', () => {
    test('When refresh button is clicked Then should keep refresh icon visible', async ({ page }) => {
      const refreshButton = page.locator('a.refresh-note');
      const refreshIcon = page.locator('a.refresh-note i[nz-icon]');

      await expect(refreshButton).toBeVisible();
      await expect(refreshIcon).toBeVisible();

      await homePage.clickRefreshNotes();
      await homePage.waitForRefreshToComplete();

      await expect(refreshIcon).toBeVisible();
    });

    test('dims only the notes that do not match the filter', async ({ page }) => {
      const noteIds: string[] = [];
      const createNote = async (namePrefix: string) => {
        const { noteId, notebookName } = await createTestNotebookWithName(page, { folderPath: null, namePrefix });
        noteIds.push(noteId);
        return homePage.filterResult(notebookName);
      };

      try {
        const { matching, other } = await test.step('Given two visible notes with different names', async () => {
          const matching = await createNote('Apricot');
          const other = await createNote('Blueberry');
          await homePage.clickRefreshNotes();
          for (const note of [matching, other]) {
            await expect(note).toBeVisible();
            await expect(note).not.toHaveClass(/not-matched/);
          }
          return { matching, other };
        });

        await test.step('When filtering by the first name', async () => {
          await homePage.filterNotes('Apricot');
        });

        await test.step('Then only the other note is dimmed', async () => {
          await expect(other).toHaveClass(/not-matched/);
          await expect(other).toBeVisible();
          await expect(matching).toBeVisible();
          await expect(matching).not.toHaveClass(/not-matched/);
        });
      } finally {
        await Promise.all(noteIds.map(id => page.request.delete(`/api/notebook/${id}`, { failOnStatusCode: true })));
      }
    });

    test('When filter input receives special characters Then page should not crash', async ({ page }) => {
      // Given: The filter input is visible
      await expect(homePage.nodeList.filterInput).toBeVisible();

      // When: User types special characters that could break regex or URL encoding
      for (const specialInput of ['[test]', '*.note', '/folder/sub', 'a?b=c']) {
        await homePage.fillAndVerifyInput(homePage.nodeList.filterInput, specialInput);
        // Then: The page must still render without crashing — no blank screen, input remains editable.
        // Note: nz-tree may be hidden when the filter returns 0 results; that is valid behavior.
        await expect(page.locator('zeppelin-node-list')).toBeVisible();
        await expect(homePage.nodeList.filterInput).toBeEditable();
        await expect(homePage.nodeList.filterInput).toHaveValue(specialInput);
        await expect(page.locator('zeppelin-header')).toBeVisible();
      }

      // Clean up: clear the filter so other tests start fresh
      await homePage.nodeList.filterInput.clear();
    });
  });
});
