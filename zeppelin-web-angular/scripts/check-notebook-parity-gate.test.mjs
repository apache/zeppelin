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

import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

import { evaluateParityGate } from './check-notebook-parity-gate.mjs';

const registry = (react = 'implemented') => ({
  scenarios: [
    {
      id: 'NB-PARITY-070',
      observableOutcomes: [
        {
          id: 'NB-PARITY-070-OUTCOME-001',
          expected: 'ready',
          renderers: { angular: 'implemented', react }
        },
        {
          id: 'NB-PARITY-070-OUTCOME-002',
          expected: '${noteId}',
          renderers: { angular: 'implemented', react }
        }
      ]
    },
    {
      id: 'NB-PARITY-001',
      observableOutcomes: [{ id: 'NB-PARITY-001-OUTCOME-001' }]
    }
  ]
});

const HASH = 'registry-hash';

const run = (renderer, status, passed = [], notImplemented = [], hash = HASH) => ({
  annotations: [
    { type: 'notebook-parity-scenario', description: 'NB-PARITY-070' },
    { type: 'notebook-parity-renderer', description: renderer },
    { type: 'notebook-parity-registry', description: hash }
  ],
  results: [
    {
      status,
      annotations: [
        ...passed.map(description => ({ type: 'notebook-parity-outcome-passed', description })),
        ...notImplemented.map(description => ({ type: 'notebook-parity-outcome-not-implemented', description }))
      ]
    }
  ]
});

const report = (...tests) => ({ suites: [{ specs: [], suites: [{ specs: [{ tests }] }] }] });

const statuses = outcomes => Object.fromEntries(outcomes.map(outcome => [outcome.id, outcome.status]));

const both = ['NB-PARITY-070-OUTCOME-001', 'NB-PARITY-070-OUTCOME-002'];

test('passes when every required outcome passed for the renderer', () => {
  const outcomes = evaluateParityGate(registry(), report(run('angular', 'passed', both)), 'angular', HASH);

  assert.deepEqual(statuses(outcomes), {
    'NB-PARITY-070-OUTCOME-001': 'passed',
    'NB-PARITY-070-OUTCOME-002': 'passed'
  });
});

test('fails the outcome whose assertion failed, keeping the ones asserted before it', () => {
  const outcomes = evaluateParityGate(
    registry(),
    report(run('angular', 'failed', ['NB-PARITY-070-OUTCOME-001'])),
    'angular',
    HASH
  );

  assert.deepEqual(statuses(outcomes), {
    'NB-PARITY-070-OUTCOME-001': 'passed',
    'NB-PARITY-070-OUTCOME-002': 'failed'
  });
});

test('fails every outcome when a test did not pass although it recorded all of them', () => {
  for (const status of ['failed', 'timedOut', 'interrupted', 'skipped']) {
    const tests = [run('angular', 'passed', both), run('angular', status, both)];

    assert.deepEqual(
      Object.values(statuses(evaluateParityGate(registry(), report(...tests), 'angular', HASH))),
      ['failed', 'failed'],
      status
    );
  }
});

test('fails outcomes the registry marks not-implemented for the renderer, even when the test passed', () => {
  const outcomes = evaluateParityGate(registry('not-implemented'), report(run('react', 'passed')), 'react', HASH);

  assert.deepEqual(Object.values(statuses(outcomes)), ['not-implemented', 'not-implemented']);
});

test('fails outcomes the spec reported as not implemented', () => {
  const outcomes = evaluateParityGate(
    registry(),
    report(run('react', 'passed', ['NB-PARITY-070-OUTCOME-001'], ['NB-PARITY-070-OUTCOME-002'])),
    'react',
    HASH
  );

  assert.deepEqual(statuses(outcomes), {
    'NB-PARITY-070-OUTCOME-001': 'passed',
    'NB-PARITY-070-OUTCOME-002': 'not-implemented'
  });
});

test('fails outcomes of a skipped test', () => {
  const outcomes = evaluateParityGate(registry(), report(run('angular', 'skipped')), 'angular', HASH);

  assert.deepEqual(Object.values(statuses(outcomes)), ['skipped', 'skipped']);
});

test('fails outcomes with no test for the renderer, or that a passing test did not assert', () => {
  assert.deepEqual(
    Object.values(statuses(evaluateParityGate(registry(), report(run('angular', 'passed', both)), 'react', HASH))),
    ['missing', 'missing']
  );
  assert.deepEqual(
    statuses(
      evaluateParityGate(registry(), report(run('angular', 'passed', ['NB-PARITY-070-OUTCOME-001'])), 'angular', HASH)
    ),
    { 'NB-PARITY-070-OUTCOME-001': 'passed', 'NB-PARITY-070-OUTCOME-002': 'missing' }
  );
});

test('uses the last result of a retried test', () => {
  const retried = run('angular', 'passed', both);
  retried.results.unshift({ status: 'failed', annotations: [] });

  assert.deepEqual(Object.values(statuses(evaluateParityGate(registry(), report(retried), 'angular', HASH))), [
    'passed',
    'passed'
  ]);
});

test('ignores outcomes an earlier attempt passed when the last attempt recorded none', () => {
  // An earlier attempt asserted both outcomes before failing; the last attempt crashed before asserting any.
  const retried = run('angular', 'failed');
  const passedEarlier = both.map(description => ({ type: 'notebook-parity-outcome-passed', description }));
  retried.results.unshift({ status: 'failed', annotations: passedEarlier });
  // Playwright does not refresh the test-level annotations when a worker crashes, so they keep the earlier ones.
  retried.annotations.push(...passedEarlier);

  assert.deepEqual(Object.values(statuses(evaluateParityGate(registry(), report(retried), 'angular', HASH))), [
    'failed',
    'failed'
  ]);
});

test('fails outcomes of a report produced with a different registry', () => {
  for (const hash of ['another-hash', undefined]) {
    const stale = run('angular', 'passed', both, [], hash);
    if (hash === undefined) {
      stale.annotations = stale.annotations.filter(annotation => annotation.type !== 'notebook-parity-registry');
    }

    assert.deepEqual(Object.values(statuses(evaluateParityGate(registry(), report(stale), 'angular', HASH))), [
      'stale-registry',
      'stale-registry'
    ]);
  }
});

test('fails when run through a symlinked path', () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'parity-gate-'));
  try {
    const script = path.join(dir, 'gate.mjs');
    symlinkSync(fileURLToPath(new URL('./check-notebook-parity-gate.mjs', import.meta.url)), script);
    const emptyReport = path.join(dir, 'report.json');
    writeFileSync(emptyReport, JSON.stringify({ suites: [] }));

    const { status, stdout } = spawnSync(process.execPath, [script, '--renderer', 'angular', '--report', emptyReport], {
      encoding: 'utf8'
    });

    assert.equal(status, 1);
    assert.match(stdout, /required outcomes passed/);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('requires the registry hash', () => {
  assert.throws(
    () => evaluateParityGate(registry(), report(run('angular', 'passed', both)), 'angular'),
    /Missing registry hash/
  );
});

test('rejects an unknown renderer', () => {
  assert.throws(() => evaluateParityGate(registry(), report(), 'vue', HASH), /Unknown renderer vue/);
});
