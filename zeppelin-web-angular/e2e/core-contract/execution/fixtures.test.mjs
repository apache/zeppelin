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

import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';

import { createPlaywrightFixtureAdapter, validateFixture } from '../transport/fixture.mjs';

const fixturePath = name => new URL(`../../fixtures/notebook-execution/${name}.json`, import.meta.url);
const loadFixture = async name => JSON.parse(await readFile(fixturePath(name), 'utf8'));
const envelope = record => JSON.parse(record.websocket.payloadText);
const operations = (fixture, direction) =>
  fixture.records
    .filter(record => record.kind === 'websocket' && (!direction || record.websocket.direction === direction))
    .map(envelope);
const terminalParagraph = fixture =>
  operations(fixture, 'receive')
    .filter(message => message.op === 'PARAGRAPH')
    .findLast(message => ['FINISHED', 'ERROR', 'ABORT'].includes(message.data?.paragraph?.status));
const paragraphTextOutput = paragraph =>
  paragraph?.data?.paragraph?.results?.msg
    ?.filter(message => message.type === 'TEXT')
    .map(message => message.data)
    .join('');

const assertReplays = async fixture => {
  const routeHandlers = [];
  const socketHandlers = [];
  const received = [];
  const adapter = createPlaywrightFixtureAdapter(fixture);
  await adapter.install({
    route: async (_pattern, handler) => routeHandlers.push(handler),
    routeWebSocket: async (_pattern, handler) => socketHandlers.push(handler)
  });
  assert.equal(routeHandlers.length, 1);
  assert.equal(socketHandlers.length, 1);

  const clientHandlers = [];
  socketHandlers[0]({
    onMessage: handler => clientHandlers.push(handler),
    send: payload => received.push(JSON.parse(payload))
  });
  assert.equal(clientHandlers.length, 1);

  let runtimeMessageId = 0;
  for (const record of fixture.records.filter(
    entry => entry.kind === 'websocket' && entry.websocket.direction === 'send'
  )) {
    const message = envelope(record);
    clientHandlers[0](
      JSON.stringify({
        ...message,
        ...(typeof message.msgId === 'string' ? { msgId: `runtime-${++runtimeMessageId}` } : {})
      })
    );
  }
  adapter.assertComplete();
  const contents = messages => messages.map(({ op, data }) => ({ op, data }));
  assert.deepEqual(contents(received), contents(operations(fixture, 'receive')));
};

const appendedOutput = fixture =>
  operations(fixture, 'receive')
    .filter(message => message.op === 'PARAGRAPH_APPEND_OUTPUT')
    .map(message => message.data.data)
    .join('');

/** The run, its cancel and every message about its output must name the paragraph that reached the final status. */
const assertOneExecution = (fixture, finalStatus) => {
  const { id } = terminalParagraph(fixture).data.paragraph;
  const messages = operations(fixture);
  const targeted = messages.filter(({ op }) =>
    /^(RUN_PARAGRAPH|CANCEL_PARAGRAPH|PROGRESS|PARAGRAPH_.*_OUTPUT)$/.test(op)
  );
  assert.equal(targeted.filter(({ op }) => op === 'RUN_PARAGRAPH').length, 1);
  for (const { op, data } of targeted) {
    assert.equal(data.paragraphId ?? data.id, id, `${op} paragraph`);
  }
  const statuses = messages
    .filter(({ op, data }) => op === 'PARAGRAPH' && data.paragraph.id === id)
    .map(({ data }) => data.paragraph.status);
  // The server may send the same status more than once.
  assert.deepEqual(
    statuses.filter((status, index) => status !== statuses[index - 1]),
    ['PENDING', 'RUNNING', finalStatus]
  );
};

test('streaming-enabled execution captures and replays progress, update, append and terminal delivery', async () => {
  const fixture = await loadFixture('streaming-enabled');
  assert.deepEqual(validateFixture(fixture), []);
  assert.equal(fixture.metadata.environment.interpreterExecution, 'sh');
  assert.equal(fixture.metadata.environment.paragraphStatusProgress, 'true');

  const captured = operations(fixture, 'receive').map(message => message.op);
  for (const operation of ['PROGRESS', 'PARAGRAPH_UPDATE_OUTPUT', 'PARAGRAPH_APPEND_OUTPUT']) {
    assert.ok(captured.includes(operation), `missing captured ${operation}`);
  }
  assert.equal(paragraphTextOutput(terminalParagraph(fixture)), 'first\nsecond\n');
  assert.equal(appendedOutput(fixture), 'first\nsecond\n');
  assertOneExecution(fixture, 'FINISHED');
  await assertReplays(fixture);
});

test('all captures record the same Apache master server and exactly the operations they contain', async () => {
  const sources = [];
  for (const name of ['streaming-enabled', 'streaming-disabled', 'cancel']) {
    const { metadata, ...fixture } = await loadFixture(name);
    assert.match(metadata.source.commit, /^[0-9a-f]{40}$/, name);
    assert.ok(metadata.source.commit.startsWith(metadata.source.serverCommit), `${name} server commit`);
    assert.deepEqual(
      [...metadata.coveredOperations].sort(),
      [...new Set(operations(fixture).map(message => message.op))].sort(),
      name
    );
    sources.push(metadata.source);
  }
  assert.equal(sources[0].repository, 'apache/zeppelin');
  assert.deepEqual(sources, [sources[0], sources[0], sources[0]]);
});

test('streaming-disabled execution omits incremental events and retains a terminal paragraph', async () => {
  const fixture = await loadFixture('streaming-disabled');
  assert.deepEqual(validateFixture(fixture), []);
  assert.equal(fixture.metadata.environment.interpreterExecution, 'sh');
  assert.equal(fixture.metadata.environment.paragraphStatusProgress, 'false');

  const received = operations(fixture, 'receive');
  const executionOperations = received.filter(message =>
    ['PROGRESS', 'PARAGRAPH_UPDATE_OUTPUT', 'PARAGRAPH_APPEND_OUTPUT', 'PARAGRAPH'].includes(message.op)
  );
  assert.equal(
    executionOperations.some(message =>
      ['PROGRESS', 'PARAGRAPH_UPDATE_OUTPUT', 'PARAGRAPH_APPEND_OUTPUT'].includes(message.op)
    ),
    false
  );
  assert.equal(paragraphTextOutput(terminalParagraph(fixture)), 'first\nsecond\n');
  assertOneExecution(fixture, 'FINISHED');
  await assertReplays(fixture);
});

test('cancellation replays run and explicit cancel before an ABORT terminal paragraph', async () => {
  const fixture = await loadFixture('cancel');
  assert.deepEqual(validateFixture(fixture), []);
  assert.deepEqual(
    operations(fixture, 'send')
      .map(message => message.op)
      .filter(operation => operation !== 'GET_NOTE'),
    ['RUN_PARAGRAPH', 'CANCEL_PARAGRAPH']
  );
  assert.equal(appendedOutput(fixture), 'started\n');
  assertOneExecution(fixture, 'ABORT');
  // A cancel that never reached the process ends in ABORT too, but with a SUCCESS result.
  assert.equal(terminalParagraph(fixture).data.paragraph.results.code, 'INCOMPLETE');
  const order = operations(fixture).map(message => `${message.op}:${message.data?.paragraph?.status ?? ''}`);
  const cancelAt = order.indexOf('CANCEL_PARAGRAPH:');
  assert.ok(order.indexOf('PARAGRAPH_APPEND_OUTPUT:') < cancelAt, 'cancel must follow the first output');
  assert.ok(cancelAt < order.indexOf('PARAGRAPH:ABORT'), 'cancel must precede the terminal ABORT');
  await assertReplays(fixture);
});
