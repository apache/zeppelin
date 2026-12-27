#!/usr/bin/env node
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

// Fails unless every renderer outcome in the notebook parity registry passed for one renderer.
//
//   PLAYWRIGHT_JSON_OUTPUT_NAME=parity.json npx playwright test notebook-read-parity --reporter=json
//   node scripts/check-notebook-parity-gate.mjs --renderer angular --report parity.json

import { readFileSync, realpathSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { parseArgs } from 'node:util';

import { loadRegistry, registryHash, renderers, webRoot } from './notebook-parity-scenarios.mjs';

const ANNOTATION = {
  scenario: 'notebook-parity-scenario',
  renderer: 'notebook-parity-renderer',
  registry: 'notebook-parity-registry',
  passed: 'notebook-parity-outcome-passed',
  notImplemented: 'notebook-parity-outcome-not-implemented'
};

const collectTests = (suites, tests = []) => {
  for (const suite of suites ?? []) {
    for (const spec of suite.specs ?? []) {
      tests.push(...(spec.tests ?? []));
    }
    collectTests(suite.suites, tests);
  }
  return tests;
};

const annotationValues = (annotations, type) =>
  (annotations ?? []).filter(annotation => annotation.type === type).map(annotation => annotation.description);

/**
 * Returns one entry per required outcome: `passed`, or the reason it fails the gate (`missing`, `stale-registry`,
 * `skipped`, `not-implemented`, `failed`). Every outcome with renderer expectations is required for every renderer.
 * `hash` is the registry hash the report must have been produced with.
 */
export const evaluateParityGate = (registry, report, renderer, hash) => {
  if (!renderers.includes(renderer)) {
    throw new Error(`Unknown renderer ${renderer}; expected one of ${renderers.join(', ')}`);
  }
  if (!hash) {
    throw new Error('Missing registry hash');
  }

  const runs = collectTests(report.suites).flatMap(test => {
    // Static annotations come from the test options. Outcome annotations come only from the last attempt, so an
    // earlier attempt cannot pass an outcome that the last one did not.
    const result = test.results?.at(-1);
    return annotationValues(test.annotations, ANNOTATION.renderer).includes(renderer)
      ? [
          {
            scenarios: new Set(annotationValues(test.annotations, ANNOTATION.scenario)),
            registry: annotationValues(test.annotations, ANNOTATION.registry)[0],
            status: result?.status ?? 'skipped',
            passed: new Set(annotationValues(result?.annotations, ANNOTATION.passed)),
            notImplemented: new Set(annotationValues(result?.annotations, ANNOTATION.notImplemented))
          }
        ]
      : [];
  });

  const outcomes = [];
  for (const scenario of registry.scenarios) {
    const scenarioRuns = runs.filter(run => run.scenarios.has(scenario.id));
    const required = scenario.observableOutcomes.filter(outcome => outcome.renderers?.[renderer] === 'implemented');
    // A run can fail after its last outcome, such as in teardown. No single outcome explains that, so none passes.
    const failedAfterOutcomes = scenarioRuns.some(
      run => run.status !== 'passed' && required.every(outcome => run.passed.has(outcome.id))
    );
    for (const outcome of scenario.observableOutcomes) {
      if (!outcome.renderers) {
        continue;
      }
      const verdict = status => outcomes.push({ id: outcome.id, status });
      if (outcome.renderers[renderer] === 'not-implemented') {
        verdict('not-implemented');
      } else if (scenarioRuns.length === 0) {
        verdict('missing');
      } else if (scenarioRuns.some(run => run.registry !== hash)) {
        // The expected values may have changed since the report was produced.
        verdict('stale-registry');
      } else if (scenarioRuns.every(run => run.status === 'skipped')) {
        verdict('skipped');
      } else if (scenarioRuns.some(run => run.notImplemented.has(outcome.id))) {
        // The spec ran with a registry that still said not-implemented.
        verdict('not-implemented');
      } else if (failedAfterOutcomes) {
        verdict('failed');
      } else if (scenarioRuns.every(run => run.passed.has(outcome.id))) {
        // Recorded only after its assertion passed. The outcome that failed later in the same test fails the gate.
        verdict('passed');
      } else if (scenarioRuns.every(run => run.status === 'passed')) {
        // The test passed without asserting this outcome.
        verdict('missing');
      } else {
        verdict('failed');
      }
    }
  }
  return outcomes;
};

const main = () => {
  const { values } = parseArgs({
    options: { renderer: { type: 'string' }, report: { type: 'string' } }
  });
  if (!values.renderer || !values.report) {
    console.error('Usage: check-notebook-parity-gate.mjs --renderer <angular|react> --report <playwright-json>');
    process.exit(2);
  }
  const report = JSON.parse(readFileSync(values.report, 'utf8'));
  const outcomes = evaluateParityGate(loadRegistry(webRoot), report, values.renderer, registryHash(webRoot));
  const failures = outcomes.filter(outcome => outcome.status !== 'passed');
  for (const outcome of outcomes) {
    console.log(`${outcome.status === 'passed' ? 'ok  ' : 'FAIL'} ${outcome.id} ${outcome.status}`);
  }
  console.log(`${values.renderer}: ${outcomes.length - failures.length}/${outcomes.length} required outcomes passed`);
  if (outcomes.length === 0 || failures.length > 0) {
    process.exit(1);
  }
};

// Resolve symlinks such as /tmp on macOS, or a direct run would be mistaken for an import and exit 0.
if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) {
  main();
}
