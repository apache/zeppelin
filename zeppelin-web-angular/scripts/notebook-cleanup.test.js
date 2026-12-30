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

'use strict';

const assert = require('node:assert/strict');
const { once } = require('node:events');
const { createServer } = require('node:http');
const test = require('node:test');
require('ts-node').register({ transpileOnly: true, compilerOptions: { module: 'commonjs', target: 'es2020' } });
const globalTeardown = require('../e2e/global-teardown.ts').default;

for (const mode of ['local', 'standalone CI', 'workflow CI', 'failed deletion']) {
  test(`notebook cleanup: ${mode}`, async t => {
    const env = process.env;
    process.env = { ...env };
    t.after(() => {
      process.env = env;
    });
    delete process.env.CI;
    delete process.env.ZEPPELIN_E2E_TEST_NOTEBOOK_DIR;
    if (mode.endsWith('CI')) process.env.CI = 'true';
    if (mode === 'workflow CI') process.env.ZEPPELIN_E2E_TEST_NOTEBOOK_DIR = 'disposable';

    const notes = new Map([
      ['test', '/E2E_TEST_FOLDER/notebook'],
      ['other', '/notebooks/E2E_TEST_FOLDER/notebook'],
      ['trash', '/~Trash/E2E_TEST_FOLDER/notebook']
    ]);
    let requests = 0;
    const server = createServer((req, res) => {
      requests++;
      if (req.headers.cookie !== 'session=authenticated') return res.writeHead(401).end();
      if (req.method === 'GET' && req.url === '/api/notebook') {
        return res.end(JSON.stringify({ body: Array.from(notes, ([id, path]) => ({ id, path })) }));
      }
      if (req.method === 'DELETE' && mode !== 'failed deletion')
        notes.delete(req.url?.slice('/api/notebook/'.length) ?? '');
      res.writeHead(500).end();
    });
    server.listen(0, '127.0.0.1');
    t.after(() => {
      server.close();
    });
    await once(server, 'listening');
    const address = server.address();
    assert(address && typeof address !== 'string');
    process.env.PLAYWRIGHT_BASE_URL = `http://127.0.0.1:${address.port}`;
    const storageState = {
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
    };
    const config = { projects: [{ use: {} }, { use: { storageState } }] };
    if (mode === 'failed deletion') {
      await assert.rejects(globalTeardown(config), /Failed to delete E2E notebooks: test/);
    } else {
      await globalTeardown(config);
      if (mode === 'workflow CI') assert.equal(requests, 0);
      else assert.deepEqual([...notes.keys()], ['other', 'trash']);
    }
  });
}
