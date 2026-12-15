/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { randomUUID } from 'node:crypto';
import { expect, Page, test } from '@playwright/test';
import type { Interpreter } from '../../../../src/app/interfaces/interpreter';
import { E2E_TEST_FOLDER } from '../../../models/base-page';
import { NotebookParagraphPage } from '../../../models/notebook-paragraph-page';
import { addPageAnnotationBeforeEach, PAGES, waitForZeppelinReady } from '../../../utils';

const MANUAL_FORMS = `%python
label = z.textbox("label", "initial")
z.password("passcode")
color = z.select("color", [("r", "Red"), ("b", "Blue")], "r")
z.checkbox("fruit", [("a", "Apple")], ["a"])
print("Selection: " + label + "/" + color)`;

const createFormNote = async (page: Page, text: string, runOnSelectionChange: boolean) => {
  const created = await page.request.post('/api/notebook', {
    data: {
      notePath: `${E2E_TEST_FOLDER}/ParagraphDynamicForms_${randomUUID()}`,
      defaultInterpreterGroup: 'python',
      addingEmptyParagraph: false,
      paragraphs: [{ text, config: { runOnSelectionChange } }]
    }
  });
  await expect(created).toBeOK();
  return (await created.json()).body as string;
};

const CHECKBOX_PARAGRAPH = `%python
selected = z.checkbox("fruit", [("a", "Apple"), ("b", "Banana")], ["a"])
print("Selected fruit: " + ",".join(sorted(selected)))`;

test.describe('Paragraph dynamic forms', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.SHARE_DYNAMIC_FORMS);

  let paragraph: NotebookParagraphPage;

  test.beforeEach(async ({ page }) => {
    paragraph = new NotebookParagraphPage(page);
    const settings = await page.request.get('/api/interpreter/setting');
    await expect(settings).toBeOK();
    const interpreters = (await settings.json()).body as Interpreter[];
    test.skip(
      !interpreters.some(setting => setting.name === 'python' && setting.group === 'python'),
      'The standard %python interpreter setting is unavailable'
    );
  });

  test('manual forms submit on Enter and lock when execution starts', async ({ page }) => {
    const { formText, formPassword, formSelect, formOptions, dynamicForms, status, resultDisplay } = paragraph;
    const apple = dynamicForms.getByRole('checkbox', { name: 'Apple', exact: true });
    let runCount = 0;
    await page.clock.install();
    page.on('websocket', socket => {
      socket.on('framesent', ({ payload }) => {
        if (typeof payload === 'string' && payload.includes('"RUN_PARAGRAPH"')) {
          const message = JSON.parse(payload);
          if (message.op === 'RUN_PARAGRAPH') runCount++;
        }
      });
    });
    const noteId = await createFormNote(page, MANUAL_FORMS, false);
    try {
      await test.step('Given a Python paragraph with manual submission and populated defaults', async () => {
        await page.goto(`/#/notebook/${noteId}`);
        await waitForZeppelinReady(page);
        await paragraph.runParagraph();
        await expect(resultDisplay.getByText('Selection: initial/r', { exact: true })).toBeVisible({ timeout: 30000 });
        await expect(status).toHaveText('FINISHED');
        await expect(formText).toHaveValue('initial');
        await expect(formSelect).toContainText('Red');
        await expect(apple).toBeChecked();
        expect(runCount).toBe(1);
      });

      await test.step('When editing a masked value and choosing Blue, no run is sent after the debounce window', async () => {
        // ZEPPELIN-6800: Selecting the paragraph through the password field steals input focus.
        await paragraph.focusFormParagraph();
        await formPassword.fill('sample-input');
        await expect(formPassword).toHaveValue('sample-input');
        await expect(formPassword).toHaveAttribute('type', 'password');
        await formSelect.click();
        await formOptions.getByText('Blue', { exact: true }).click();
        await expect(formSelect).toContainText('Blue');
        await formText.fill('updated');
        await expect(formText).toHaveValue('updated');
        await page.clock.fastForward(1000);
        await expect(resultDisplay.getByText('Selection: initial/r', { exact: true })).toBeVisible();
        expect(runCount).toBe(1);
      });

      await test.step('Then Enter submits the values and locks the fields during execution', async () => {
        await paragraph.submitFormAndVerifyLock();
        await expect(resultDisplay.getByText('Selection: updated/b', { exact: true })).toBeVisible();
        await expect(status).toHaveText('FINISHED');
        await expect(formText).toHaveValue('updated');
        await expect(formSelect).toContainText('Blue');
      });
    } finally {
      await expect(await page.request.delete(`/api/notebook/${noteId}`)).toBeOK();
    }
  });

  test('changing a checkbox reruns the Python paragraph with the selected values', async ({ page }) => {
    const noteId = await test.step('Given a Python paragraph with run-on-change enabled', () =>
      createFormNote(page, CHECKBOX_PARAGRAPH, true));

    try {
      const apple = paragraph.dynamicForms.getByRole('checkbox', { name: 'Apple', exact: true });
      const banana = paragraph.dynamicForms.getByRole('checkbox', { name: 'Banana', exact: true });

      await test.step('When the paragraph runs, its checkbox defaults are rendered and used in the result', async () => {
        await page.goto(`/#/notebook/${noteId}`);
        await waitForZeppelinReady(page);
        await paragraph.runParagraph();
        await expect(paragraph.resultDisplay.getByText('Selected fruit: a', { exact: true })).toBeVisible({
          timeout: 30000
        });
        await expect(paragraph.status).toHaveText('FINISHED');
        await expect(apple).toBeChecked();
        await expect(banana).not.toBeChecked();
      });

      await test.step('Then selecting Banana produces a new result with both option values', async () => {
        await banana.check();
        await expect(paragraph.resultDisplay.getByText('Selected fruit: a,b', { exact: true })).toBeVisible({
          timeout: 15000
        });
        await expect(paragraph.status).toHaveText('FINISHED');
        await expect(apple).toBeChecked();
        await expect(banana).toBeChecked();
      });
    } finally {
      const deleted = await page.request.delete(`/api/notebook/${noteId}`);
      await expect(deleted).toBeOK();
    }
  });
});
