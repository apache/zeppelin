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

import { rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { NOTEBOOK_REPOS_BRANCHES, NotebookReposPage, NotebookRepoItemPage } from '../../../models/notebook-repos-page';
import { NodeListPage } from '../../../models/node-list-page';
import { addPageAnnotationBeforeEach, PAGES, waitForZeppelinReady } from '../../../utils';

// The server's notebook directory. pom.xml points zeppelin.notebook.dir at it for the E2E run.
const notebookDir = process.env.ZEPPELIN_E2E_TEST_NOTEBOOK_DIR;

const randomNoteId = (): string =>
  Array.from({ length: 9 }, () => '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ'[Math.floor(Math.random() * 36)]).join('');

test.describe('Notebook Repository - save reloads the note tree', () => {
  // JUSTIFIED: a save reloads every note file in storage, so the two runs below would load each
  // other's note before their own save if they ran at the same time. playwright.config.js runs this
  // spec in its own project after the browser projects, which also reload from storage.
  test.describe.configure({ mode: 'default' });
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_REPOS);

  // Run on both branches of the ZEPPELIN-6631 flag. The reload is the host's
  // job either way, so a React list that swallows the save would show up here.
  for (const { label, query, mount } of NOTEBOOK_REPOS_BRANCHES) {
    test(`a repository save reloads notebooks and refreshes the shell note tree (${label})`, async ({ context }) => {
      test.skip(!notebookDir, 'Needs ZEPPELIN_E2E_TEST_NOTEBOOK_DIR to add a note behind the server');

      // Two clients on purpose. The header's note tree is destroyed when the
      // dropdown closes and calls listNodes() again on every open, so it cannot
      // tell a broadcast from its own refetch. The home route keeps a tree
      // mounted, which leaves the broadcast as the only thing that can change it.
      const watcher = await context.newPage();
      const actor = await context.newPage();
      const noteName = `NotebookRepoReload_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`;
      const noteId = randomNoteId();
      const noteFile = join(notebookDir ?? '', `${noteName}_${noteId}.zpln`);

      try {
        await watcher.goto('/#/');
        await waitForZeppelinReady(watcher);
        const noteTree = new NodeListPage(watcher);
        await expect(noteTree.nodeListContainer).toBeVisible();

        await actor.goto(`/#/notebook-repos${query}`);
        await waitForZeppelinReady(actor);
        const reposPage = new NotebookReposPage(actor);
        await expect(reposPage.repositoryItems.first()).toBeVisible({ timeout: 20000 });
        // Otherwise a remote that failed to load and fell back to Angular would still pass the "React list" run,
        // against Angular markup.
        await expect(reposPage.reactMountedList).toHaveCount(mount ? 1 : 0);
        // JUSTIFIED: .first() picks the first configured repo; the page requires at least one.
        const repoName = (await reposPage.repositoryItems.first().getAttribute('data-repo-name')) || '';
        const repoItem = new NotebookRepoItemPage(actor, repoName);

        await test.step('Given a note written straight into notebook storage, which the server has not loaded', async () => {
          // Only a reload from storage can surface this note. Note list broadcasts from other tests come
          // from the server's memory, so they cannot show it.
          await writeFile(
            noteFile,
            JSON.stringify({ id: noteId, name: noteName, paragraphs: [], config: {}, info: {} })
          );
          const lookup = await actor.request.get(`/api/notebook/${noteId}`, { failOnStatusCode: false });
          expect(lookup.status(), 'The server does not know the note before the save').toBe(404);
        });

        await test.step('When the repository settings are saved unchanged', async () => {
          await repoItem.clickEdit();
          const saved = actor.waitForResponse(
            response => response.request().method() === 'PUT' && response.url().endsWith('/api/notebook-repositories')
          );
          await repoItem.clickSave();
          expect((await saved).ok(), 'Save notebook repository settings').toBe(true);
        });

        await test.step('Then the note tree of the other client picks the note up', async () => {
          await expect(noteTree.noteLinkByName(noteName)).toHaveCount(1, { timeout: 20000 });
        });
      } finally {
        await actor.request.delete(`/api/notebook/${noteId}`, { failOnStatusCode: false });
        await rm(noteFile, { force: true });
      }
    });
  }
});
