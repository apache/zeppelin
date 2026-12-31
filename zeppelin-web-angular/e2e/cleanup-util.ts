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

import { existsSync } from 'fs';
import { request, type APIRequestContext, type PlaywrightTestOptions } from '@playwright/test';
import { BASE_URL, E2E_TEST_FOLDER } from './models/base-page';

interface Notebook {
  id: string;
  path: string;
}

const listNotebooks = async (api: APIRequestContext): Promise<Notebook[]> => {
  const response = await api.get('/api/notebook', { failOnStatusCode: true, maxRedirects: 0 });
  const data = await response.json();
  if (!Array.isArray(data.body)) {
    throw new Error('Invalid notebook list during E2E cleanup');
  }
  return data.body;
};

export const cleanupTestNotebooks = async (storageState?: PlaywrightTestOptions['storageState']) => {
  const api = await request.newContext({ baseURL: process.env.PLAYWRIGHT_BASE_URL || BASE_URL, storageState });
  try {
    const notes = (await listNotebooks(api)).filter(({ path }) => {
      if (!path || path.includes('~Trash')) return false;
      const folder = path.split('/')[1];
      return (
        folder === E2E_TEST_FOLDER || folder?.startsWith('TestFolder_') || folder?.startsWith('TestFolderRenamed_')
      );
    });

    const failed = new Set<string>();
    await Promise.all(
      notes.map(async ({ id }) => {
        const response = await api.delete(`/api/notebook/${id}`, { maxRedirects: 0 });
        if (!response.ok()) failed.add(id);
      })
    );

    // Zeppelin can return 500 after removing a note. Check the result before reporting a failure.
    if (failed.size) {
      const remaining = (await listNotebooks(api)).filter(note => failed.has(note.id));
      if (remaining.length)
        throw new Error(`Failed to delete E2E notebooks: ${remaining.map(note => note.id).join(', ')}`);
    }
  } finally {
    await api.dispose();
  }
};

if (require.main === module) {
  const state = 'playwright/.auth/user.json';
  cleanupTestNotebooks(existsSync(state) ? state : undefined).catch(error => {
    console.error('Cleanup failed:', error);
    process.exitCode = 1;
  });
}
