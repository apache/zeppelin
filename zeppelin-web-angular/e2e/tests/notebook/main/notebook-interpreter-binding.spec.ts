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
import { createNote, deleteFixture, readNote, stubRestart } from '../../../models/notebook-extensions-page.util';

test.describe('Notebook interpreter binding', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_INTERPRETER_BINDING);
  let ui: NotebookExtensionsPage;
  let noteId: string;
  let bindings: { name: string; id: string }[];
  let saves: string[][];

  test.beforeEach(async ({ page }) => {
    noteId = '';
    ui = new NotebookExtensionsPage(page);
    noteId = await createNote(page.request, '%md bindings', '%sh echo bindings');
    bindings = [];
    saves = [];
    page.on('websocket', socket => {
      socket.on('framereceived', ({ payload }) => {
        if (typeof payload === 'string' && payload.includes('"INTERPRETER_BINDINGS"')) {
          const { op, data } = JSON.parse(payload);
          if (op === 'INTERPRETER_BINDINGS' && data.noteId === noteId) bindings = data.interpreterBindings;
        }
      });
      socket.on('framesent', ({ payload }) => {
        if (typeof payload === 'string' && payload.includes('"SAVE_INTERPRETER_BINDINGS"')) {
          const { op, data } = JSON.parse(payload);
          if (op === 'SAVE_INTERPRETER_BINDINGS' && data.noteId === noteId) saves.push(data.selectedSettingIds);
        }
      });
    });

    await test.step('Given a writable note using Markdown and Shell with Markdown first', async () => {
      await ui.open(noteId);
      await ui.openInterpreterSettings();
      const panel = ui.interpreterSettings;
      await expect(panel.getByRole('heading', { name: 'Settings', exact: true })).toBeVisible();
      await expect(panel.getByRole('heading', { name: 'Interpreter binding', exact: true })).toBeVisible();
      await expect(ui.defaultInterpreter).toHaveAccessibleName(/^md\b/);
      await expect(ui.binding('sh').getByRole('button', { pressed: true })).toBeVisible();
      await expect.poll(() => bindings.map(item => item.name)).toEqual(expect.arrayContaining(['md', 'sh']));
      await expect(ui.bindings.getByRole('button')).toHaveCount(bindings.length);
    });
  });

  test.afterEach(async ({ page }) => {
    if (noteId) await deleteFixture(page.request, noteId);
  });

  test('saves only selected interpreter IDs', async () => {
    const shell = ui.binding('sh').getByRole('button');
    const selected = bindings.filter(item => item.name !== 'sh').map(item => item.id);

    await test.step('When Shell is deselected and the remaining bindings are saved', async () => {
      await shell.click();
      await expect(shell).toHaveAttribute('aria-pressed', 'false');
      await ui.interpreterSettings.getByRole('button', { name: 'Save', exact: true }).click();
    });

    await test.step('Then the panel closes and the write excludes Shell', async () => {
      await expect(ui.interpreterSettings).toBeHidden();
      await expect.poll(() => saves).toEqual([selected]);
    });
  });

  test('cancel discards both the new order and the selection change', async () => {
    const markdown = ui.binding('md').getByRole('button');

    await test.step('When Shell is moved first and Markdown is deselected', async () => {
      await ui.moveInterpreterToFront('sh');
      await expect(ui.defaultInterpreter).toHaveAccessibleName(/^sh\b/);
      await markdown.click();
      await expect(markdown).toHaveAttribute('aria-pressed', 'false');
    });

    await test.step('Then Cancel closes without a write and reopening restores the original default', async () => {
      await ui.interpreterSettings.getByRole('button', { name: 'Cancel', exact: true }).click();
      await expect(ui.interpreterSettings).toBeHidden();
      await ui.openInterpreterSettings();
      await expect(ui.defaultInterpreter).toHaveAccessibleName(/^md\b/);
      await expect(markdown).toHaveAttribute('aria-pressed', 'true');
      expect(saves).toHaveLength(0);
    });
  });

  test('persists a different default interpreter for the current notebook', async ({ page }) => {
    await test.step('When Shell is moved to the first position and saved', async () => {
      await ui.moveInterpreterToFront('sh');
      await expect(ui.defaultInterpreter).toHaveAccessibleName(/^sh\b/);
      await ui.interpreterSettings.getByRole('button', { name: 'Save', exact: true }).click();
      await expect(ui.interpreterSettings).toBeHidden();
      await expect.poll(async () => (await readNote(page.request, noteId)).defaultInterpreterGroup).toBe('sh');
    });

    await test.step('Then Shell remains the default after reopening the notebook', async () => {
      await ui.reload();
      await ui.openInterpreterSettings();
      await expect(ui.defaultInterpreter).toHaveAccessibleName(/^sh\b/);
    });
  });

  test('confirms restart of the selected interpreter without restarting the server process', async ({ page }) => {
    const restarts = await stubRestart(page);
    const dialog = ui.dialog('Restart interpreter');

    await test.step('When the Shell restart action is opened', async () => {
      await ui.binding('sh').getByTestId('restart-interpreter').click();
      await expect(dialog).toContainText('Do you want to restart sh interpreter?');
      expect(restarts).toHaveLength(0);
    });

    await test.step('Then confirming sends one restart request for this interpreter and note', async () => {
      await dialog.getByRole('button', { name: 'OK', exact: true }).click();
      await expect(dialog).toBeHidden();
      expect(restarts).toEqual([{ id: bindings.find(item => item.name === 'sh')?.id, noteId }]);
    });
  });
});
