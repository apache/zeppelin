/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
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
import { expect, test, type BrowserContext, type Page } from '@playwright/test';
import { E2E_TEST_FOLDER } from '../../../models/base-page';
import { NotebookKeyboardPage } from '../../../models/notebook-keyboard-page';
import { NotebookOfflineRecoveryPage, type ConnectivitySnapshot } from '../../../models/notebook-offline-recovery-page';
import { addPageAnnotation, addPageAnnotationBeforeEach, PAGES, waitForZeppelinReady } from '../../../utils';

const paragraphText = async (page: Page, noteId: string): Promise<string> => {
  const response = await page.request.get(`/api/notebook/${noteId}`);
  if (!response.ok()) throw new Error(`Canonical notebook fetch failed: ${response.status()}`);
  return (await response.json()).body.paragraphs[0].text as string;
};

const attemptsInFirstSecond = (snapshot: ConnectivitySnapshot, transition: 'offlineAt' | 'onlineAt'): number => {
  const started = snapshot[transition];
  if (started === null) throw new Error(`No ${transition} event was observed`);
  return snapshot.attempts.filter(attempt => attempt >= started && attempt < started + 1000).length;
};

test.describe('Notebook offline recovery', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK);
  let view: NotebookOfflineRecoveryPage;

  test.beforeEach(async ({ page }) => {
    view = new NotebookOfflineRecoveryPage(page);
    await view.install();
  });

  for (const { title, peerEdit, leaveBeforeReconnect, closeBeforeRun, moreText, keepRun } of [
    { title: 'keeps an offline draft without replaying its cancelled Run' },
    { title: 'preserves both drafts when a cancelled Run is followed by a peer edit', peerEdit: 'edited by a peer' },
    {
      title: 'recovers a conflicting draft after leaving its notebook offline',
      peerEdit: 'edited by a peer',
      leaveBeforeReconnect: true
    },
    { title: 'saves the draft when the socket closes before Run notices the disconnect', closeBeforeRun: true },
    { title: 'saves later edits after an offline line-number toggle', moreText: 'edited again offline' },
    {
      title: 'does not report a conflict when the retained Run saves the draft',
      peerEdit: 'edited by a peer',
      keepRun: true
    }
  ]) {
    test(title, async ({ page, request }, testInfo) => {
      const text = 'before editing';
      const draft = 'edited offline';
      const createdNotes: string[] = [];
      const createNote = async (name: string, paragraph: string): Promise<string> => {
        const created = await request.post('/api/notebook', {
          data: { notePath: `${E2E_TEST_FOLDER}/${name}`, paragraphs: [{ text: paragraph }] }
        });
        expect(created.ok()).toBe(true);
        const id = (await created.json()).body as string;
        createdNotes.push(id);
        return id;
      };
      const noteName = `CancelledRun_${randomUUID()}`;
      const noteId = await createNote(noteName, text);
      const commands: string[] = [];
      const confirmations = new Set<string>();
      let confirmedText: string | undefined;
      page.on('websocket', socket => {
        if (!new URL(socket.url()).pathname.endsWith('/ws')) return;
        socket.on('framesent', ({ payload }) => {
          const { op, msgId, data } = JSON.parse(payload.toString());
          if (op === 'RUN_PARAGRAPH' || op === 'CANCEL_PARAGRAPH') commands.push(op);
          if (op === 'GET_PARAGRAPH' && data.noteId === noteId && data.textOnly) confirmations.add(msgId);
        });
        socket.on('framereceived', ({ payload }) => {
          const { op, msgId, data } = JSON.parse(payload.toString());
          if (op === 'GET_PARAGRAPH' && confirmations.has(msgId)) confirmedText = data.text;
        });
      });

      try {
        const nextNoteText = 'next notebook';
        const nextNoteId = leaveBeforeReconnect ? await createNote(`${noteName}_next`, nextNoteText) : undefined;
        await page.goto(`/#/notebook/${noteId}`);
        await waitForZeppelinReady(page);
        await expect(view.editorText).toContainText(text);
        if (!closeBeforeRun) {
          await view.setOffline(true);
          await expect(view.reconnecting).toBeVisible();
          await expect.poll(async () => (await view.snapshot()).active).toBe(0);
        }

        await view.replaceText(draft);
        if (moreText !== undefined) {
          const keyboard = new NotebookKeyboardPage(page);
          const initiallyVisible = await keyboard.areLineNumbersVisible(0);
          await keyboard.pressSwitchLineNumber();
          await expect.poll(() => keyboard.areLineNumbersVisible(0)).toBe(!initiallyVisible);
          await view.replaceText(moreText);
          // Blur to save the subsequent edit without running the paragraph.
          await view.paragraph.status.click();
        } else {
          if (closeBeforeRun) await view.closeSocketBeforeRun();
          // Run from the editor without blurring it and triggering a save first.
          await page.keyboard.press('Shift+Enter');
          await expect(view.paragraph.status).toHaveText('PENDING');
          await expect(view.editorText).toContainText(draft);
          if (closeBeforeRun) {
            await expect.poll(async () => (await view.snapshot()).active).toBe(0);
            // Check while the notification is held, not after a retry could hide the indicator again.
            await expect(view.reconnecting).toBeHidden({ timeout: 250 });
          }
          if (!keepRun) {
            await view.paragraph.cancelButton.click();
            await expect(view.paragraph.status).toHaveText('ABORT');
          }
        }

        if (peerEdit !== undefined) {
          const note = await request.get(`/api/notebook/${noteId}`);
          expect(note.ok()).toBe(true);
          const paragraphId = (await note.json()).body.paragraphs[0].id as string;
          const updated = await request.put(`/api/notebook/${noteId}/paragraph/${paragraphId}`, {
            data: { text: peerEdit }
          });
          expect(updated.ok()).toBe(true);
        }

        if (nextNoteId) {
          await page.goto(`/#/notebook/${nextNoteId}`);
          await expect(view.paragraph.paragraphContainers).toHaveCount(0);
        }
        if (closeBeforeRun) {
          await view.releaseSocketClose();
        } else {
          await view.setOffline(false);
        }
        await expect(view.reconnecting).toBeHidden();
        if (!keepRun) await expect(view.paragraph.status).toHaveText('READY');
        const savedText = keepRun ? draft : (peerEdit ?? moreText ?? draft);
        await expect(view.editorText).toContainText(nextNoteId ? nextNoteText : savedText);
        expect(await paragraphText(page, noteId)).toBe(savedText);
        await expect.poll(() => confirmedText).toBe(savedText);
        const dialog = page.getByRole('dialog', { name: 'Offline draft was not saved' });
        if (peerEdit !== undefined && !keepRun) {
          addPageAnnotation(PAGES.WORKSPACE.NOTEBOOK_PARAGRAPH_OFFLINE_DRAFT_CONFLICT, testInfo);
          await expect(dialog).toContainText(noteName);
          const draftField = dialog.getByRole('textbox', { name: 'Offline draft' });
          await expect(draftField).toHaveValue(draft);
          await expect(draftField).toBeFocused();
          await page.keyboard.press('Tab');
          await expect(dialog.getByRole('button', { name: 'Discard draft' })).toBeFocused();
          await page.keyboard.press('Enter');
        }
        await expect(dialog).toBeHidden();
        expect(commands).toEqual(keepRun ? ['RUN_PARAGRAPH'] : []);
      } finally {
        await view.setOffline(false);
        for (const id of createdNotes) {
          const removed = await request.delete(`/api/notebook/${id}`);
          expect(removed.ok()).toBe(true);
        }
      }
    });
  }

  test('keeps newer editor input when an earlier draft confirmation arrives late', async ({ page, request }) => {
    const created = await request.post('/api/notebook', {
      data: {
        notePath: `${E2E_TEST_FOLDER}/DelayedConfirmation_${randomUUID()}`,
        paragraphs: [{ text: 'original text' }]
      }
    });
    expect(created.ok()).toBe(true);
    const noteId = (await created.json()).body as string;
    let release: (() => void) | undefined;

    await page.routeWebSocket(/\/ws(\?|$)/, client => {
      const server = client.connectToServer();
      const confirmationIds = new Set<string>();
      client.onMessage(frame => {
        const { op, msgId, data } = JSON.parse(frame.toString());
        if (op === 'GET_PARAGRAPH' && data.noteId === noteId) confirmationIds.add(msgId);
        server.send(frame);
      });
      server.onMessage(frame => {
        const { msgId, op } = JSON.parse(frame.toString());
        if ((op === 'GET_PARAGRAPH' || op === 'PARAGRAPH') && confirmationIds.delete(msgId)) {
          release = () => client.send(frame.toString());
        } else {
          client.send(frame);
        }
      });
    });

    try {
      await page.goto(`/#/notebook/${noteId}`);
      await waitForZeppelinReady(page);
      await expect(view.editorText).toContainText('original text');
      await view.setOffline(true);
      await expect(view.reconnecting).toBeVisible();
      await view.replaceText('rejected offline draft');
      await view.paragraph.status.click();
      const saved = await request.get(`/api/notebook/${noteId}`);
      expect(saved.ok()).toBe(true);
      const paragraphId = (await saved.json()).body.paragraphs[0].id as string;
      const edited = await request.put(`/api/notebook/${noteId}/paragraph/${paragraphId}`, {
        data: { text: 'saved by a peer' }
      });
      expect(edited.ok()).toBe(true);

      await view.setOffline(false);
      await expect(view.reconnecting).toBeHidden();
      await expect.poll(() => release !== undefined).toBe(true);
      await expect(view.editorText).toContainText('saved by a peer');

      await view.replaceText('saved after reconnect');
      await view.paragraph.status.click();
      await expect.poll(() => paragraphText(page, noteId)).toBe('saved after reconnect');
      await view.replaceText('new unsaved input');
      release!();

      const dialog = page.getByRole('dialog', { name: 'Offline draft was not saved' });
      await expect(dialog.getByRole('textbox', { name: 'Offline draft' })).toHaveValue('rejected offline draft');
      await dialog.getByRole('button', { name: 'Discard draft' }).click();
      await expect(dialog).toBeHidden();
      await expect(view.editorText).toContainText('new unsaved input');
    } finally {
      await view.setOffline(false);
      await request.delete(`/api/notebook/${noteId}`);
    }
  });

  test('replays one Run and one Delete on the original paragraphs after reconnect', async ({ page }) => {
    const marker = randomUUID();
    const text = `%md queued_${marker}`;
    const created = await page.request.post('/api/notebook', {
      data: {
        notePath: `${E2E_TEST_FOLDER}/QueuedCommands_${marker}`,
        paragraphs: [{ text }, { text: '%md remove me' }]
      }
    });
    expect(created.ok()).toBe(true);
    const noteId = (await created.json()).body as string;
    const commands: string[] = [];
    let receivedRecoveryNote = false;
    page.on('websocket', socket => {
      if (!new URL(socket.url()).pathname.endsWith('/ws')) return;
      socket.on('framesent', ({ payload }) => {
        const { op } = JSON.parse(payload.toString());
        if (op === 'RUN_PARAGRAPH' || op === 'PARAGRAPH_REMOVE') commands.push(op);
      });
      socket.on('framereceived', ({ payload }) => {
        if (!commands.length) return;
        const { op, data } = JSON.parse(payload.toString());
        if (op === 'NOTE' && data?.note?.id === noteId) receivedRecoveryNote = true;
      });
    });

    try {
      const paragraph = view.paragraph;

      await test.step('Given two paragraphs and a closed offline socket', async () => {
        await page.goto(`/#/notebook/${noteId}`);
        await waitForZeppelinReady(page);
        await expect(view.editorText).toContainText(text);
        await expect(paragraph.paragraphContainers).toHaveCount(2);
        await view.setOffline(true);
        await expect(view.reconnecting).toBeVisible();
        await expect.poll(async () => (await view.snapshot()).active).toBe(0);
      });

      const offline = await view.snapshot();

      await test.step('When the user runs the first paragraph and confirms removal of the second', async () => {
        await paragraph.runParagraph();
        await expect(paragraph.status).toHaveText('PENDING');
        // JUSTIFIED: the second paragraph is the deletion target in this two-paragraph note.
        await paragraph.openSettingsDropdown(paragraph.settingsDropdowns.last());
        await paragraph.settingsMenuItem('Remove').click();
        await paragraph.confirmButton.click();
        await expect(paragraph.confirmButton).toBeHidden();
        expect(commands).toEqual([]);
        await view.setOffline(false);
      });

      await test.step('Then the original document shows the result and the server retains only the executed paragraph', async () => {
        // A stale NOTE arriving after FINISHED used to put the paragraph back in PENDING.
        await expect.poll(() => receivedRecoveryNote).toBe(true);
        await expect(paragraph.status).toHaveText('FINISHED', { timeout: 60000 });
        await expect(paragraph.resultDisplay).toContainText(marker);
        await expect(paragraph.paragraphContainers).toHaveCount(1);
        const response = await page.request.get(`/api/notebook/${noteId}`);
        expect(response.ok()).toBe(true);
        expect((await response.json()).body.paragraphs).toMatchObject([{ text, status: 'FINISHED' }]);
        expect(commands).toEqual(['RUN_PARAGRAPH', 'PARAGRAPH_REMOVE']);
        const recovered = await view.snapshot();
        expect(recovered.documentId).toBe(offline.documentId);
        expect(recovered.attempts).toHaveLength(offline.attempts.length + 1);
        expect(recovered).toMatchObject({ open: 1, maxActive: 1 });
      });
    } finally {
      await view.setOffline(false);
      const removed = await page.request.delete(`/api/notebook/${noteId}`);
      expect(removed.ok()).toBe(true);
    }
  });

  test('pauses offline retries and recovers missed and live peer edits without reloading', async ({
    page,
    context,
    browser,
    baseURL
  }, testInfo) => {
    const marker = randomUUID();
    const initialText = `%md initial_${marker}`;
    const missedText = `%md missed_${marker}`;
    const liveText = `%md live_${marker}`;
    const created = await page.request.post('/api/notebook', {
      data: {
        notePath: `${E2E_TEST_FOLDER}/OfflineRecovery_${marker}`,
        paragraphs: [{ text: initialText }]
      }
    });
    expect(created.ok()).toBe(true);
    const noteId = (await created.json()).body as string;
    let peerContext: BrowserContext | undefined;
    const observations: Record<string, ConnectivitySnapshot> = {};

    try {
      // Both viewers inherit the suite's principal; this also works with anonymous storageState.
      peerContext = await browser.newContext({ baseURL, storageState: await context.storageState() });
      const peerPage = await peerContext.newPage();
      const peer = new NotebookOfflineRecoveryPage(peerPage);
      await peer.install();

      await test.step('Given two real notebook viewers share an isolated note', async () => {
        await Promise.all([page.goto(`/#/notebook/${noteId}`), peerPage.goto(`/#/notebook/${noteId}`)]);
        await Promise.all([waitForZeppelinReady(page), waitForZeppelinReady(peerPage)]);
        await expect(view.editorText).toContainText(initialText);
        await expect(peer.editorText).toContainText(initialText);
        observations.initial = await view.snapshot();
        expect(observations.initial).toMatchObject({
          online: true,
          open: 1,
          active: 1,
          maxOpen: 1,
          maxActive: 1,
          socketStates: [1]
        });
        expect(observations.initial.attempts).toHaveLength(1);
        await expect.poll(async () => (await peer.snapshot()).open).toBe(1);
        expect((await peer.snapshot()).documentId).not.toBe(observations.initial.documentId);
      });

      await test.step('When the browser context goes offline, the socket closes without a retry storm', async () => {
        await view.setOffline(true);
        await expect.poll(async () => (await view.snapshot()).online).toBe(false);
        await expect.poll(async () => (await view.snapshot()).offlineAt).not.toBeNull();
        await expect(view.reconnecting).toBeVisible();
        observations.firstSecond = await view.observe('offlineAt', 1000);
        expect(attemptsInFirstSecond(observations.firstSecond, 'offlineAt')).toBeLessThanOrEqual(1);
        expect(observations.firstSecond.documentId).toBe(observations.initial.documentId);
        await expect.poll(async () => (await view.snapshot()).active, { timeout: 15000 }).toBe(0);
      });

      await test.step('And the peer persists a change while the first viewer remains paused offline', async () => {
        await peer.replaceText(missedText);
        await expect(peer.editorText).toContainText(missedText);
        await expect.poll(() => paragraphText(peerPage, noteId), { timeout: 15000 }).toBe(missedText);
        observations.paused = await view.observe('offlineAt', 3500);
        expect(observations.paused).toMatchObject({ online: false, open: 0, active: 0, maxOpen: 1, maxActive: 1 });
        expect(observations.paused.attempts).toHaveLength(observations.firstSecond.attempts.length);
        expect(observations.paused.documentId).toBe(observations.initial.documentId);
        expect(observations.paused.socketStates.every(state => state === 3)).toBe(true);
        await expect(view.editorText).toContainText(initialText);
        await expect(view.editorText).not.toContainText(missedText);
      });

      await test.step('Then going online rehydrates the missed change in the same document with one socket', async () => {
        await view.setOffline(false);
        await expect.poll(async () => (await view.snapshot()).onlineAt).not.toBeNull();
        await expect(view.editorText).toContainText(missedText, { timeout: 30000 });
        await expect(view.reconnecting).toBeHidden();
        observations.recovered = await view.observe('onlineAt', 1000);
        expect(attemptsInFirstSecond(observations.recovered, 'onlineAt')).toBeLessThanOrEqual(1);
        expect(observations.recovered.attempts).toHaveLength(observations.paused.attempts.length + 1);
        expect(observations.recovered).toMatchObject({ online: true, open: 1, active: 1, maxOpen: 1, maxActive: 1 });
        expect(observations.recovered.documentId).toBe(observations.initial.documentId);
        expect(observations.recovered.socketStates).toEqual([...observations.paused.socketStates, 1]);
        await expect(page).toHaveURL(new RegExp(`/#/notebook/${noteId}$`));
      });

      await test.step('And a subsequent peer edit arrives live without another reconnect or reload', async () => {
        await peer.replaceText(liveText);
        await expect(peer.editorText).toContainText(liveText);
        await expect(view.editorText).toContainText(liveText, { timeout: 30000 });
        observations.live = await view.snapshot();
        expect(observations.live.documentId).toBe(observations.initial.documentId);
        expect(observations.live.attempts).toHaveLength(observations.recovered.attempts.length);
        expect(observations.live).toMatchObject({ online: true, open: 1, active: 1, maxOpen: 1, maxActive: 1 });
        expect(await peer.snapshot()).toMatchObject({ online: true, open: 1, active: 1, maxOpen: 1, maxActive: 1 });
      });
    } finally {
      try {
        await testInfo.attach('native-websocket-lifecycle', {
          body: JSON.stringify(observations, null, 2),
          contentType: 'application/json'
        });
      } finally {
        try {
          const removed = await page.request.delete(`/api/notebook/${noteId}`);
          expect(removed.ok()).toBe(true);
        } finally {
          await Promise.all([context.setOffline(false), peerContext?.close()]);
        }
      }
    }
  });
});
