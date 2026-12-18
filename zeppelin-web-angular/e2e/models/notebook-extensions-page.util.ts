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

import { randomUUID } from 'node:crypto';
import { APIRequestContext, expect, Page } from '@playwright/test';
import type { Interpreter } from '../../src/app/interfaces/interpreter';
import { setParagraphText } from '../utils';
import { E2E_TEST_FOLDER } from './base-page';
import { checkpoint } from './notebook-core-read-page.util';

export const createNote = (request: APIRequestContext, ...paragraphTexts: string[]) =>
  createNoteWithInterpreter(request, 'md', ...paragraphTexts);

export const createMarkdownSetting = async (request: APIRequestContext) => {
  const settings = await request.get('/api/interpreter/setting');
  await expect(settings).toBeOK();
  const markdown = ((await settings.json()).body as Interpreter[]).find(setting => setting.name === 'md');
  if (!markdown) throw new Error('The Markdown interpreter setting is required');

  // ZEPPELIN-6715: Deleting a form note must not restart another test's interpreter.
  const created = await request.post('/api/interpreter/setting', {
    data: {
      name: `forms_md_${randomUUID()}`,
      group: markdown.group,
      properties: markdown.properties,
      dependencies: markdown.dependencies,
      option: { ...markdown.option, isExistingProcess: false }
    }
  });
  await expect(created).toBeOK();
  return (await created.json()).body as Interpreter;
};

export const createNoteWithInterpreter = async (
  request: APIRequestContext,
  defaultInterpreterGroup: string,
  ...paragraphTexts: string[]
): Promise<string> => {
  const response = await request.post('/api/notebook', {
    data: {
      notePath: `/${E2E_TEST_FOLDER}/Extensions-${randomUUID()}`,
      defaultInterpreterGroup,
      addingEmptyParagraph: false,
      paragraphs: paragraphTexts.map(text => ({ text }))
    }
  });
  await expect(response).toBeOK();
  return (await response.json()).body as string;
};

export const deleteFixture = async (request: APIRequestContext, noteId: string) => {
  await expect(await request.delete(`/api/notebook/${noteId}`)).toBeOK();
};

export const readNote = async (request: APIRequestContext, noteId: string) => {
  const response = await request.get(`/api/notebook/${noteId}`);
  await expect(response).toBeOK();
  return (await response.json()).body as {
    paragraphs: { id: string }[];
    defaultInterpreterGroup: string;
    noteParams?: Record<string, string>;
    config: { noteFormTitle?: string };
  };
};

export const principalOf = async (page: Page) => {
  const ticket = await page.request.get('/api/security/ticket');
  await expect(ticket).toBeOK();
  const principal: string = (await ticket.json()).body.principal;
  expect(principal).toMatch(/\S/);
  return principal;
};

// Only HTTP calls are stubbed. Each WebSocket operation uses a disposable server note.
export const stubPermissions = async (page: Page, noteId: string, principal: string) => {
  const initial = { owners: [principal], writers: [] as string[], runners: [] as string[], readers: [] as string[] };
  const saves: (typeof initial)[] = [];
  await page.route('**/api/security/userlist/**', async route => {
    await route.fulfill({ json: { status: 'OK', body: { users: ['review-user'], roles: ['review-role'] } } });
  });
  await page.route(`**/api/notebook/${noteId}/permissions`, async route => {
    const req = route.request();
    if (req.method() === 'PUT' || req.method() === 'POST') saves.push(req.postDataJSON());
    await route.fulfill({ json: { status: 'OK', body: saves.at(-1) ?? initial } });
  });
  return saves;
};

export const stubRestart = async (page: Page) => {
  const restarts: { id: string; noteId: string }[] = [];
  await page.route('**/api/interpreter/setting/restart/*', async route => {
    const req = route.request();
    if (req.method() === 'PUT') {
      restarts.push({ id: req.url().split('/').pop()!, noteId: req.postDataJSON().noteId });
    }
    await route.fulfill({ json: { status: 'OK', body: {} } });
  });
  return restarts;
};

export const revisionText = {
  before: '%md original line',
  after: '%md replacement line',
  same: '%md unchanged line',
  removed: '%md removed paragraph',
  added: '%md added paragraph\nsecond line'
};

export const importRevisionNote = async (page: Page) => {
  const { before, same, removed } = revisionText;
  const response = await page.request.post('/api/notebook/import', {
    params: { notePath: `/${E2E_TEST_FOLDER}/RevisionComparator-${randomUUID()}` },
    data: { paragraphs: [before, same, removed].map(text => ({ text })) }
  });
  await expect(response).toBeOK();
  return (await response.json()).body as string;
};

export const seedRevisions = async (page: Page, noteId: string) => {
  const request = page.request;
  const baseline = await checkpoint(request, noteId, 'Baseline code');
  if (baseline === null) return null;
  const { paragraphs } = await readNote(request, noteId);
  expect(paragraphs).toHaveLength(3);
  const [changed, same, removed] = paragraphs;
  await setParagraphText(page, noteId, changed.id, revisionText.after);
  const path = `/api/notebook/${noteId}/paragraph`;
  await expect(await request.delete(`${path}/${removed.id}`)).toBeOK();
  const addition = await request.post(path, { data: { text: revisionText.added } });
  await expect(addition).toBeOK();
  const added: string = (await addition.json()).body;
  const replacement = await checkpoint(request, noteId, 'Replacement code');
  expect(replacement).toEqual(expect.stringMatching(/\S/));
  expect(replacement).not.toBe(baseline);
  // Comparing either revision against Head must produce a different result.
  await setParagraphText(page, noteId, changed.id, '%md current working copy');
  return { changed: changed.id, same: same.id, removed: removed.id, added };
};
