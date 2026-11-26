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

export interface ReadingAnchor {
  row: RowOffset;
  block?: {
    text: string;
    index: number;
    count: number;
    firstSegment?: string;
    offset: number;
    character?: number;
  };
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

export const readPassage = (root: HTMLElement): RenderedPassage => {
  let text = '';
  const parts: PassagePart[] = [];

  const append = (node: PassagePart['node'], value: string) => {
    const start = text.length;
    text += value;
    parts.push({ node, start, end: text.length });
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
  const part = passage.parts.find(({ end }) => character < end);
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
    const neighbors: RowOffset[] = [];
    for (const neighbor of [row.nextElementSibling, row.previousElementSibling]) {
      if (neighbor instanceof HTMLElement && neighbor.dataset.messageKey !== undefined) {
        neighbors.push({ key: neighbor.dataset.messageKey, offset: neighbor.getBoundingClientRect().top - top });
      }
    }

    const anchor: ReadingAnchor = { row: { key, offset: bounds.top - top }, neighbors };
    const blocks = row.querySelectorAll<HTMLElement>(blockSelector);
    for (let index = 0; index < blocks.length; index++) {
      const block = blocks[index];
      const rect = block.getBoundingClientRect();
      if (rect.bottom <= top || rect.top >= bottom) continue;

      const passage = readPassage(block);
      const point = rect.top < top ? firstVisibleCharacter(passage, top) : undefined;
      anchor.block = {
        text: passage.text,
        index,
        count: blocks.length,
        firstSegment: rows.get(key)?.[0]?.id,
        offset: point?.offset ?? rect.top - top,
        character: point?.character
      };
      break;
    }
    return anchor;
  }
  return undefined;
};

const locateBlock = (
  row: HTMLElement,
  key: string,
  block: NonNullable<ReadingAnchor['block']>,
  rows: ConversationRowSegments
) => {
  const blocks = row.querySelectorAll<HTMLElement>(blockSelector);
  const prepended = wasPrepended(rows, key, block.firstSegment);
  // Prefer the shifted index, which also distinguishes repeated paragraphs after a prepend.
  const shift = prepended ? blocks.length - block.count : 0;
  const index = block.index + shift;
  const indexed = blocks[index];
  if (indexed) {
    const passage = readPassage(indexed);
    if (passage.text.startsWith(block.text)) return { target: indexed, passage, index, count: blocks.length };
  }
  for (let next = 0; next < blocks.length; next++) {
    if (next === index) continue;
    const target = blocks[next];
    const passage = readPassage(target);
    if (passage.text === block.text) return { target, passage, index: next, count: blocks.length };
  }
  return undefined;
};

export const anchorDrift = (
  viewport: HTMLElement,
  stack: HTMLElement,
  anchor: ReadingAnchor,
  row: HTMLElement | undefined,
  rows: ConversationRowSegments
) => {
  const top = viewport.getBoundingClientRect().top;
  const { key, offset } = anchor.row;
  if (row) {
    const { block } = anchor;
    if (block) {
      const match = locateBlock(row, key, block, rows);
      if (match) {
        const { target, passage, index, count } = match;
        const character = block.character === undefined ? undefined : characterTop(passage, block.character);
        block.index = index;
        block.count = count;
        block.firstSegment = rows.get(key)?.[0]?.id;
        return (character ?? target.getBoundingClientRect().top) - top - block.offset;
      }
    }
    return row.getBoundingClientRect().top - top - offset;
  }
  for (const neighbor of anchor.neighbors) {
    const target = getMessageRow(stack, neighbor.key);
    if (target) return target.getBoundingClientRect().top - top - neighbor.offset;
  }
  return 0;
};
