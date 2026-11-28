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

import { expect, it, vi } from 'vitest';
import { captureAnchor, refreshAnchorFallbacks, resolveReadingAnchor } from './conversationPassage';

const transcript = (text: string, blockTop: number) => {
  const viewport = document.createElement('div');
  viewport.innerHTML = '<div><div data-message-key="answer"><div data-assistant-content><p></p></div></div></div>';
  const stack = viewport.firstElementChild as HTMLElement;
  const row = stack.firstElementChild as HTMLElement;
  const block = row.querySelector('p')!;
  block.textContent = text;
  Object.defineProperty(viewport, 'clientHeight', { value: 100 });
  viewport.getBoundingClientRect = () => new DOMRect(0, 100, 300, 100);
  row.getBoundingClientRect = () => new DOMRect(0, 70, 300, 180);
  block.getBoundingClientRect = () => new DOMRect(0, blockTop, 300, 120);
  return { viewport, stack, row, block };
};

it('restores a surviving character after a reference changes and the same paragraph grows', () => {
  const before = 'See [Q][ref] in the monthly revenue report for this quarter.';
  const after = 'See Q in the monthly revenue report for this quarter. Next, compare suppliers.';
  const { viewport, stack, row, block } = transcript(before, 80);
  const segments = new Map();
  const createRange = document.createRange.bind(document);
  let lineStart = before.indexOf('monthly');
  const ranges = vi.spyOn(document, 'createRange').mockImplementation(() => {
    const range = createRange();
    return Object.assign(range, {
      getBoundingClientRect: () => new DOMRect(0, range.startOffset < lineStart ? 80 : 105, 10, 10)
    });
  });

  try {
    const saved = captureAnchor(viewport, stack, segments)!;
    block.textContent = after;
    lineStart = after.indexOf('monthly') + 1;
    const restored = resolveReadingAnchor(viewport, stack, saved, row, segments)!;

    // The saved character moved to the earlier line, so bring that line back to its previous offset.
    expect(restored.drift).toBe(-25);
    expect(saved.block?.text).toBe(before);
    expect(restored.anchor.block?.text).toBe(after);
  } finally {
    ranges.mockRestore();
  }
});

it('preserves the row offset rather than adopting unrelated text at the saved block index', () => {
  const { viewport, stack, row, block } = transcript('Revenue increased across the western region.', 120);
  const segments = new Map();
  const saved = captureAnchor(viewport, stack, segments)!;
  block.textContent = 'Currency conversion uses the daily rate.';
  block.getBoundingClientRect = () => new DOMRect(0, 170, 300, 120);

  const restored = resolveReadingAnchor(viewport, stack, saved, row, segments)!;

  expect(restored.drift).toBe(0);
  expect(restored.anchor).toBe(saved);
});

it('keeps an extended short heading anchored after the content above it reflows', () => {
  const { viewport, stack, row, block } = transcript('', 120);
  const heading = document.createElement('h2');
  heading.textContent = 'Sales';
  heading.getBoundingClientRect = () => new DOMRect(0, 120, 300, 20);
  block.replaceWith(heading);
  const segments = new Map();
  const saved = captureAnchor(viewport, stack, segments)!;
  heading.textContent = 'Sales by region';
  heading.getBoundingClientRect = () => new DOMRect(0, 180, 300, 20);

  const restored = resolveReadingAnchor(viewport, stack, saved, row, segments);
  expect(restored?.drift).toBe(60);
});

it('falls back to the row position measured after a split answer was restored', () => {
  const { viewport, stack, row, block } = transcript('Revenue increased across the western region.', 120);
  const segments = new Map([['answer', [{ id: 'latest' }]]]);
  const saved = captureAnchor(viewport, stack, segments)!;
  block.before(Object.assign(document.createElement('p'), { textContent: 'An older portion of the answer.' }));
  segments.set('answer', [{ id: 'earlier' }, { id: 'latest' }]);
  block.getBoundingClientRect = () => new DOMRect(0, 180, 300, 120);
  const restored = resolveReadingAnchor(viewport, stack, saved, row, segments)!;
  expect(restored.drift).toBe(60);

  row.getBoundingClientRect = () => new DOMRect(0, 10, 300, 240);
  const refreshed = refreshAnchorFallbacks(viewport, row, restored.anchor);
  block.remove();
  expect(resolveReadingAnchor(viewport, stack, refreshed, row, segments)?.drift).toBe(0);
});
