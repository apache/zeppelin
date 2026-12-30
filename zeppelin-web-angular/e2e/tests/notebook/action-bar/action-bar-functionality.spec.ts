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

/// <reference lib="es2024.promise" />

import { Download, expect, Page, test } from '@playwright/test';
import { NoteCreateModal } from '../../../models/note-create-modal';
import { NotebookActionBarPage } from '../../../models/notebook-action-bar-page';
import { deleteNote } from '../../../models/notebook-core-read-page.util';
import {
  addPageAnnotationBeforeEach,
  waitForZeppelinReady,
  PAGES,
  createTestNotebookWithName,
  downloadFilename,
  navigateToNotebookWithFallback,
  readDownload,
  setParagraphText
} from '../../../utils';

const MARKDOWN = '# Export regression 한글 📝\nMarkdown keeps café and 日本語.';
const CODE = 'val message = "Hello 🌍"\nprintln(message)';
const PARAGRAPHS = [`%md\n${MARKDOWN}`, CODE];

interface ExportedNbformat {
  nbformat: number;
  nbformat_minor: number;
  metadata: { name: string };
  cells: Array<{ cell_type: string; source: string | string[]; outputs?: unknown[] }>;
}

interface ExportedZeppelinNote {
  id: string;
  name: string;
  paragraphs: Array<{ text: string }>;
}

test.describe('Notebook Action Bar Functionality', () => {
  // JUSTIFIED: page objects and notebook ids are stored in describe scope; fullyParallel can overwrite them.
  test.describe.configure({ mode: 'default' });

  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_ACTION_BAR);

  let actionBarPage: NotebookActionBarPage;
  let testNotebook: Awaited<ReturnType<typeof createTestNotebookWithName>>;

  test.beforeEach(async ({ page }) => {
    await page.goto('/#/');
    await waitForZeppelinReady(page);

    testNotebook = await createTestNotebookWithName(page, { namePrefix: 'TestNotebook_한글' });
    actionBarPage = new NotebookActionBarPage(page);

    await navigateToNotebookWithFallback(page, testNotebook.noteId);
  });

  test.afterEach(async ({ page }) => {
    await deleteNote(page.request, testNotebook?.noteId);
  });

  test('should display and allow title editing with tooltip', { tag: '@NB-PARITY-002' }, async ({ page }) => {
    const notebookName = `TestNotebook_${Date.now()}`;

    await expect(actionBarPage.titleEditor).toBeVisible();
    await actionBarPage.titleEditor.hover();
    const path = `/${testNotebook.notebookPath}`;
    await expect(actionBarPage.titleTooltip).toHaveText(path);
    await actionBarPage.titleEditor.click();

    const titleInputField = actionBarPage.titleEditor.locator('input');
    await actionBarPage.fillAndVerifyInput(titleInputField, notebookName);
    await page.keyboard.press('Enter');

    await expect(actionBarPage.titleEditor).toHaveText(notebookName, { timeout: 10000 });
  });

  const markers = ['First output', 'Second output'];

  const confirmAction = async (page: Page): Promise<void> => {
    const confirm = page.getByRole('button', { name: 'OK', exact: true });
    await confirm.click();
    await expect(confirm).toBeHidden();
  };

  const prepareOutput = async (page: Page): Promise<void> => {
    const { noteId, paragraphId } = testNotebook;
    await setParagraphText(page, noteId, paragraphId, `%md\n# ${markers[0]}`);
    const response = await page.request.post(`/api/notebook/run/${noteId}/${paragraphId}`);
    expect(response.ok()).toBe(true);
    await page.reload();
    await waitForZeppelinReady(page);
    await expect(actionBarPage.results).toHaveText([markers[0]], { timeout: 60000 });
  };

  const prepareTwoParagraphs = async (page: Page): Promise<string[]> => {
    const { noteId, paragraphId } = testNotebook;
    await setParagraphText(page, noteId, paragraphId, `%md\n# ${markers[0]}`);
    const response = await page.request.post(`/api/notebook/${noteId}/paragraph`, {
      data: { text: `%md\n# ${markers[1]}` }
    });
    expect(response.ok()).toBe(true);
    await page.reload();
    await waitForZeppelinReady(page);
    await expect(actionBarPage.paragraphs).toHaveCount(2);
    await expect(actionBarPage.results).toHaveCount(0);
    const { body: secondId } = await response.json();
    return [paragraphId, secondId];
  };

  test('should execute run all paragraphs workflow', async ({ page }) => {
    await prepareTwoParagraphs(page);
    await expect(actionBarPage.runAllButton).toBeVisible();
    await expect(actionBarPage.runAllButton).toBeEnabled();

    await actionBarPage.clickRunAll();

    await confirmAction(page);
    await expect(actionBarPage.results).toHaveText(markers, { timeout: 60000 });
  });

  test('should display cancel all button as disabled when note is idle', async () => {
    await expect(actionBarPage.cancelAllButton).toBeVisible();

    // Given: an idle note (no paragraph running), Cancel all is disabled and Run all is enabled — the two buttons are mutually exclusive
    await expect(actionBarPage.cancelAllButton).toBeDisabled();
    await expect(actionBarPage.runAllButton).toBeEnabled();
  });

  test('should toggle code visibility', async () => {
    await expect(actionBarPage.showHideCodeButton).toBeVisible();
    await expect(actionBarPage.showHideCodeButton).toBeEnabled();

    const editor = actionBarPage.codeEditors;
    await expect(editor).toBeVisible();
    await actionBarPage.toggleCodeVisibility();
    const icon = actionBarPage.showHideCodeButton.locator('i[nz-icon] svg');
    await expect(icon).toHaveAttribute('data-icon', 'fullscreen');
    await expect(editor).toBeHidden();
    await actionBarPage.toggleCodeVisibility();
    await expect(editor).toBeVisible();
    await expect(icon).toHaveAttribute('data-icon', 'fullscreen-exit');
  });

  test('should toggle output visibility', async ({ page }) => {
    await prepareOutput(page);
    await expect(actionBarPage.showHideOutputButton).toBeVisible();
    await expect(actionBarPage.showHideOutputButton).toBeEnabled();

    const output = actionBarPage.results;
    await expect(output).toBeVisible();
    await actionBarPage.toggleOutputVisibility();
    const icon = actionBarPage.showHideOutputButton.locator('i[nz-icon] svg');
    await expect(icon).toHaveAttribute('data-icon', 'book');
    await expect(output).toBeHidden();
    await actionBarPage.toggleOutputVisibility();
    await expect(output).toBeVisible();
    await expect(icon).toHaveAttribute('data-icon', 'read');
    await expect(output).toHaveText([markers[0]]);
  });

  test('should execute clear output workflow', async ({ page }) => {
    const { noteId } = testNotebook;
    const ids = await prepareTwoParagraphs(page);
    for (const id of ids) {
      const run = await page.request.post(`/api/notebook/run/${noteId}/${id}`);
      expect(run.ok()).toBe(true);
    }
    await page.reload();
    await waitForZeppelinReady(page);
    await expect(actionBarPage.results).toHaveText(markers, { timeout: 60000 });

    const savedOutputs = async () => {
      const response = await page.request.get(`/api/notebook/${noteId}`, { failOnStatusCode: true });
      const { body } = await response.json();
      expect(body.id).toBe(noteId);
      return body.paragraphs.map((p: { id: string; text: string; results?: { msg?: unknown[] } }) => ({
        id: p.id,
        text: p.text,
        messages: p.results?.msg?.length ?? 0
      }));
    };
    const expected = ids.map((id, index) => ({ id, text: `%md\n# ${markers[index]}` }));
    await expect.poll(savedOutputs).toEqual(expected.map(p => ({ ...p, messages: 1 })));
    await actionBarPage.clickClearOutput();
    await confirmAction(page);
    await expect(actionBarPage.clearOutputButton).toBeEnabled();
    await expect(actionBarPage.results).toHaveCount(0);
    await expect.poll(savedOutputs).toEqual(expected.map(p => ({ ...p, messages: 0 })));
    await expect(actionBarPage.paragraphs).toHaveCount(2);
  });

  test('should display note management buttons', async () => {
    await expect(actionBarPage.cloneButton).toBeVisible();
    await expect(actionBarPage.cloneButton).toBeEnabled();
    await expect(actionBarPage.exportButton).toBeVisible();
    await expect(actionBarPage.exportButton).toBeEnabled();
    await expect(actionBarPage.reloadButton).toBeVisible();
    await expect(actionBarPage.reloadButton).toBeEnabled();
  });

  test('Given the clone dialog is opening, When it finishes opening, Then the note name field should have focus', async ({
    page
  }) => {
    await actionBarPage.cloneButton.click();
    const noteNameInput = new NoteCreateModal(page).noteNameInput;
    await expect(noteNameInput).toBeFocused();
    const initial = await noteNameInput.inputValue();
    await page.keyboard.type('-typed');
    await expect(noteNameInput).toHaveValue(`${initial}-typed`);
  });

  test('downloads converted ipynb once per click after SPA reopen and preserves zpln export', async ({ page }) => {
    const notebook = testNotebook;
    const downloads: Download[] = [];
    const recordDownload = (download: Download): void => {
      downloads.push(download);
    };
    page.on('download', recordDownload);

    try {
      await test.step('Given a saved note with deterministic Unicode markdown and code', async () => {
        await setParagraphText(page, notebook.noteId, notebook.paragraphId, PARAGRAPHS[0]);
        const response = await page.request.post(`/api/notebook/${notebook.noteId}/paragraph`, {
          data: { text: PARAGRAPHS[1] }
        });
        expect(response.ok(), `Code paragraph creation failed (${response.status()}): ${await response.text()}`).toBe(
          true
        );
        await navigateToNotebookWithFallback(page, notebook.noteId);
        await expect(actionBarPage.titleEditor).toHaveText(notebook.notebookName);
      });

      await test.step('Then both export formats are available with distinct accessible names', async () => {
        await expect(actionBarPage.exportIpynbButton).toBeVisible();
        await expect(actionBarPage.exportIpynbButton).toBeEnabled();
        await expect(actionBarPage.exportButton).toBeVisible();
        await expect(actionBarPage.exportButton).toBeEnabled();
      });

      const exportAndVerifyIpynb = async (): Promise<void> => {
        const downloadEvent = page.waitForEvent('download');
        await actionBarPage.exportIpynbButton.click();
        const download = await downloadEvent;
        expect(downloadFilename(download)).toBe(`${notebook.notebookName}.ipynb`);
        const content = await readDownload(download);
        expect(content.charCodeAt(0)).not.toBe(0xfeff);
        const converted = JSON.parse(content) as ExportedNbformat;
        expect(converted.nbformat).toBe(4);
        expect(converted.metadata.name).toBe(notebook.notebookName);
        expect(
          converted.cells.map(cell => ({
            type: cell.cell_type,
            source: Array.isArray(cell.source) ? cell.source.join('') : cell.source
          }))
        ).toEqual([
          { type: 'markdown', source: MARKDOWN },
          { type: 'code', source: CODE }
        ]);
        expect(converted.cells[1].outputs).toEqual([]);
      };

      await test.step(
        'When ipynb is exported, then it contains real converted Unicode cells without a BOM',
        exportAndVerifyIpynb
      );

      await test.step('When the user leaves the notebook through SPA navigation and returns', async () => {
        await page.evaluate(() => {
          window.location.hash = '/';
        });
        await expect(actionBarPage.exportIpynbButton).toHaveCount(0);
        await waitForZeppelinReady(page);
        await page.evaluate(id => {
          window.location.hash = `/notebook/${id}`;
        }, notebook.noteId);
        await waitForZeppelinReady(page);
        await expect(actionBarPage.titleEditor).toHaveText(notebook.notebookName);
        await expect(actionBarPage.exportIpynbButton).toBeVisible();
      });

      await test.step(
        'When ipynb is exported again, then the reopened note downloads the same converted cells',
        exportAndVerifyIpynb
      );

      await test.step('Then zpln still downloads the original Zeppelin note and no duplicate ipynb download occurred', async () => {
        const downloadEvent = page.waitForEvent('download');
        await actionBarPage.exportButton.click();
        const download = await downloadEvent;
        expect(downloadFilename(download)).toBe(`${notebook.notebookName}.zpln`);
        const content = await readDownload(download);
        expect(content.charCodeAt(0)).not.toBe(0xfeff);
        const exported = JSON.parse(content) as ExportedZeppelinNote;
        expect(exported.id).toBe(notebook.noteId);
        expect(exported.name).toBe(notebook.notebookName);
        expect(exported.paragraphs.map(paragraph => paragraph.text)).toEqual(PARAGRAPHS);
        // Completed files and the next render task bound synchronous response listeners without a sleep.
        await page.evaluate(() => {
          const { promise, resolve } = Promise.withResolvers<void>();
          requestAnimationFrame(() => resolve());
          return promise;
        });
        expect(downloads.map(downloadFilename)).toEqual([
          `${notebook.notebookName}.ipynb`,
          `${notebook.notebookName}.ipynb`,
          `${notebook.notebookName}.zpln`
        ]);
      });
    } finally {
      page.off('download', recordDownload);
    }
  });

  // Toggle coverage lives in collaboration/collaborative-mode.spec.ts.

  test('should handle revision controls when supported', async () => {
    test.skip(!(await actionBarPage.commitButton.isVisible()), 'Revision controls not supported in this environment');

    await expect(actionBarPage.commitButton).toBeVisible();
    await expect(actionBarPage.commitButton).toBeEnabled();

    // JUSTIFIED: optional when revision system disabled
    if (await actionBarPage.setRevisionButton.isVisible()) {
      await expect(actionBarPage.setRevisionButton).toBeEnabled();
    }
    // JUSTIFIED: optional when revision system disabled
    if (await actionBarPage.compareRevisionsButton.isVisible()) {
      await expect(actionBarPage.compareRevisionsButton).toBeEnabled();
    }
    // JUSTIFIED: optional when revision system disabled
    if (await actionBarPage.revisionDropdown.isVisible()) {
      await actionBarPage.openRevisionDropdown();
      await expect(actionBarPage.revisionDropdownMenu).toBeVisible();
    }
  });

  test('should handle scheduler controls when enabled', async () => {
    test.skip(!(await actionBarPage.schedulerButton.isVisible()), 'Scheduler not enabled in this environment');

    await expect(actionBarPage.schedulerButton).toBeVisible();
    await actionBarPage.openSchedulerDropdown();
    await expect(actionBarPage.schedulerDropdown).toBeVisible();

    // JUSTIFIED: optional when scheduler disabled
    if (await actionBarPage.cronInput.isVisible()) {
      await expect(actionBarPage.cronInput).toBeEditable();
    }
    // JUSTIFIED: optional when scheduler disabled
    if (await actionBarPage.cronPresets.first().isVisible()) {
      await expect(actionBarPage.cronPresets).not.toHaveCount(0);
    }
  });

  test('should display settings group properly', async ({ page }) => {
    const actionBar = page.locator('zeppelin-notebook-action-bar');
    await expect(actionBar).toBeVisible({ timeout: 15000 });

    // Required control: shortcut info button must always be present
    await expect(actionBarPage.shortcutInfoButton).toBeVisible({ timeout: 5000 });
    await expect(actionBarPage.shortcutInfoButton).toBeEnabled();

    // Optional controls: visible+enabled when present, absent when permissions/config hide them
    for (const control of [
      actionBarPage.interpreterSettingsButton,
      actionBarPage.permissionsButton,
      actionBarPage.lookAndFeelDropdown
    ]) {
      // JUSTIFIED: optional per user permissions
      if (await control.isVisible()) {
        await expect(control).toBeEnabled();
      }
    }
  });
});
