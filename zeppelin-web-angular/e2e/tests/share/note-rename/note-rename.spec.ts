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

import { test, expect } from '@playwright/test';
import { NoteRenamePage } from '../../../models/note-rename-page';
import { NoteRenamePageUtil } from '../../../models/note-rename-page.util';
import {
  addPageAnnotationBeforeEach,
  createTestNotebook,
  navigateToNotebookWithFallback,
  PAGES,
  waitForZeppelinReady
} from '../../../utils';

test.describe('Note Rename', () => {
  // JUSTIFIED: page objects and notebook ids are stored in describe scope; fullyParallel can overwrite them.
  test.describe.configure({ mode: 'default' });

  let renameRequests: string[];
  let noteRenamePage: NoteRenamePage;
  let noteRenameUtil: NoteRenamePageUtil;
  let testNotebook: { noteId: string; paragraphId: string };

  addPageAnnotationBeforeEach(PAGES.SHARE.NOTE_RENAME);

  test.beforeEach(async ({ page }) => {
    renameRequests = [];
    page.on('websocket', socket => {
      socket.on('framesent', ({ payload }) => {
        if (typeof payload !== 'string' || !payload.includes('"NOTE_RENAME"')) {
          return;
        }
        const { op, data } = JSON.parse(payload);
        if (op === 'NOTE_RENAME') {
          renameRequests.push(data.id);
        }
      });
    });
    noteRenamePage = new NoteRenamePage(page);
    noteRenameUtil = new NoteRenamePageUtil(noteRenamePage);

    await page.goto('/#/');
    await waitForZeppelinReady(page);

    // Create a test notebook for each test
    testNotebook = await createTestNotebook(page);

    // Navigate to the test notebook and wait for the notebook component to bind
    // to backend data. Hash-route navigation can leave the home shell visible
    // for a short time in auth mode, which makes the title locator race.
    await navigateToNotebookWithFallback(page, testNotebook.noteId);
  });

  const savedTitle = async (): Promise<string> => {
    const { noteId } = testNotebook;
    const response = await noteRenamePage.page.request.get(`/api/notebook/${noteId}`, { failOnStatusCode: true });
    const { body } = await response.json();
    expect(body.id).toBe(noteId);
    return body.name;
  };

  test('Given notebook page is loaded, When checking note title, Then title should be displayed', async () => {
    await expect(noteRenamePage.noteTitle).toBeVisible();
  });

  test('Given note title is displayed, When checking default title, Then title should match pattern', async () => {
    await noteRenameUtil.verifyTitleText('TestNotebook');
  });

  test('Given note title is displayed, When clicking title, Then title input should appear', async () => {
    await noteRenamePage.clickTitle();
    await expect(noteRenamePage.noteTitleInput).toBeVisible();
  });

  test('Given title input is displayed, When entering new title and pressing Enter, Then title should be updated', async () => {
    const title = `Test Note 1-${Date.now()}`;
    await noteRenameUtil.verifyTitleCanBeChanged(title);
    await expect.poll(savedTitle).toBe(title);
  });

  test('Given title input is displayed, When entering new title and blurring, Then title should be updated', async () => {
    const newTitle = `Test Note 2-${Date.now()}`;
    await noteRenamePage.clickTitle();
    await noteRenamePage.clearTitle();
    await noteRenamePage.enterTitle(newTitle);
    await noteRenamePage.blur();
    await noteRenameUtil.verifyTitleText(newTitle);
    await expect.poll(savedTitle).toBe(newTitle);
  });

  test('Given title input is displayed, When entering text and pressing Escape, Then changes should be cancelled', async () => {
    const originalTitle = await savedTitle();
    await expect(noteRenamePage.noteTitle).toHaveText(originalTitle);
    await noteRenamePage.clickTitle();
    await noteRenamePage.clearTitle();
    await noteRenamePage.enterTitle('Temporary Title');
    await noteRenamePage.pressEscape();
    await expect(noteRenamePage.noteTitle).toHaveText(originalTitle);
    await expect(noteRenamePage.noteTitleInput).not.toBeVisible();
    expect(await savedTitle()).toBe(originalTitle);
    expect(renameRequests).not.toContain(testNotebook.noteId);
  });

  test('Given title input is displayed, When clearing title and pressing Enter, Then empty title should not be allowed', async () => {
    const originalTitle = await savedTitle();
    await expect(noteRenamePage.noteTitle).toHaveText(originalTitle);
    await noteRenamePage.clickTitle();
    await noteRenamePage.clearTitle();
    await noteRenamePage.pressEnter();
    await expect(noteRenamePage.noteTitle).toHaveText(originalTitle);
    expect(await savedTitle()).toBe(originalTitle);
    expect(renameRequests).not.toContain(testNotebook.noteId);
  });

  test('Given note title exists, When changing title multiple times, Then each change should persist', async () => {
    for (const step of ['First', 'Second', 'Third']) {
      const title = `${step} Change-${Date.now()}`;
      await noteRenameUtil.verifyTitleCanBeChanged(title);
      await expect.poll(savedTitle).toBe(title);
    }
  });

  test('Given title is in edit mode, When checking input visibility, Then input should be visible and title should be hidden', async () => {
    await noteRenamePage.clickTitle();
    await expect(noteRenamePage.noteTitleInput).toBeVisible();
    await expect(noteRenamePage.noteTitle.locator('span.text')).toBeHidden();
  });

  test('Given title has special characters, When renaming with special characters, Then special characters should be preserved', async () => {
    const title = `Test-Note_123 (v2)-${Date.now()}`;
    await noteRenamePage.clickTitle();
    await noteRenamePage.clearTitle();
    await noteRenamePage.enterTitle(title);
    await noteRenamePage.pressEnter();
    await noteRenameUtil.verifyTitleText(title);
    await expect.poll(savedTitle).toBe(title);
  });
});
