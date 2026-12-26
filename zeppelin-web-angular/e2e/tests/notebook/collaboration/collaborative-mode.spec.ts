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

import { expect, Page, test } from '@playwright/test';
import { CollaborationPage } from 'e2e/models/collaboration-page';
import { NotebookKeyboardPage } from 'e2e/models/notebook-keyboard-page';
import { installCommitParagraphProbe } from 'e2e/models/notebook-save-timing.util';
import {
  addPageAnnotationBeforeEach,
  createTestNotebook,
  PAGES,
  performLoginIfRequired,
  skipWhenAuthenticationIsStillRequired,
  waitForNotebookLinks,
  waitForZeppelinReady
} from '../../../utils';

const prepareWorkspace = async (page: Page): Promise<void> => {
  await page.goto('/#/');
  await waitForZeppelinReady(page);
  await performLoginIfRequired(page);
  await skipWhenAuthenticationIsStillRequired(page);
  await waitForNotebookLinks(page);
};

test.describe('Collaborative mode', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK);

  // Both viewers share one principal (same storageState); cross-principal routing/permissions are out of scope here.
  test('syncs paragraph editor changes between two notebook viewers', async ({ page, browser }) => {
    const syncText = `collaborative_mode_text_${Date.now()}`;
    const collaborationPage = new CollaborationPage(page);

    await prepareWorkspace(page);

    const { noteId } = await createTestNotebook(page);
    await collaborationPage.openNotebook(noteId);

    const collaboratorContext = await browser.newContext({ storageState: await page.context().storageState() });
    const collaboratorPage = await collaboratorContext.newPage();
    const collaboratorView = new CollaborationPage(collaboratorPage);

    try {
      await collaboratorPage.goto('/#/');
      await waitForZeppelinReady(collaboratorPage);
      await performLoginIfRequired(collaboratorPage);
      await skipWhenAuthenticationIsStillRequired(collaboratorPage);
      await collaboratorView.openNotebook(noteId);

      await expect(collaborationPage.editor).toBeVisible({ timeout: 15000 });
      await expect(collaboratorView.editor).toBeVisible({ timeout: 15000 });

      await collaborationPage.typeInEditor(syncText);

      await expect(collaborationPage.editorText).toContainText(syncText, { timeout: 15000 });
      await expect(collaboratorView.editorText).toContainText(syncText, { timeout: 30000 });
    } finally {
      await collaboratorContext.close();
    }
  });

  test('keeps typing in the active paragraph after a REST insert', async ({ page }) => {
    const workspace = new CollaborationPage(page);
    const keyboard = new NotebookKeyboardPage(page);
    const commits = await installCommitParagraphProbe(page);
    await prepareWorkspace(page);
    const { noteId } = await createTestNotebook(page);
    const append = async (text: string) => {
      const response = await page.request.post(`/api/notebook/${noteId}/paragraph`, { data: { text } });
      await expect(response).toBeOK();
      return (await response.json()).body as string;
    };

    const saved = '%sh echo second';
    const draft = `${saved} draft`;
    const secondId = await append(saved);
    const editor = page.getByTestId(secondId).getByRole('textbox', { name: 'Editor content', exact: true });
    await test.step('Given a selection in an unsaved draft in the second paragraph', async () => {
      await workspace.openNotebook(noteId);
      await keyboard.waitForEditorRendered(1);
      await keyboard.tryFocusCodeEditor(1);
      await expect(editor).toBeFocused();
      await page.keyboard.press('End');
      await page.keyboard.insertText(' draft');
      await expect.poll(() => keyboard.getCodeEditorContentByIndex(1)).toBe(draft);
      await page.keyboard.press('Shift+ArrowLeft');
      await page.keyboard.press('Shift+ArrowLeft');
    });

    await test.step('When a REST client adds another paragraph', async () => {
      const addedId = await append('%sh echo added');
      await expect(page.getByTestId(addedId)).toContainText('added');
    });

    await test.step('Then the draft and focus survive without a save', async () => {
      await expect(editor).toBeFocused();
      await expect.poll(() => keyboard.getCodeEditorContentByIndex(1)).toBe(draft);
      expect(await keyboard.getParagraphTextByIndex(1)).toBe(saved);
      expect(commits.commitCount()).toBe(0);
    });

    await test.step('Then typing replaces the selection and the first save includes that change', async () => {
      await page.keyboard.insertText('Q');
      const edited = `${saved} draQ`;
      await expect.poll(() => keyboard.getCodeEditorContentByIndex(1)).toBe(edited);
      await page.keyboard.press('Escape');
      const [commit] = await commits.waitForCommitCount(1);
      expect(commit.data.id).toBe(secondId);
      expect(commit.data.paragraph).toBe(edited);
    });
  });

  test('toggles between personal and collaboration mode from the action bar', async ({ page }) => {
    const collaborationPage = new CollaborationPage(page);

    await prepareWorkspace(page);

    const principal = await collaborationPage.getPrincipal();
    test.skip(!principal || principal === 'anonymous', 'The mode toggle is not rendered for anonymous principals');

    const { noteId } = await createTestNotebook(page);
    await collaborationPage.openNotebook(noteId);

    await expect(collaborationPage.switchToPersonalModeButton).toBeVisible({ timeout: 15000 });

    await collaborationPage.switchToPersonalModeButton.click();
    await collaborationPage.confirmPersonalizedModeChange();
    await expect(collaborationPage.switchToCollaborationModeButton).toBeVisible({ timeout: 15000 });

    await collaborationPage.switchToCollaborationModeButton.click();
    await collaborationPage.confirmPersonalizedModeChange();
    await expect(collaborationPage.switchToPersonalModeButton).toBeVisible({ timeout: 15000 });
  });
});
