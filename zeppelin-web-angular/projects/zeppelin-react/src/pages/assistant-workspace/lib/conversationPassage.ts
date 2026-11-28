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

export type ConversationRowSegments = ReadonlyMap<string, readonly { id: string }[]>;

interface RowOffset {
  key: string;
  offset: number;
}

type BlockPoint = { kind: 'block-start'; offset: number } | { kind: 'character'; character: number; offset: number };

interface BlockAnchor {
  text: string;
  ordinal: number;
  blockCount: number;
  tag: string;
  firstSegment?: string;
  point: BlockPoint;
}

export interface ReadingAnchor {
  row: RowOffset;
  block?: BlockAnchor;
  neighbors: RowOffset[];
}

export interface PassageRange {
  start: number;
  end: number;
}

interface PassagePart extends PassageRange {
  node: Text | HTMLElement;
}

export interface RenderedPassage {
  text: string;
  parts: PassagePart[];
}

const blockSelector =
  '[data-assistant-question], [data-assistant-content] :is(p, pre, table, li, h1, h2, h3, h4, h5, h6, blockquote)';

const passageText = (root: HTMLElement, parts?: PassagePart[]) => {
  let text = '';

  const append = (node: PassagePart['node'], value: string) => {
    const start = text.length;
    text += value;
    parts?.push({ node, start, end: text.length });
  };
  const read = (parent: HTMLElement) => {
    for (let node = parent.firstChild; node; node = node.nextSibling) {
      if (node instanceof Text) {
        if (node.data.trim()) append(node, node.data);
      } else if (node instanceof HTMLElement) {
        const image = node.dataset.assistantImage;
        if (image !== undefined) append(node, `\uFFFC${image}\uFFFC`);
        else if (node instanceof HTMLImageElement) append(node, `\uFFFC${node.src}:${node.alt}\uFFFC`);
        else if (node instanceof HTMLInputElement) append(node, node.checked ? '\u2611' : '\u2610');
        else if (node.tagName === 'HR') append(node, '\uFFFC');
        else if (!node.matches('[data-footnotes] > h2')) {
          // Keep identical prose and footnote text from matching across the section boundary.
          if (node.hasAttribute('data-footnotes')) text += '\u0000';
          read(node);
        }
      }
    }
  };
  read(root);
  return text;
};

export const readPassage = (root: HTMLElement): RenderedPassage => {
  const parts: PassagePart[] = [];
  const text = passageText(root, parts);
  return { text, parts };
};

const characterBounds = (range: Range, node: Text, index: number) => {
  range.setStart(node, index);
  range.setEnd(node, index + 1);
  return range.getBoundingClientRect();
};

const firstVisibleCharacter = (passage: RenderedPassage, top: number) => {
  const range = document.createRange();
  for (const { node, start } of passage.parts) {
    if (!(node instanceof Text)) {
      const bounds = node.getBoundingClientRect();
      if (bounds.bottom > top) return { character: start, offset: bounds.top - top };
      continue;
    }
    if (characterBounds(range, node, node.length - 1).bottom <= top) continue;
    // Characters in this text node move down by line. Find the line crossing the viewport top.
    let first = 0;
    let last = node.length - 1;
    while (first < last) {
      const middle = (first + last) >>> 1;
      if (characterBounds(range, node, middle).bottom > top) last = middle;
      else first = middle + 1;
    }
    return { character: start + first, offset: characterBounds(range, node, first).top - top };
  }
  return undefined;
};

const characterTop = (passage: RenderedPassage, character: number) => {
  const part = passage.parts.find(({ start, end }) => start <= character && character < end);
  if (!part) return undefined;
  const { node, start } = part;
  return node instanceof Text
    ? characterBounds(document.createRange(), node, character - start).top
    : node.getBoundingClientRect().top;
};

export const extendsBelow = (passage: RenderedPassage, unread: PassageRange, bottom: number) => {
  const range = document.createRange();
  for (let index = passage.parts.length - 1; index >= 0; index--) {
    const { node, start, end } = passage.parts[index];
    if (start >= unread.end) continue;
    if (end <= unread.start) break;
    if (!(node instanceof Text)) {
      if (node.getBoundingClientRect().bottom > bottom) return true;
      continue;
    }
    range.setStart(node, Math.max(0, unread.start - start));
    range.setEnd(node, Math.min(end, unread.end) - start);
    if (range.getBoundingClientRect().bottom > bottom) return true;
  }
  return false;
};

export const getMessageRow = (stack: HTMLElement, key: string) => {
  const rows = stack.children;
  for (let index = rows.length - 1; index >= 0; index--) {
    const row = rows.item(index);
    if (row instanceof HTMLElement && row.dataset.messageKey === key) return row;
  }
  return undefined;
};

export const wasPrepended = (rows: ConversationRowSegments, key: string, firstSegment?: string) =>
  firstSegment !== undefined && (rows.get(key)?.findIndex(segment => segment.id === firstSegment) ?? -1) > 0;

const rowOffsets = (row: HTMLElement, key: string, top: number, rowTop: number) => {
  const neighbors: RowOffset[] = [];
  for (const neighbor of [row.nextElementSibling, row.previousElementSibling]) {
    if (neighbor instanceof HTMLElement && neighbor.dataset.messageKey !== undefined) {
      neighbors.push({ key: neighbor.dataset.messageKey, offset: neighbor.getBoundingClientRect().top - top });
    }
  }
  return { row: { key, offset: rowTop - top }, neighbors };
};

export const refreshAnchorFallbacks = (
  viewport: HTMLElement,
  row: HTMLElement,
  anchor: ReadingAnchor
): ReadingAnchor => ({
  ...anchor,
  ...rowOffsets(row, anchor.row.key, viewport.getBoundingClientRect().top, row.getBoundingClientRect().top)
});

export const captureAnchor = (
  viewport: HTMLElement,
  stack: HTMLElement,
  rows: ConversationRowSegments
): ReadingAnchor | undefined => {
  const top = viewport.getBoundingClientRect().top;
  const bottom = top + viewport.clientHeight;

  for (let row = stack.firstElementChild; row; row = row.nextElementSibling) {
    if (!(row instanceof HTMLElement) || row.dataset.messageKey === undefined) continue;
    const bounds = row.getBoundingClientRect();
    if (bounds.bottom <= top || bounds.top >= bottom) continue;

    const key = row.dataset.messageKey;
    const anchor: ReadingAnchor = rowOffsets(row, key, top, bounds.top);
    const blocks = row.querySelectorAll<HTMLElement>(blockSelector);
    for (let index = 0; index < blocks.length; index++) {
      const block = blocks[index];
      const rect = block.getBoundingClientRect();
      if (rect.bottom <= top || rect.top >= bottom) continue;

      const parts: PassagePart[] | undefined = rect.top < top ? [] : undefined;
      const text = passageText(block, parts);
      const point = parts && firstVisibleCharacter({ text, parts }, top);
      anchor.block = {
        text,
        ordinal: index,
        blockCount: blocks.length,
        tag: block.tagName,
        firstSegment: rows.get(key)?.[0]?.id,
        point: point
          ? { kind: 'character', character: point.character, offset: point.offset }
          : { kind: 'block-start', offset: rect.top - top }
      };
      break;
    }
    return anchor;
  }
  return undefined;
};

const PASSAGE_CONTEXT_LENGTH = 24;
const MIN_PASSAGE_CONTEXT = 8;

const remapCharacter = (before: string, after: string, character: number): number | undefined => {
  if (after.startsWith(before)) return character;

  let prefix = 0;
  const sharedLength = Math.min(before.length, after.length);
  while (prefix < sharedLength && before[prefix] === after[prefix]) prefix++;
  if (prefix >= MIN_PASSAGE_CONTEXT && character < prefix) return character;

  let suffix = 0;
  while (suffix < sharedLength - prefix && before[before.length - 1 - suffix] === after[after.length - 1 - suffix]) {
    suffix++;
  }
  if (suffix >= MIN_PASSAGE_CONTEXT && character >= before.length - suffix) {
    return character + after.length - before.length;
  }
  // A reparse and an append can occur together. Look for surviving text around
  // the saved character rather than treating the whole middle as replaced.
  const contextSize = Math.min(PASSAGE_CONTEXT_LENGTH, before.length);
  if (contextSize < MIN_PASSAGE_CONTEXT) return undefined;
  const starts = [
    Math.max(0, Math.min(character - Math.floor(contextSize / 2), before.length - contextSize)),
    Math.max(0, character - contextSize + 1),
    Math.min(character, before.length - contextSize)
  ];
  let mapped: number | undefined;
  for (const start of starts) {
    const context = before.slice(start, start + contextSize);
    if (!context.trim()) continue;
    const at = after.indexOf(context);
    if (at < 0 || after.indexOf(context, at + 1) >= 0) continue;
    const candidate = at + character - start;
    if (mapped !== undefined && mapped !== candidate) return undefined;
    mapped = candidate;
  }
  return mapped;
};

const locateBlock = (row: HTMLElement, block: BlockAnchor, prepended: boolean) => {
  const blocks = row.querySelectorAll<HTMLElement>(blockSelector);
  const blockCount = blocks.length;
  // Prefer the shifted ordinal to distinguish repeated paragraphs after a prepend.
  const ordinal = block.ordinal + (prepended ? blockCount - block.blockCount : 0);
  const candidate = blocks[ordinal];
  const candidateText = candidate && passageText(candidate);
  const sameStructure = !prepended && blockCount === block.blockCount && candidate?.tagName === block.tag;
  const { point, text } = block;

  if (
    candidate &&
    candidateText &&
    (candidateText === text ||
      (text && (sameStructure || text.length >= MIN_PASSAGE_CONTEXT) && candidateText.startsWith(text)))
  ) {
    return { target: candidate, text: candidateText, ordinal, blockCount, point };
  }

  let exactMatch: { target: HTMLElement; ordinal: number } | undefined;
  for (let next = 0; next < blockCount; next++) {
    if (next === ordinal || !text || passageText(blocks[next]) !== text) continue;
    if (exactMatch) return undefined;
    exactMatch = { target: blocks[next], ordinal: next };
  }
  if (exactMatch) return { ...exactMatch, text, blockCount, point };

  // A candidate with a different rendering still needs surviving text evidence.
  if (!candidate || !candidateText || candidate.tagName !== block.tag) return undefined;
  if (point.kind === 'block-start') {
    const context = text.trim().slice(-PASSAGE_CONTEXT_LENGTH);
    if (context.length < MIN_PASSAGE_CONTEXT || !candidateText.endsWith(context)) return undefined;
    return { target: candidate, text: candidateText, ordinal, blockCount, point };
  }

  const character = remapCharacter(text, candidateText, point.character);
  if (character === undefined) return undefined;
  return {
    target: candidate,
    text: candidateText,
    ordinal,
    blockCount,
    point: character === point.character ? point : { ...point, character }
  };
};

interface BlockResolution {
  drift: number;
  block: BlockAnchor;
}

const resolveBlockAnchor = (
  row: HTMLElement,
  block: BlockAnchor,
  segments: readonly { id: string }[] | undefined,
  viewportTop: number
): BlockResolution | undefined => {
  const prepended =
    block.firstSegment !== undefined && (segments?.findIndex(({ id }) => id === block.firstSegment) ?? -1) > 0;
  const match = locateBlock(row, block, prepended);
  if (!match) return undefined;

  const { target, text, ordinal, blockCount, point } = match;
  const targetTop =
    point.kind === 'character'
      ? characterTop(readPassage(target), point.character)
      : target.getBoundingClientRect().top;
  if (targetTop === undefined) return undefined;

  return {
    drift: targetTop - viewportTop - point.offset,
    block: { text, ordinal, blockCount, tag: target.tagName, point, firstSegment: segments?.[0]?.id }
  };
};

interface ReadingAnchorResolution {
  kind: 'block' | 'row';
  drift: number;
  anchor: ReadingAnchor;
}

export const resolveReadingAnchor = (
  viewport: HTMLElement,
  stack: HTMLElement,
  anchor: ReadingAnchor,
  row: HTMLElement | undefined,
  rows: ConversationRowSegments
): ReadingAnchorResolution | undefined => {
  const top = viewport.getBoundingClientRect().top;
  if (row && anchor.block) {
    const resolved = resolveBlockAnchor(row, anchor.block, rows.get(anchor.row.key), top);
    if (resolved) {
      return { kind: 'block', drift: resolved.drift, anchor: { ...anchor, block: resolved.block } };
    }
  }
  if (row) {
    return { kind: 'row', drift: row.getBoundingClientRect().top - top - anchor.row.offset, anchor };
  }

  for (const { key, offset } of anchor.neighbors) {
    const neighbor = getMessageRow(stack, key);
    if (neighbor) return { kind: 'row', drift: neighbor.getBoundingClientRect().top - top - offset, anchor };
  }
  return undefined;
};
