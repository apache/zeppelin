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

import { createHash } from 'crypto';
import { readFileSync } from 'fs';
import { join } from 'path';
import { test } from '@playwright/test';

export type ParityRenderer = 'angular' | 'react';

/** Annotation types the notebook parity gate (scripts/check-notebook-parity-gate.mjs) reads from the JSON report. */
export const PARITY_ANNOTATION = {
  scenario: 'notebook-parity-scenario',
  renderer: 'notebook-parity-renderer',
  registry: 'notebook-parity-registry',
  passed: 'notebook-parity-outcome-passed',
  notImplemented: 'notebook-parity-outcome-not-implemented'
} as const;

interface RegistryOutcome {
  id: string;
  expected?: unknown;
  renderers?: Record<ParityRenderer, 'implemented' | 'not-implemented'>;
}

const registryFile = readFileSync(join(__dirname, '..', 'scenarios', 'notebook-parity.json'));
// The gate rejects a report whose hash differs from the registry it checks against.
const registryHash = createHash('sha256').update(registryFile).digest('hex');
const registry: { scenarios: Array<{ observableOutcomes: RegistryOutcome[] }> } = JSON.parse(
  registryFile.toString('utf8')
);
const outcomes = new Map(registry.scenarios.flatMap(scenario => scenario.observableOutcomes).map(o => [o.id, o]));

const substitute = (value: unknown, ids: Record<string, string>): unknown => {
  if (typeof value === 'string') {
    return value.replace(/\$\{(\w+)\}/g, (match, key) => ids[key] ?? match);
  }
  if (Array.isArray(value)) {
    return value.map(item => substitute(item, ids));
  }
  return value;
};

/** Static annotations that tie one test to one registry scenario and one renderer, even when it is skipped. */
export const parityAnnotations = (scenarioId: string, renderer: ParityRenderer) => [
  { type: PARITY_ANNOTATION.scenario, description: scenarioId },
  { type: PARITY_ANNOTATION.renderer, description: renderer },
  { type: PARITY_ANNOTATION.registry, description: registryHash }
];

/**
 * Asserts one recorded outcome with the expected value from the registry. An outcome the registry marks
 * not-implemented for this renderer is recorded as such and not asserted; the gate fails it.
 */
export const verifyOutcome = async <T>(
  renderer: ParityRenderer,
  outcomeId: string,
  ids: Record<string, string>,
  assertion: (expected: T) => Promise<void>
): Promise<void> => {
  const outcome = outcomes.get(outcomeId);
  if (!outcome?.renderers) {
    throw new Error(`${outcomeId} has no renderer expectations in the notebook parity registry`);
  }
  const { annotations } = test.info();
  if (outcome.renderers[renderer] === 'not-implemented') {
    annotations.push({ type: PARITY_ANNOTATION.notImplemented, description: outcomeId });
    return;
  }
  const expected = substitute(outcome.expected, ids) as T;

  await test.step(`${outcomeId} expects ${JSON.stringify(expected)}`, () => assertion(expected));

  annotations.push({ type: PARITY_ANNOTATION.passed, description: outcomeId });
};
