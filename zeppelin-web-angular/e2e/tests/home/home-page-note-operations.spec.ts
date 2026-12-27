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

test.describe('Home Page Note Operations', () => {
  // JUSTIFIED: homePage and testNoteName are describe-scoped; fullyParallel can overwrite them.
  test.describe.configure({ mode: 'default' });

  let homePage: HomePage;
  let testNoteName: string;

  test.beforeEach(async ({ page }) => {
    homePage = new HomePage(page);
    await page.goto('/#/');
    await waitForZeppelinReady(page);

    // Create the operation target through the REST API so setup is not coupled to
    // the UI create-note modal, which this suite exercises separately below.
    const testNote = await createTestNotebookWithName(page, {
      folderPath: null,
      namePrefix: '_e2e_ops_test'
    });
    testNoteName = testNote.notebookName;

    await page.goto('/#/');
    await waitForZeppelinReady(page);

    await expect(page.locator('zeppelin-node-list')).toBeVisible({ timeout: 15000 });

    // Force a note list refresh so the newly created note is guaranteed to appear
    await homePage.clickRefreshNotes();
    await expect(homePage.noteRow(testNoteName)).toBeVisible({ timeout: 15000 });
  });

  test.describe('Given note operations are available', () => {
    test('reveals the note actions on hover', async ({ page }) => {
      const row = homePage.noteRow(testNoteName);
      const actions = homePage.noteActions(testNoteName);
      await test.step('Given the pointer is outside the tree', async () => {
        await page.mouse.move(0, 0);
        await expect(actions).toHaveCSS('opacity', '0');
      });
      await test.step('When hovering over the note', async () => {
        await row.hover();
      });
      await test.step('Then the actions are visible and accept pointer input', async () => {
        await expect(actions).toHaveCSS('opacity', '1');
        await expect(actions).toHaveCSS('pointer-events', 'auto');
        await expect(row.getByRole('button', { name: 'Rename note', exact: true })).toBeVisible();
        await expect(row.getByRole('button', { name: 'Clear output', exact: true })).toBeVisible();
        await expect(row.getByRole('button', { name: 'Move note to Trash', exact: true })).toBeVisible();
      });
    });

    test('tabs backwards to a note action and keeps keyboard focus after moving it to Trash', async ({ page }) => {
      const current = homePage.noteRow(testNoteName);
      const move = current.getByRole('button', { name: 'Move note to Trash', exact: true });
      const next = await createTestNotebookWithName(page, { folderPath: null, namePrefix: testNoteName });
      try {
        await test.step('Given the next root note has focus and the pointer is off the tree', async () => {
          await homePage.clickRefreshNotes();
          const link = homePage.noteRow(next.notebookName).getByRole('link', { name: next.notebookName, exact: true });
          await page.mouse.move(0, 0);
          await link.focus();
          await expect(link).toBeFocused();
          await expect(homePage.noteActions(testNoteName)).toHaveCSS('opacity', '0');
        });
        await test.step('When the user tabs backwards and confirms moving the previous note to Trash', async () => {
          await page.keyboard.press('Shift+Tab');
          await expect(move).toBeFocused();
          await expect(homePage.noteActions(testNoteName)).toHaveCSS('opacity', '1');
          await move.press('Enter');
          await expect(page.getByRole('button', { name: 'Cancel', exact: true })).toBeFocused();
          await page.keyboard.press('Tab');
          await expect(page.getByRole('button', { name: 'OK', exact: true })).toBeFocused();
          await page.keyboard.press('Enter');
        });
        await test.step('Then the filter receives focus when the refreshed tree removes the trigger', async () => {
          await expect(current).toHaveCount(0);
          await expect(homePage.nodeList.filterInput).toBeFocused();
        });
      } finally {
        const response = await page.request.delete(`/api/notebook/${next.noteId}`);
        await expect(response).toBeOK();
      }
    });

    test('When hovering over note actions Then should show tooltip descriptions', async ({ page }) => {
      const testNote = homePage.noteRow(testNoteName);
      await testNote.hover();
      const renameBtn = testNote.getByRole('button', { name: 'Rename note', exact: true });
      const clearBtn = testNote.getByRole('button', { name: 'Clear output', exact: true });
      const trashBtn = testNote.getByRole('button', { name: 'Move note to Trash', exact: true });
      await renameBtn.waitFor({ state: 'visible' });

      // dispatchEvent mouseenter — justified: nz-tooltip listens to mouseenter; direct hover() on a child
      // causes a CSS :hover race where the mouse leaves the parent .node .file mid-movement, hiding the button.
      await renameBtn.dispatchEvent('mouseenter');
      await expect(page.locator('.ant-tooltip', { hasText: 'Rename note' })).toBeVisible();
      await renameBtn.dispatchEvent('mouseleave');

      await clearBtn.dispatchEvent('mouseenter');
      await expect(page.locator('.ant-tooltip', { hasText: 'Clear output' })).toBeVisible();
      await clearBtn.dispatchEvent('mouseleave');

      await trashBtn.dispatchEvent('mouseenter');
      await expect(page.locator('.ant-tooltip', { hasText: 'Move note to Trash' })).toBeVisible();
      await trashBtn.dispatchEvent('mouseleave');
    });
  });

  test.describe('Given rename note functionality', () => {
    test('opens Rename from the keyboard without hovering', async ({ page }) => {
      const link = page.getByRole('link', { name: testNoteName, exact: true });
      await test.step('Given a note link has keyboard focus', async () => {
        await link.focus();
        await expect(link).toBeFocused();
      });
      await test.step('When the user tabs to Rename and presses Enter', async () => {
        await page.keyboard.press('Tab');
        const rename = homePage.noteRow(testNoteName).getByRole('button', { name: 'Rename note', exact: true });
        await expect(rename).toBeFocused();
        await rename.press('Enter');
      });
      await test.step('Then the rename dialog receives focus', async () => {
        await expect(homePage.renameNoteInput).toBeFocused();
      });
    });

    test('When rename button is clicked Then should open rename dialog', async ({ page }) => {
      const testNote = homePage.noteRow(testNoteName);
      // WebSocket note updates re-render the list and can detach a hovered row mid-interaction.
      // Re-confirm the row and re-hover right before revealing the action.
      await expect(testNote).toBeVisible({ timeout: 15000 });
      await testNote.hover();

      const renameButton = testNote.getByRole('button', { name: 'Rename note', exact: true });
      await expect(renameButton).toBeVisible();
      await testNote.hover();
      await renameButton.click();

      // JUSTIFIED: compound selector targets rename dialog; first() picks the visible modal instance
      await expect(page.locator('zeppelin-note-rename, [role="dialog"].ant-modal').first()).toBeVisible({
        timeout: 5000
      });
      await expect(homePage.renameNoteInput).toBeFocused();
    });
  });

  test.describe('Given clear output functionality', () => {
    test('When clear output button is clicked Then should show and dismiss confirmation dialog', async ({ page }) => {
      const testNote = homePage.noteRow(testNoteName);
      await testNote.hover();

      const clearButton = testNote.getByRole('button', { name: 'Clear output', exact: true });
      await expect(clearButton).toBeVisible();
      await clearButton.click();

      await expect(page.locator('text=Do you want to clear all output?')).toBeVisible();
      await page.locator('.ant-popover button:has-text("OK")').click();

      // Popover should close after confirming the operation
      await expect(page.locator('text=Do you want to clear all output?')).not.toBeVisible();
    });
  });

  test.describe('Given move to trash functionality', () => {
    test('When move to trash is confirmed Then should move note to trash folder', async ({ page }) => {
      const testNote = homePage.noteRow(testNoteName);
      await testNote.hover();

      const deleteButton = testNote.getByRole('button', { name: 'Move note to Trash', exact: true });
      await expect(deleteButton).toBeVisible();
      await deleteButton.click();

      await expect(page.locator('text=This note will be moved to trash.')).toBeVisible();
      await page.locator('.ant-popover button:has-text("OK")').click();

      // Source note must disappear from the list — not just that Trash folder appears
      await expect(testNote).not.toBeVisible({ timeout: 10000 });
      await expect(page.locator('.node .folder').filter({ hasText: 'Trash' })).toBeVisible({ timeout: 10000 });
    });
  });

  test.describe('Given note filter with special characters', () => {
    test('When filtering with special characters Then should not crash and should dim non-matching results', async ({
      page
    }) => {
      for (const char of ['#', '%', '"']) {
        await homePage.filterNotes(char);

        // App must not crash — node list container remains present
        await expect(page.locator('zeppelin-node-list')).toBeVisible();
        // Test note name contains none of these chars, so it must be dimmed (.not-matched class)
        await expect(page.locator('.node').filter({ hasText: testNoteName })).toHaveClass(/not-matched/, {
          timeout: 10000
        });
      }

      // Clearing filter restores the note (removes .not-matched)
      await homePage.filterNotes('');
      await expect(page.locator('.node').filter({ hasText: testNoteName })).not.toHaveClass(/not-matched/, {
        timeout: 5000
      });
    });
  });

  test.describe('Given max length note name input', () => {
    test('When note name input is filled with a very long string Then input should cap or accept gracefully', async ({
      page
    }) => {
      await homePage.clickCreateNewNote();
      await page.waitForSelector('nz-form-label', { timeout: 10000 });

      const notebookNameInput = page.locator('div.ant-modal-content input[name="noteName"]');
      const maxLengthAttr = await notebookNameInput.getAttribute('maxlength');
      const longName = `_e2e_ml_${'a'.repeat(300)}`;

      await notebookNameInput.fill(longName);
      // Matches what was typed, possibly capped by maxlength.
      await expect(notebookNameInput).toHaveValue(/^_e2e_ml_a+$/);
      const actualValue = await notebookNameInput.inputValue();

      if (maxLengthAttr !== null) {
        // If the element enforces maxlength, the value must be capped at that limit
        expect(actualValue.length).toBeLessThanOrEqual(parseInt(maxLengthAttr, 10));
      } else {
        // No client-side cap — the full value passes through
        expect(actualValue).toBe(longName);
      }

      // Dismiss the modal without creating
      await page.keyboard.press('Escape');
      await page.locator('div.ant-modal-content').waitFor({ state: 'detached', timeout: 5000 });
    });
  });

  test.describe('Given trash folder operations', () => {
    test.beforeEach(async ({ page }) => {
      // Move the test note to trash to put the trash folder into a known state
      const testNote = homePage.noteRow(testNoteName);
      await testNote.hover();
      await testNote.locator('.operation').waitFor({ state: 'visible' });

      const deleteButton = testNote.getByRole('button', { name: 'Move note to Trash', exact: true });
      await deleteButton.click();

      await expect(page.locator('text=This note will be moved to trash.')).toBeVisible();
      await page.locator('.ant-popover button:has-text("OK")').click();
      await expect(page.locator('.node .folder').filter({ hasText: 'Trash' })).toBeVisible({ timeout: 10000 });
    });

    test('When trash folder exists Then should show restore and empty options', async ({ page }) => {
      const trashFolder = page.locator('.node .folder').filter({ hasText: 'Trash' });
      await trashFolder.hover();
      await trashFolder.locator('.operation').waitFor({ state: 'visible' });

      // Scoped to trashFolder: same CSS hover rule applies to .node:hover for folder nodes
      await expect(trashFolder.getByRole('button', { name: 'Restore all', exact: true })).toBeVisible();
      await expect(trashFolder.getByRole('button', { name: 'Empty all', exact: true })).toBeVisible();
    });

    test('When restore all is clicked Then should show confirmation dialog', async ({ page }) => {
      const trashFolder = page.locator('.node .folder').filter({ hasText: 'Trash' });
      await trashFolder.hover();
      await trashFolder.locator('.operation').waitFor({ state: 'visible' });

      const restoreButton = trashFolder.getByRole('button', { name: 'Restore all', exact: true });
      await expect(restoreButton).toBeVisible();
      // JUSTIFIED: hovering restoreButton directly can briefly exit .folder:hover and hide it
      await restoreButton.click({ force: true });

      await expect(
        page.locator('text=Folders and notes in the trash will be merged into their original position.')
      ).toBeVisible();
    });

    test('announces the irreversible action on the focused Cancel button', async ({ page }) => {
      const emptyButton = homePage.zeppelinNodeList.getByRole('button', { name: 'Empty all', exact: true });
      await test.step('When the user opens the Empty all confirmation', async () => {
        await emptyButton.focus();
        await emptyButton.press('Enter');
      });
      await test.step('Then the warning is visible and part of the focused button name', async () => {
        await expect(page.getByText('This cannot be undone. Are you sure?', { exact: true })).toBeVisible();
        const cancel = page.getByRole('button', { name: 'Cancel (emptying Trash cannot be undone)', exact: true });
        await expect(cancel).toBeFocused();
        await cancel.press('Enter');
      });
    });
  });
});
