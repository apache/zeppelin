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

import { expect, JSHandle, Locator, Page } from '@playwright/test';
import type { NotebookRepo } from '../../src/app/interfaces/notebook-repo';
import { waitForZeppelinReady } from '../utils';
import { BasePage } from './base-page';

// Shared by every spec that runs the same assertions against both branches of the ZEPPELIN-6631 flag, using the
// `{label, query}` loop documented in e2e/AGENTS.md, so the flag's query string has one place to change. `mount` lets
// a caller assert which branch actually rendered (see `reactMountedList` below) - without it, a spec whose assertions
// pass on both branches' markup would still report a "React list" pass if the remote failed to load and the host fell
// back to Angular.
export const NOTEBOOK_REPOS_BRANCHES = [
  { label: 'Angular list', query: '', mount: false },
  { label: 'React list', query: '?reactNotebookRepos=true', mount: true }
] as const;

export class NotebookReposPage extends BasePage {
  readonly pageDescription: Locator;
  readonly repositoryItems: Locator;
  // The outer [data-testid="react-notebook-repo-list"] div is rendered as soon as the flag is on
  // (notebook-repos.component.html's @if), before ReactMountDirective has even started loading the remote, so it
  // alone can't tell "mounted" from "flag on, still loading, or loading failed and fell back". The nested
  // [data-testid="notebook-repo-list"] only exists once NotebookRepoList.tsx itself has actually rendered inside that
  // host, so this locator is scoped to it, matching react-notebook-repo-list.spec.ts's MOUNTED_LIST.
  readonly reactMountedList: Locator;

  constructor(page: Page) {
    super(page);
    this.pageDescription = page.locator("text=Manage your Notebook Repositories' settings.");
    // Shared id, not the Angular element: /notebook-repos is a migration seam
    // and these models have to survive the flip.
    this.repositoryItems = page.locator('[data-testid="notebook-repo-item"]');
    this.reactMountedList = page.locator('[data-testid="react-notebook-repo-list"] [data-testid="notebook-repo-list"]');
  }

  // `query` carries the ZEPPELIN-6631 React flag (e.g. '?reactNotebookRepos=true'),
  // so callers can drive the same workflow through either branch.
  async navigate(query = ''): Promise<void> {
    await this.navigateToRoute(`/notebook-repos${query}`, { timeout: 60000 });
    await this.page.waitForURL('**/#/notebook-repos*', { timeout: 60000 });
    await waitForZeppelinReady(this.page);
    // [data-testid="notebook-repo-item"], not the Angular-only zeppelin-notebook-repo-item element,
    // since that tag never exists on the React branch, so the race would silently lose all its
    // coverage there the moment the header arm ever got slow.
    await Promise.race([
      this.zeppelinPageHeader.filter({ hasText: 'Notebook Repository' }).waitFor({ state: 'visible' }),
      this.repositoryItems.first().waitFor({ state: 'visible' })
    ]);
  }

  // For specs looping NOTEBOOK_REPOS_BRANCHES: folds the mount assertion into the navigation itself, rather than
  // leaving it to each call site. A spec that destructures only `{ label, query }` and calls `navigate(query)`
  // directly would compile and run fine on a remote that failed to load - that's the exact gap a prior review round
  // found and fixed; this method exists so a future branch-parametrized spec can't reopen it by omission.
  async navigateBranch(branch: (typeof NOTEBOOK_REPOS_BRANCHES)[number]): Promise<void> {
    await this.navigate(branch.query);
    // JUSTIFIED: any visible card confirms the list has rendered before checking the branch.
    await expect(this.repositoryItems.first()).toBeVisible({ timeout: 15000 });
    await expect(this.reactMountedList).toHaveCount(branch.mount ? 1 : 0);
  }

  async navigateWithSettings(branch: (typeof NOTEBOOK_REPOS_BRANCHES)[number]): Promise<NotebookRepo[]> {
    const [response] = await Promise.all([
      this.page.waitForResponse(
        res => res.request().method() === 'GET' && new URL(res.url()).pathname === '/api/notebook-repositories'
      ),
      this.navigateBranch(branch)
    ]);
    expect(response.ok()).toBe(true);
    const repositories: NotebookRepo[] = (await response.json()).body;
    expect(repositories.length).toBeGreaterThan(0);
    return repositories;
  }
}

export const getNotebookRepoSettingRows = (root: Locator): Locator => root.locator('tbody tr:has(td:nth-child(2))');

const SETTING_DROPDOWN = '.ant-select, .zeppelin-react-select';

export class NotebookRepoItemPage extends BasePage {
  readonly repositoryCard: Locator;
  readonly repositoryName: Locator;
  readonly editButton: Locator;
  readonly saveButton: Locator;
  readonly cancelButton: Locator;
  readonly settingTable: Locator;
  readonly settingHeaders: Locator;
  readonly settingRows: Locator;

  constructor(page: Page, repoName: string) {
    super(page);
    this.repositoryCard = page.locator(`[data-testid="notebook-repo-item"][data-repo-name="${repoName}"]`);
    this.repositoryName = this.repositoryCard.getByText(repoName, { exact: true });
    this.editButton = this.repositoryCard.locator('button:has-text("Edit")');
    this.saveButton = this.repositoryCard.locator('button:has-text("Save")');
    this.cancelButton = this.repositoryCard.locator('button:has-text("Cancel")');
    this.settingTable = this.repositoryCard.getByRole('table');
    this.settingHeaders = this.settingTable.locator('thead th');
    this.settingRows = getNotebookRepoSettingRows(this.repositoryCard);
  }

  settingRow(name: string): Locator {
    return this.settingRows.filter({ has: this.page.getByRole('cell', { name, exact: true }) });
  }

  settingInput(name: string): Locator {
    // A select can contain its own search textbox. It must not satisfy an INPUT setting.
    return this.settingRow(name)
      .filter({ hasNot: this.page.locator(SETTING_DROPDOWN) })
      .getByRole('textbox');
  }

  settingDropdown(name: string): Locator {
    return this.settingRow(name).locator(SETTING_DROPDOWN);
  }

  async clickEdit(): Promise<void> {
    await this.editButton.click({ timeout: 15000 });
    // Wait for the repository card to swap to edit mode before returning. Without this,
    // a follow-up assertion like `expect(editButton).not.toBeVisible()` races
    // against the re-render and intermittently sees the button still present.
    await this.saveButton.waitFor({ state: 'visible', timeout: 10000 });
  }

  async clickSave(): Promise<void> {
    await this.saveButton.click({ timeout: 15000 });
    await this.editButton.waitFor({ state: 'visible', timeout: 10000 });
  }

  async clickCancel(): Promise<void> {
    await this.cancelButton.click({ timeout: 15000 });
    await this.editButton.waitFor({ state: 'visible', timeout: 10000 });
  }

  async fillSettingInput(settingName: string, value: string): Promise<void> {
    const input = this.settingInput(settingName);
    await this.fillAndVerifyInput(input, value);
  }

  async observeSettingValues(settingName: string): Promise<JSHandle<{ stop: () => string[] }>> {
    return this.repositoryCard.evaluateHandle((card, name) => {
      const container = card.closest('.content');
      if (!container) {
        throw new Error('Notebook repository content was not found');
      }
      const repoName = card.getAttribute('data-repo-name');
      const values: string[] = [];
      const record = () => {
        const currentCard = Array.from(container.querySelectorAll('[data-testid="notebook-repo-item"]')).find(
          item => item.getAttribute('data-repo-name') === repoName
        );
        const table = currentCard?.querySelector('table');
        const row = Array.from(table?.rows ?? []).find(item => item.cells[0]?.textContent?.trim() === name);
        const value = row?.cells[1]?.textContent?.trim() ?? '<missing>';
        if (values.at(-1) !== value) {
          values.push(value);
        }
      };
      const observer = new MutationObserver(record);
      observer.observe(container, { childList: true, characterData: true, subtree: true });
      record();
      return {
        stop: () => {
          record();
          observer.disconnect();
          return values;
        }
      };
    }, settingName);
  }

  async getSettingInputValue(settingName: string): Promise<string> {
    const input = this.settingInput(settingName);
    return await input.inputValue();
  }

  async getSettingValue(settingName: string): Promise<string> {
    const row = this.repositoryCard.locator('tbody tr').filter({ hasText: settingName });
    return (await row.locator('td').nth(1).textContent()) || '';
  }

  async getSettingCount(): Promise<number> {
    return await this.settingRows.count();
  }
}
