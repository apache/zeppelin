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

import { NotebookCoreReadPage, NOTEBOOK_CORE_READ_BRANCHES } from '../../../models/notebook-core-read-page';
import {
  checkpoint,
  deleteNote,
  firstParagraphId,
  importSavedResultsNote,
  renameParagraph
} from '../../../models/notebook-core-read-page.util';
import { parityAnnotations, verifyOutcome, ParityRenderer } from '../../../models/notebook-read-parity';
import {
  addPageAnnotationBeforeEach,
  performLoginIfRequired,
  waitForNotebookLinks,
  waitForZeppelinReady,
  PAGES
} from '../../../utils';

// Every renderer runs the same fixture against the same expected values, recorded in
// e2e/scenarios/notebook-parity.json. scripts/check-notebook-parity-gate.mjs reads the result.
test.describe('Notebook read parity', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_CORE_READ);

  let readPage: NotebookCoreReadPage;
  const notes: string[] = [];

  test.beforeEach(async ({ page }) => {
    readPage = new NotebookCoreReadPage(page);
    await page.goto('/#/');
    await waitForZeppelinReady(page);
    await performLoginIfRequired(page);
    await waitForNotebookLinks(page);
  });

  test.afterEach(async ({ page }) => {
    for (const noteId of notes.splice(0)) {
      await deleteNote(page.request, noteId);
    }
  });

  const importNote = async (request: Parameters<typeof importSavedResultsNote>[0]) => {
    const noteId = await importSavedResultsNote(
      request,
      `ReadParity_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`
    );
    notes.push(noteId);
    return noteId;
  };

  const opener = (query: string, settled: string) => async (noteId: string, revisionId?: string) => {
    await readPage.open(noteId, revisionId, query);
    await expect(readPage.entry).toHaveAttribute('data-renderer', settled);
  };

  for (const { label, query, renderer: settled } of NOTEBOOK_CORE_READ_BRANCHES) {
    const renderer = label.toLowerCase() as ParityRenderer;

    test.describe(`with the ${label} renderer`, () => {
      const open = opener(query, settled);

      test(
        'shows a live note',
        { tag: '@NB-PARITY-070', annotation: parityAnnotations('NB-PARITY-070', renderer) },
        async ({ page }) => {
          const noteId = await importNote(page.request);
          await open(noteId);
          const ids = { noteId };

          await verifyOutcome<string>(renderer, 'NB-PARITY-070-OUTCOME-001', ids, async expected => {
            await expect(readPage.readStatus(expected)).toBeVisible();
          });
          await verifyOutcome<string>(renderer, 'NB-PARITY-070-OUTCOME-002', ids, async expected => {
            await expect(readPage.shows(expected)).toBeVisible();
          });
          await verifyOutcome<string[]>(renderer, 'NB-PARITY-070-OUTCOME-003', ids, async expected => {
            await expect(readPage.paragraphTitles).toHaveText(expected);
          });
        }
      );

      test(
        'renders saved results',
        { tag: '@NB-PARITY-072', annotation: parityAnnotations('NB-PARITY-072', renderer) },
        async ({ page }) => {
          const noteId = await importNote(page.request);
          await open(noteId);
          const ids = { noteId };

          await verifyOutcome<number>(renderer, 'NB-PARITY-072-OUTCOME-001', ids, async expected => {
            await expect(readPage.results).toHaveCount(expected);
            await expect(readPage.results.filter({ visible: true })).toHaveCount(expected);
          });
          await verifyOutcome<string>(renderer, 'NB-PARITY-072-OUTCOME-002', ids, async expected => {
            // The fixture saves <strong>, so markup printed as text does not match.
            await expect(readPage.results.nth(0).locator('strong').getByText(expected, { exact: true })).toBeVisible();
          });
          await verifyOutcome<string>(renderer, 'NB-PARITY-072-OUTCOME-003', ids, async expected => {
            await expect(readPage.results.nth(2).getByText(expected)).toBeVisible();
          });
          await verifyOutcome<string>(renderer, 'NB-PARITY-072-OUTCOME-004', ids, async expected => {
            await expect(readPage.unsupportedResults).toBeVisible();
            await expect(readPage.unsupportedResults).toHaveAttribute('data-result-type', expected);
            await expect(readPage.unsupportedResults).toContainText(expected);
          });
        }
      );

      test(
        'applies saved chart settings',
        { tag: '@NB-PARITY-073', annotation: parityAnnotations('NB-PARITY-073', renderer) },
        async ({ page }) => {
          const noteId = await importNote(page.request);
          await open(noteId);

          await verifyOutcome<{ chart: string | null; table: boolean }>(
            renderer,
            'NB-PARITY-073-OUTCOME-001',
            { noteId },
            async expected => {
              await expect
                .poll(async () => ({
                  chart: await readPage.resultChartGeometry(1),
                  table: (await readPage.resultTable(1).count()) > 0
                }))
                .toEqual(expected);
            }
          );
        }
      );

      test(
        'shows the current user access',
        { tag: '@NB-PARITY-074', annotation: parityAnnotations('NB-PARITY-074', renderer) },
        async ({ page }) => {
          const noteId = await importNote(page.request);
          await open(noteId);

          await verifyOutcome<string>(renderer, 'NB-PARITY-074-OUTCOME-001', { noteId }, async expected => {
            await expect(readPage.permissions).toBeVisible();
            await expect(readPage.permissions).toHaveText(expected);
          });
        }
      );

      test(
        'reports a note that cannot be loaded',
        { tag: '@NB-PARITY-075', annotation: parityAnnotations('NB-PARITY-075', renderer) },
        async () => {
          await open('NO_SUCH_NOTE');
          const ids = { noteId: 'NO_SUCH_NOTE' };

          await verifyOutcome<string>(renderer, 'NB-PARITY-075-OUTCOME-001', ids, async expected => {
            await expect(readPage.readStatus(expected)).toBeVisible();
          });
          await verifyOutcome<string>(renderer, 'NB-PARITY-075-OUTCOME-002', ids, async expected => {
            await expect(readPage.error).toBeVisible();
            await expect(readPage.error).toContainText(expected);
          });
          await verifyOutcome<number>(renderer, 'NB-PARITY-075-OUTCOME-003', ids, async expected => {
            await expect(readPage.permissions).toHaveCount(expected);
          });
        }
      );
    });
  }

  // GitNotebookRepo fails a checkpoint taken while another one is committing (JGit index lock), so the
  // revision tests of the two renderers run one after the other.
  test.describe('revisions', () => {
    test.describe.configure({ mode: 'serial' });

    for (const { label, query, renderer: settled } of NOTEBOOK_CORE_READ_BRANCHES) {
      const renderer = label.toLowerCase() as ParityRenderer;

      test(
        `shows a revision with the ${label} renderer`,
        { tag: '@NB-PARITY-071', annotation: parityAnnotations('NB-PARITY-071', renderer) },
        async ({ page }) => {
          const noteId = await importNote(page.request);
          const revisionId = await checkpoint(page.request, noteId, 'before rename');
          test.skip(revisionId === null, 'The configured notebook storage does not support revisions');
          await renameParagraph(page.request, noteId, await firstParagraphId(page.request, noteId), 'Renamed');
          await opener(query, settled)(noteId, revisionId!);
          const ids = { noteId, revisionId: revisionId! };

          await verifyOutcome<string>(renderer, 'NB-PARITY-071-OUTCOME-001', ids, async expected => {
            // The id comes from the URL, so it is shown even when the revision fails to load.
            await expect(readPage.readStatus('ready')).toBeVisible();
            await expect(readPage.shownRevision(expected)).toBeVisible();
          });
          await verifyOutcome<string>(renderer, 'NB-PARITY-071-OUTCOME-002', ids, async expected => {
            await expect(readPage.paragraphTitles.first()).toHaveText(expected);
          });
        }
      );
    }
  });
});
