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
import { NotebookKeyboardPage } from '../../../models/notebook-keyboard-page';
import { addPageAnnotationBeforeEach, createTestNotebook, PAGES, waitForZeppelinReady } from '../../../utils';

test.describe('Notebook edit recovery on reconnect', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK);
  let notebook: NotebookKeyboardPage;
  let noteId: string | undefined;

  test.beforeEach(({ page }) => {
    notebook = new NotebookKeyboardPage(page);
    noteId = undefined;
  });

  test.afterEach(async ({ page }) => {
    if (noteId) {
      const response = await page.request.delete(`/api/notebook/${noteId}`);
      expect(response.ok()).toBe(true);
    }
  });

  for (const op of ['RUN_PARAGRAPH', 'COMMIT_PARAGRAPH']) {
    test(`recovers an edit when ${op} is lost before reaching the server`, async ({ page }) => {
      const text = '%sh echo recovered';
      let dropped = false;
      let forwardedRuns = 0;
      await test.step('Given an editable notebook and a socket that will drop one frame', async () => {
        await page.routeWebSocket(/\/ws(\?|$)/, socket => {
          const server = socket.connectToServer();
          socket.onMessage(async message => {
            const frame = JSON.parse(message.toString());
            if (!dropped && frame.op === op && frame.data?.paragraph === text) {
              dropped = true;
              await socket.close({ code: 4000 });
              await server.close();
              return;
            }
            if (frame.op === 'RUN_PARAGRAPH') {
              forwardedRuns++;
            }
            server.send(message);
          });
        });
        await page.goto('/#/');
        await waitForZeppelinReady(page);
        noteId = (await createTestNotebook(page)).noteId;
        await page.goto(`/#/notebook/${noteId}`);
        await notebook.waitForEditorRendered(0);
        await notebook.setCodeEditorContent('%sh echo old');
      });

      await test.step('When the socket disconnects during the edit', async () => {
        await notebook.pressSelectAll();
        await page.keyboard.insertText(text);
        await page.keyboard.press(op === 'RUN_PARAGRAPH' ? 'Shift+Enter' : 'Escape');
        await expect.poll(() => dropped).toBe(true);
      });

      await test.step('Then the edit survives reconnect and is saved without replaying execution', async () => {
        await expect.poll(() => notebook.getParagraphTextByIndex(0), { timeout: 30000 }).toBe(text);
        await expect.poll(() => notebook.getCodeEditorContentByIndex(0)).toBe(text);
        expect(forwardedRuns).toBe(0);
      });
    });
  }
});
