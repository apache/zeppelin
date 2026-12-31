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

import { once } from 'node:events';
import { createServer } from 'node:http';
import type { FullConfig } from '@playwright/test';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import globalTeardown from '../e2e/global-teardown';

const config = {
  projects: [
    { use: {} },
    {
      use: {
        storageState: {
          cookies: [
            {
              name: 'session',
              value: 'authenticated',
              domain: '127.0.0.1',
              path: '/',
              expires: -1,
              httpOnly: true,
              secure: false,
              sameSite: 'Lax'
            }
          ],
          origins: []
        }
      }
    }
  ]
} as FullConfig;

describe('notebook cleanup', () => {
  let notes: Map<string, string>;
  let requests: number;
  let failDeletion: boolean;

  afterEach(() => {
    vi.unstubAllEnvs();
  });

  beforeEach(async () => {
    vi.stubEnv('CI', undefined);
    vi.stubEnv('ZEPPELIN_E2E_TEST_NOTEBOOK_DIR', undefined);
    requests = 0;
    failDeletion = false;
    notes = new Map([
      ['test', '/E2E_TEST_FOLDER/notebook'],
      ['other', '/notebooks/E2E_TEST_FOLDER/notebook'],
      ['trash', '/~Trash/E2E_TEST_FOLDER/notebook']
    ]);
    const server = createServer((req, res) => {
      requests++;
      if (req.headers.cookie !== 'session=authenticated') return res.writeHead(401).end();
      if (req.method === 'GET' && req.url === '/api/notebook') {
        return res.end(JSON.stringify({ body: Array.from(notes, ([id, path]) => ({ id, path })) }));
      }
      if (req.method === 'DELETE' && !failDeletion) {
        notes.delete(req.url?.slice('/api/notebook/'.length) ?? '');
      }
      // Zeppelin can return 500 even when the note was removed.
      res.writeHead(500).end();
    });
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    const address = server.address();
    if (!address || typeof address === 'string') throw new Error('Expected a TCP listener');
    vi.stubEnv('PLAYWRIGHT_BASE_URL', `http://127.0.0.1:${address.port}`);
    return () => {
      server.close();
    };
  });

  it.each([
    ['local', undefined],
    ['standalone CI', 'true']
  ])('deletes only test notes using the saved session in %s', async (_, ci) => {
    vi.stubEnv('CI', ci);
    await globalTeardown(config);
    expect([...notes.keys()]).toEqual(['other', 'trash']);
  });

  it('leaves cleanup to CI when the workflow owns the notebook directory', async () => {
    vi.stubEnv('CI', 'true');
    vi.stubEnv('ZEPPELIN_E2E_TEST_NOTEBOOK_DIR', 'disposable');
    await globalTeardown(config);
    expect(requests).toBe(0);
  });

  it('reports a failed deletion if the notebook still exists', async () => {
    failDeletion = true;
    await expect(globalTeardown(config)).rejects.toThrow('Failed to delete E2E notebooks: test');
  });
});
