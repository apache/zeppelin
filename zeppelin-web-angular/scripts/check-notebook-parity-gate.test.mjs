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
import test from 'node:test';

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

const run = (renderer, status, passed = [], notImplemented = []) => ({
  annotations: [
    { type: 'notebook-parity-scenario', description: 'NB-PARITY-070' },
    { type: 'notebook-parity-renderer', description: renderer }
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
  const outcomes = evaluateParityGate(registry(), report(run('angular', 'passed', both)), 'angular');

  assert.deepEqual(statuses(outcomes), {
    'NB-PARITY-070-OUTCOME-001': 'passed',
    'NB-PARITY-070-OUTCOME-002': 'passed'
  });
});

test('fails the outcome whose assertion failed, keeping the ones asserted before it', () => {
  const outcomes = evaluateParityGate(
    registry(),
    report(run('angular', 'failed', ['NB-PARITY-070-OUTCOME-001'])),
    'angular'
  );

  assert.deepEqual(statuses(outcomes), {
    'NB-PARITY-070-OUTCOME-001': 'passed',
    'NB-PARITY-070-OUTCOME-002': 'failed'
  });
});

test('fails outcomes the registry marks not-implemented for the renderer, even when the test passed', () => {
  const outcomes = evaluateParityGate(registry('not-implemented'), report(run('react', 'passed')), 'react');

  assert.deepEqual(Object.values(statuses(outcomes)), ['not-implemented', 'not-implemented']);
});

test('fails outcomes the spec reported as not implemented', () => {
  const outcomes = evaluateParityGate(
    registry(),
    report(run('react', 'passed', ['NB-PARITY-070-OUTCOME-001'], ['NB-PARITY-070-OUTCOME-002'])),
    'react'
  );

  assert.deepEqual(statuses(outcomes), {
    'NB-PARITY-070-OUTCOME-001': 'passed',
    'NB-PARITY-070-OUTCOME-002': 'not-implemented'
  });
});

test('fails outcomes of a skipped test', () => {
  const outcomes = evaluateParityGate(registry(), report(run('angular', 'skipped')), 'angular');

  assert.deepEqual(Object.values(statuses(outcomes)), ['skipped', 'skipped']);
});

test('fails outcomes with no test for the renderer, or that a passing test did not assert', () => {
  assert.deepEqual(
    Object.values(statuses(evaluateParityGate(registry(), report(run('angular', 'passed', both)), 'react'))),
    ['missing', 'missing']
  );
  assert.deepEqual(
    statuses(
      evaluateParityGate(registry(), report(run('angular', 'passed', ['NB-PARITY-070-OUTCOME-001'])), 'angular')
    ),
    { 'NB-PARITY-070-OUTCOME-001': 'passed', 'NB-PARITY-070-OUTCOME-002': 'missing' }
  );
});

test('uses the last result of a retried test', () => {
  const retried = run('angular', 'passed', both);
  retried.results.unshift({ status: 'failed', annotations: [] });

  assert.deepEqual(Object.values(statuses(evaluateParityGate(registry(), report(retried), 'angular'))), [
    'passed',
    'passed'
  ]);
});

test('rejects an unknown renderer', () => {
  assert.throws(() => evaluateParityGate(registry(), report(), 'vue'), /Unknown renderer vue/);
});
