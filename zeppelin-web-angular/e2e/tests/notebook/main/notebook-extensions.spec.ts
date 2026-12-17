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
import { NotebookExtensionsPage } from '../../../models/notebook-extensions-page';
import { addPageAnnotationBeforeEach, PAGES } from '../../../utils';
import { NotebookParagraphPage } from '../../../models/notebook-paragraph-page';
import {
  createMarkdownSetting,
  createNoteWithInterpreter,
  deleteFixture,
  readNote,
  importRevisionNote,
  seedRevisions,
  revisionText
} from '../../../models/notebook-extensions-page.util';

test.describe('Notebook revision comparator', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_REVISIONS);
  let ui: NotebookExtensionsPage;
  let noteId: string;
  let ids: NonNullable<Awaited<ReturnType<typeof seedRevisions>>>;

  test.beforeEach(async ({ page }) => {
    noteId = '';
    ui = new NotebookExtensionsPage(page);
    noteId = await importRevisionNote(page);

    await test.step('Given two saved revisions and a distinct working copy', async () => {
      const fixture = await seedRevisions(page, noteId);
      if (!fixture) return test.skip(true, 'The configured notebook storage does not support revisions');
      ids = fixture;
      await ui.open(noteId);
      await ui.openRevisions();
      await expect(ui.revisions.getByRole('cell', { name: 'Replacement code', exact: true })).toBeVisible();
    });
  });

  test.afterEach(async ({ page }) => {
    if (noteId) await deleteFixture(page.request, noteId);
  });

  test('compares two selected revisions and displays the code for each change', async ({ page }) => {
    const panel = ui.revisions;
    const second = ui.secondRevision.getByRole('textbox');

    await test.step('Given the revision list with no comparison selected', async () => {
      const header = panel.getByRole('row').filter({ has: page.getByText('Revision name', { exact: true }) });
      await expect(header.getByText('Revision name', { exact: true })).toBeVisible();
      await expect(header.getByText('Date', { exact: true })).toBeVisible();
      // The scrollable table may expose header cells as ordinary cells.
      const revisions = panel.getByRole('row').filter({
        has: page.getByRole('cell', { name: /\S/ }),
        hasNot: page.getByText('Revision name', { exact: true })
      });
      await expect(revisions).toHaveCount(3);
      await expect(panel.getByRole('cell', { name: 'Head', exact: true })).toBeVisible();
      await expect(panel.getByRole('cell', { name: 'Baseline code', exact: true })).toBeVisible();
      await expect(panel.getByText('Please select a revision', { exact: true })).toBeVisible();
      await expect(panel.getByText('Nothing to display', { exact: true })).toBeVisible();
      await expect(second).toBeDisabled();
    });

    await test.step('When the first revision loads the second selector becomes available', async () => {
      await ui.selectRevision(ui.firstRevision, 'Baseline code');
      await expect(second).toBeEnabled();
      await ui.selectRevision(ui.secondRevision, 'Replacement code');
    });

    await test.step('Then each paragraph has the correct status and comparison direction', async () => {
      await expect(panel.getByTestId('comparison-title')).toHaveText('Revision: Baseline code --> Replacement code');
      await expect(panel.getByTestId('revision-paragraph')).toHaveCount(4);
      for (const [id, status] of [
        [ids.changed, 'differences'],
        [ids.same, 'identical'],
        [ids.added, 'added'],
        [ids.removed, 'deleted']
      ]) {
        await expect(ui.revisionItem(id).getByText(status, { exact: true })).toBeVisible();
      }
    });

    await test.step('Then selecting each change shows its deleted and inserted code', async () => {
      await ui.revisionItem(ids.changed).click();
      await expect(panel.getByTestId('diff-delete')).toHaveText(revisionText.before);
      await expect(panel.getByTestId('diff-insert')).toHaveText(revisionText.after);
      await ui.revisionItem(ids.added).click();
      await expect(panel.getByTestId('added-paragraph')).toHaveText(revisionText.added);
      await ui.revisionItem(ids.removed).click();
      await expect(panel.getByTestId('deleted-paragraph')).toHaveText(revisionText.removed);
    });
  });

  test('clicking a revision compares it to its predecessor', async () => {
    const panel = ui.revisions;

    await test.step('When the newer saved revision row is clicked', async () => {
      await panel.getByRole('row', { name: /Replacement code/ }).click();
    });

    await test.step('Then the adjacent revisions are selected and the difference is shown', async () => {
      await expect(panel.getByTestId('comparison-title')).toHaveText('Revision: Baseline code --> Replacement code');
      await expect(ui.firstRevision).toContainText('Baseline code');
      await expect(ui.secondRevision).toContainText('Replacement code');
      await expect(ui.revisionItem(ids.changed).getByText('differences', { exact: true })).toBeVisible();
    });
  });
});

test.describe('Notebook form', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_NOTE_FORM);
  let ui: NotebookExtensionsPage;
  let paragraph: NotebookParagraphPage;
  let noteId: string;
  let settingId: string;

  test.beforeEach(async ({ page }) => {
    noteId = '';
    settingId = '';
    ui = new NotebookExtensionsPage(page);
    paragraph = new NotebookParagraphPage(page);
    const markdown = await createMarkdownSetting(page.request);
    settingId = markdown.id;
    noteId = await createNoteWithInterpreter(
      page.request,
      markdown.name,
      `%${markdown.name}\nNote value $\${label=initial}`
    );

    await test.step('Given an untitled note form created by running Markdown', async () => {
      await ui.open(noteId);
      await paragraph.runParagraph();
      await expect(paragraph.resultDisplay.getByText('Note value initial', { exact: true })).toBeVisible();
      await expect(ui.formTitle.getByText('Untitled Form', { exact: true })).toBeVisible();
      await expect(ui.noteField).toBeVisible();
      await expect(ui.noteField).toHaveValue('initial');
    });
  });

  test.afterEach(async ({ page }) => {
    try {
      if (noteId) await deleteFixture(page.request, noteId);
    } finally {
      if (settingId) await expect(await page.request.delete(`/api/interpreter/setting/${settingId}`)).toBeOK();
    }
  });

  test('persists a note-level value and uses it when the paragraph is run after reload', async ({ page }) => {
    await test.step('When the note-level field is changed and saved', async () => {
      await ui.noteField.fill('updated');
      await ui.noteField.blur();
      await expect.poll(async () => (await readNote(page.request, noteId)).noteParams?.label).toBe('updated');
    });

    await test.step('Then the form reloads the changed value', async () => {
      await ui.reload();
      await expect(ui.noteField).toHaveValue('updated');
      await expect(paragraph.resultDisplay.getByText('Note value initial', { exact: true })).toBeVisible();
    });

    await test.step('When the paragraph is run manually, the result uses the saved value', async () => {
      await paragraph.runParagraph();
      await expect(paragraph.resultDisplay.getByText('Note value updated', { exact: true })).toBeVisible();
      await expect(paragraph.status).toHaveText('FINISHED');
    });
  });

  test('renames the note form and persists the title', async ({ page }) => {
    await test.step('When the form title is committed with Enter', async () => {
      await ui.formTitle.getByText('Untitled Form', { exact: true }).click();
      const input = ui.formTitle.getByRole('textbox');
      await input.fill('Report parameters');
      await input.press('Enter');
      await expect(ui.formTitle.getByText('Report parameters', { exact: true })).toBeVisible();
    });

    await test.step('Then the title survives a reload', async () => {
      await expect
        .poll(async () => (await readNote(page.request, noteId)).config.noteFormTitle)
        .toBe('Report parameters');
      await ui.reload();
      await expect(ui.formTitle.getByText('Report parameters', { exact: true })).toBeVisible();
    });
  });

  test('removing the last note field hides the form', async () => {
    await test.step('When the only field is removed', async () => {
      await ui.noteForm.getByTestId('remove-form').click();
    });

    await test.step('Then the input and form disappear', async () => {
      await expect(ui.noteField).toHaveCount(0);
      await expect(ui.noteForm).toBeHidden();
      await expect(paragraph.resultDisplay.getByText('Note value initial', { exact: true })).toBeVisible();
    });
  });
});
