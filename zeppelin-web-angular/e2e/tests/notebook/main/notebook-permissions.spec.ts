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
import { LoginTestUtil } from '../../../models/login-page.util';
import { createNote, deleteFixture, principalOf, stubPermissions } from '../../../models/notebook-extensions-page.util';

test.describe('Notebook permissions', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_PERMISSIONS);
  let ui: NotebookExtensionsPage;
  let noteId: string | undefined;
  let principal: string;
  let saves: Awaited<ReturnType<typeof stubPermissions>>;

  test.beforeEach(async ({ page }) => {
    noteId = undefined;
    ui = new NotebookExtensionsPage(page);
    principal = await principalOf(page);
    test.skip(principal === 'anonymous', 'Permission editing needs an authenticated note owner');

    await test.step('Given a disposable note owned by the signed-in user', async () => {
      const id = await createNote(page.request, '%md permissions');
      noteId = id;
      saves = await stubPermissions(page, id, principal);
      await ui.open(id);
      await ui.openPermissions();
      await expect(ui.owners.getByText(principal, { exact: true })).toBeVisible();
    });
  });

  test.afterEach(async ({ page }) => {
    if (noteId) await deleteFixture(page.request, noteId);
  });

  test('shows all permission groups and saves a user and a role', async ({ page }) => {
    const panel = ui.permissions;

    await test.step('Given all four groups, their descriptions and the two actions', async () => {
      await expect(
        panel.getByRole('heading', { name: 'Note Permissions (Only note owners can change)', exact: true })
      ).toBeVisible();
      for (const label of [
        'Owners',
        'Writers',
        'Runners',
        'Readers',
        'Owners can change permissions,read, run and write the note.',
        'Writers can read, run and write the note.',
        'Runners can read and run the note.',
        'Readers can only read the note.'
      ]) {
        await expect(panel.getByText(label, { exact: true })).toBeVisible();
      }
      await expect(panel.getByRole('button', { name: 'Save', exact: true })).toBeVisible();
      await expect(panel.getByRole('button', { name: 'Cancel', exact: true })).toBeVisible();
    });

    await test.step('When adding a second owner and a reader role', async () => {
      await ui.searchPrincipal(ui.owners, 'review');
      await expect(page.getByText('Users :', { exact: true })).toBeVisible();
      await expect(page.getByText('Roles :', { exact: true })).toBeVisible();
      await ui.selectPrincipal('review-user');
      await expect(ui.owners.getByText('review-user', { exact: true })).toBeVisible();
      await ui.searchPrincipal(ui.readers, 'review');
      await ui.selectPrincipal('review-role');
      await expect(ui.readers.getByText('review-role', { exact: true })).toBeVisible();
      await panel.getByRole('button', { name: 'Save', exact: true }).click();
    });

    await test.step('Then the submitted permission lists are confirmed and reloaded', async () => {
      await expect(page.getByText('Permissions Saved Successfully', { exact: true })).toBeVisible();
      await expect(panel).toBeHidden();
      expect(saves).toEqual([
        { owners: [principal, 'review-user'], readers: ['review-role'], writers: [], runners: [] }
      ]);
      await ui.reload();
      await ui.openPermissions();
      await expect(ui.owners.getByText('review-user', { exact: true })).toBeVisible();
      await expect(ui.readers.getByText('review-role', { exact: true })).toBeVisible();
    });
  });

  test('cancelling a draft closes the panel without submitting changes', async () => {
    await test.step('When the owner removes the selection and cancels', async () => {
      await ui.clearOwner();
      await expect(ui.owners.getByText(principal, { exact: true })).toHaveCount(0);
      await ui.permissions.getByRole('button', { name: 'Cancel', exact: true }).click();
    });

    await test.step('Then reopening restores the original owner without a write', async () => {
      await expect(ui.permissions).toBeHidden();
      await ui.openPermissions();
      await expect(ui.owners.getByText(principal, { exact: true })).toBeVisible();
      expect(saves).toHaveLength(0);
    });
  });

  const openEmptyOwnersDialog = () =>
    test.step('When saving an empty owner list the confirmation identifies the current user', async () => {
      await ui.clearOwner();
      await ui.permissions.getByRole('button', { name: 'Save', exact: true }).click();
      const dialog = ui.dialog('Setting Owners Permissions');
      await expect(dialog).toContainText('Please fill the [Owners] field');
      await expect(dialog).toContainText(`Current user : [ ${principal} ]`);
      return dialog;
    });

  test('confirming empty owners saves the current user as owner', async ({ page }) => {
    const dialog = await openEmptyOwnersDialog();

    await test.step('Then OK submits the current user and closes the permissions panel', async () => {
      await dialog.getByRole('button', { name: 'OK', exact: true }).click();
      await expect(page.getByText('Permissions Saved Successfully', { exact: true })).toBeVisible();
      await expect(ui.permissions).toBeHidden();
      expect(saves).toEqual([{ owners: [principal], writers: [], runners: [], readers: [] }]);
    });
  });

  test('cancelling the empty owners confirmation restores the previous owner', async () => {
    test.skip(true, 'ZEPPELIN-6801: Cancel does not refresh the Owners field — re-enable when fixed');

    const dialog = await openEmptyOwnersDialog();

    await test.step('Then Cancel restores the draft and keeps the panel open without saving', async () => {
      await dialog.getByRole('button', { name: 'Cancel', exact: true }).click();
      await expect(dialog).toBeHidden();
      await expect(ui.permissions).toBeVisible();
      await expect(ui.owners.getByText(principal, { exact: true })).toBeVisible();
      expect(saves).toHaveLength(0);
    });
  });
});

test.describe('Anonymous notebook permissions', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_PERMISSIONS);
  test.use({ storageState: { cookies: [], origins: [] } });
  let ui: NotebookExtensionsPage;

  test.beforeEach(async ({ page }) => {
    test.skip(await LoginTestUtil.isShiroEnabled(), 'The anonymous server leg allows opening a note without login');
    ui = new NotebookExtensionsPage(page);
  });

  test('an anonymous viewer sees the authentication requirement on Save', async ({ page }) => {
    const principal = await principalOf(page);
    expect(principal).toBe('anonymous');
    const id = await createNote(page.request, '%md anonymous permissions');
    try {
      await test.step('Given an anonymous context with an open permissions panel', async () => {
        await stubPermissions(page, id, principal);
        await ui.open(id);
        await ui.openPermissions();
      });

      await test.step('When Save is clicked', async () => {
        await ui.permissions.getByRole('button', { name: 'Save', exact: true }).click();
      });

      await test.step('Then a dialog explains the restriction and offers documentation', async () => {
        const dialog = ui.dialog('No permission');
        await expect(dialog).toContainText('Only authenticated user can set the permission.');
        await expect(dialog.getByRole('button', { name: 'Read Doc', exact: true })).toBeVisible();
      });
    } finally {
      await deleteFixture(page.request, id);
    }
  });
});
