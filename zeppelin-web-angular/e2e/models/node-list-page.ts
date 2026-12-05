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
import { BasePage } from './base-page';
import { NoteCreateModal } from './note-create-modal';
import { NoteImportModal } from './note-import-modal';

export class NodeListPage extends BasePage {
  readonly nodeListContainer: Locator;
  readonly importNoteButton: Locator;
  readonly createNewNoteButton: Locator;
  readonly filterInput: Locator;
  readonly treeView: Locator;
  readonly notes: Locator;
  readonly trashFolder: Locator;
  private readonly noteCreateModal: NoteCreateModal;
  private readonly noteImportModal: NoteImportModal;

  constructor(page: Page) {
    super(page);
    this.nodeListContainer = page.locator('zeppelin-node-list');
    this.importNoteButton = page.getByText('Import Note', { exact: true }).first();
    this.createNewNoteButton = page.getByText('Create new Note', { exact: true }).first();
    this.filterInput = page.locator('zeppelin-node-list input[placeholder*="Filter"]');
    this.treeView = page.locator('zeppelin-node-list nz-tree');
    this.notes = page.locator('nz-tree-node').filter({ has: page.locator('.ant-tree-node-content-wrapper .file') });
    this.trashFolder = page.locator('nz-tree-node').filter({ hasText: '~Trash' });
    this.noteCreateModal = new NoteCreateModal(page);
    this.noteImportModal = new NoteImportModal(page);
  }

  async clickImportNote(): Promise<void> {
    await this.importNoteButton.click();
    await this.waitForDialogFocus(this.noteImportModal.importAsInput);
  }

  async clickCreateNewNote(): Promise<void> {
    await this.createNewNoteButton.click();
    await this.waitForDialogFocus(this.noteCreateModal.noteNameInput);
  }

  noteLinkByName(noteName: string): Locator {
    return this.nodeListContainer.getByRole('link', { name: noteName, exact: true });
  }

  async clickNote(noteName: string): Promise<void> {
    await this.noteLinkByName(noteName).click();
  }

  async getAllVisibleNoteNames(): Promise<string[]> {
    const noteElements = await this.notes.all();
    const names: string[] = [];
    for (const note of noteElements) {
      const text = await note.textContent();
      if (text) {
        names.push(text.trim());
      }
    }
    return names;
  }
}
