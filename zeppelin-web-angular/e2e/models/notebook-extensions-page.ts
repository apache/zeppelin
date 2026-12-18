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

import { Locator, Page } from '@playwright/test';

import { waitForZeppelinReady } from '../utils';

export class NotebookExtensionsPage {
  readonly permissions: Locator;
  readonly owners: Locator;
  readonly readers: Locator;
  readonly interpreterSettings: Locator;
  readonly bindings: Locator;
  readonly defaultInterpreter: Locator;
  readonly revisions: Locator;
  readonly firstRevision: Locator;
  readonly secondRevision: Locator;
  readonly noteForm: Locator;
  readonly noteField: Locator;
  readonly formTitle: Locator;

  constructor(private readonly page: Page) {
    this.permissions = page.getByTestId('note-permissions');
    this.owners = this.permissions.getByTestId('permission-owners');
    this.readers = this.permissions.getByTestId('permission-readers');
    this.interpreterSettings = page.getByTestId('interpreter-binding');
    this.bindings = this.interpreterSettings.getByTestId('binding-row');
    this.defaultInterpreter = this.bindings.getByRole('button').filter({ hasText: '(default)' });
    this.revisions = page.getByTestId('revision-comparator');
    this.firstRevision = this.revisions.getByTestId('first-revision');
    this.secondRevision = this.revisions.getByTestId('second-revision');
    this.noteForm = page.getByTestId('note-form');
    this.noteField = this.noteForm.getByTestId('note-fields').getByRole('textbox');
    this.formTitle = this.noteForm.getByTestId('form-title');
  }

  dialog(title: string): Locator {
    return this.page.getByRole('dialog').filter({ has: this.page.getByText(title, { exact: true }) });
  }

  binding(name: string): Locator {
    return this.bindings.filter({
      has: this.page.getByTestId('interpreter-name').and(this.page.getByText(name, { exact: true }))
    });
  }

  revisionItem(id: string): Locator {
    return this.revisions.getByTestId('revision-paragraph').filter({ has: this.page.getByText(id, { exact: true }) });
  }

  async open(noteId: string): Promise<void> {
    await this.page.goto(`/#/notebook/${noteId}`);
    await waitForZeppelinReady(this.page);
  }

  async reload(): Promise<void> {
    await this.page.reload();
    await waitForZeppelinReady(this.page);
  }

  async openPermissions(): Promise<void> {
    await this.page.getByTestId('open-permissions').click();
  }

  async openInterpreterSettings(): Promise<void> {
    await this.page.getByTestId('open-interpreters').click();
  }

  async moveInterpreterToFront(name: string): Promise<void> {
    const source = this.binding(name);
    // JUSTIFIED: the first row determines the default interpreter.
    const target = this.bindings.first();
    await source.scrollIntoViewIfNeeded();
    const from = await source.boundingBox();
    const to = await target.boundingBox();
    if (!from || !to) {
      throw new Error('Interpreter rows must be visible before reordering');
    }
    // Drag the row away from its buttons, crossing the CDK drag threshold before the first row.
    const x = from.x + from.width - 12;
    const y = from.y + from.height / 2;
    await this.page.mouse.move(x, y);
    await this.page.mouse.down();
    try {
      await this.page.mouse.move(x, y - 10);
      await this.page.mouse.move(x, to.y + to.height / 2, { steps: 12 });
    } finally {
      await this.page.mouse.up();
    }
  }

  async openRevisions(): Promise<void> {
    await this.page.getByTestId('compare-revisions').click();
  }

  async clearOwner(): Promise<void> {
    const input = this.owners.getByRole('textbox');
    await input.press('Backspace');
    await input.press('Escape');
  }

  async searchPrincipal(group: Locator, query: string): Promise<void> {
    const input = group.getByRole('textbox');
    await input.click();
    await input.fill(query);
  }

  async selectPrincipal(name: string): Promise<void> {
    await this.page.getByText(name, { exact: true }).filter({ visible: true }).click();
    await this.page.keyboard.press('Escape');
  }

  async selectRevision(field: Locator, label: string): Promise<void> {
    await field.click();
    await this.page.getByText(`${label} - `, { exact: false }).filter({ visible: true }).click();
  }
}
