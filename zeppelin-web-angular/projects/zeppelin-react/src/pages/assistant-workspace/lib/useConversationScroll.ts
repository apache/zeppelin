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

import { useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import type { AssistantContentRenderer } from '@/entities/assistant/ui/answerView';
import type { AssistantPanelEntry } from '../model/assistantPanelState';
import {
  anchorDrift,
  captureAnchor,
  extendsBelow,
  getMessageRow,
  readPassage,
  wasPrepended,
  type ConversationRowSegments,
  type PassageRange,
  type ReadingAnchor,
  type RenderedPassage
} from './conversationPassage';

interface LatestAnswer {
  key: string;
  text: string;
  firstSegment?: string;
}

interface AnswerSnapshot {
  source: LatestAnswer;
  text: string;
  unread?: PassageRange;
}

interface ReadingPosition {
  follow: boolean;
  anchor?: ReadingAnchor;
  answer?: AnswerSnapshot;
}

const unreadAfterChange = (previous: AnswerSnapshot | undefined, text: string, added: boolean, sameSource: boolean) => {
  const before = previous?.text ?? '';
  if (before === text) return previous?.unread;

  let start = 0;
  let oldEnd = before.length;
  let end = text.length;
  while (start < oldEnd && start < end && before[start] === text[start]) start++;
  while (oldEnd > start && end > start && before[oldEnd - 1] === text[end - 1]) {
    oldEnd--;
    end--;
  }

  const earlier = previous?.unread;
  // A renderer can replace unread text (for example, a paragraph reference reverting to plain text).
  const replacesUnread = sameSource && earlier && earlier.start < oldEnd && earlier.end > start;
  let unread = (added || replacesUnread) && start < end ? { start, end } : undefined;
  const retain = (start: number, end: number) => {
    unread = unread ? { start: Math.min(unread.start, start), end: Math.max(unread.end, end) } : { start, end };
  };
  if (earlier && earlier.start < start) retain(earlier.start, Math.min(earlier.end, start));
  if (earlier && earlier.end > oldEnd) retain(Math.max(earlier.start, oldEnd) + end - oldEnd, earlier.end + end - oldEnd);
  return unread;
};

const addedSource = (answer: LatestAnswer, previous: LatestAnswer | undefined, rows: ConversationRowSegments) => {
  if (!previous) return true;
  if (previous.text.startsWith(answer.text)) return false;
  return !answer.text.endsWith(previous.text) || !wasPrepended(rows, answer.key, previous.firstSegment);
};

/** Restores logical positions within this open panel and tracks unread answer content. */
export const useConversationScroll = ({
  scope,
  conversationKey,
  rowSegments,
  latestAnswer,
  renderedRows,
  renderAnswer,
  loadingEarlier,
  phase,
  visible,
  loadEarlier
}: {
  scope: object;
  conversationKey: string;
  rowSegments: ConversationRowSegments;
  latestAnswer?: LatestAnswer;
  renderedRows: readonly ReactNode[];
  renderAnswer?: AssistantContentRenderer;
  loadingEarlier: boolean;
  phase: AssistantPanelEntry['phase'];
  visible: boolean;
  loadEarlier: () => Promise<boolean>;
}) => {
  const viewport = useRef<HTMLDivElement>(null);
  const content = useRef<HTMLDivElement>(null);
  const positions = useRef<{ scope: object; byKey: Map<string, ReadingPosition> }>(undefined);
  const latest = useRef({ rowSegments, latestAnswer, renderAnswer, loadEarlier });
  const handlers = useRef<{ reconcile: (contentChanged: boolean) => void; onScroll: () => void; jumpToLatest: () => void }>(
    undefined
  );
  const [jumpAvailable, setJumpAvailable] = useState(false);

  // A send can invalidate pagination without changing the rendered history.
  useLayoutEffect(() => {
    latest.current = { rowSegments, latestAnswer, renderAnswer, loadEarlier };
    handlers.current?.reconcile(true);
  }, [rowSegments, latestAnswer, renderedRows, renderAnswer, loadingEarlier, phase, loadEarlier]);

  useLayoutEffect(() => {
    if (positions.current?.scope !== scope) positions.current = { scope, byKey: new Map() };

    const element = viewport.current;
    const stack = content.current;
    if (!visible || !element || !stack) return;

    const { byKey } = positions.current;
    const current: ReadingPosition = byKey.get(conversationKey) ?? { follow: true };
    byKey.set(conversationKey, current);

    // Rendered nodes and viewport measurements belong to this mount, not the saved position.
    let rendered: RenderedPassage | undefined;
    let mappedRenderer: AssistantContentRenderer | undefined;
    let anchorRow: HTMLElement | undefined;
    let top: number | undefined;
    let expectedTop: number | undefined;
    let width = 0;
    let height = 0;
    let contentHeight = 0;
    let interacting = false;

    const bottomTop = () => Math.max(0, element.scrollHeight - element.clientHeight);
    const geometryChanged = () =>
      height !== element.clientHeight || width !== element.clientWidth || contentHeight !== element.scrollHeight;

    const writeTop = (scrollTop: number) => {
      const target = Math.max(0, Math.min(scrollTop, bottomTop()));
      if (Math.abs(element.scrollTop - target) <= 1) return;

      element.scrollTop = target;
      expectedTop = element.scrollTop;
    };

    const loadIfAtStart = () => {
      if (element.scrollTop <= 16) void latest.current.loadEarlier();
    };

    const syncAnswer = (baseline = false) => {
      const { latestAnswer: source, rowSegments, renderAnswer } = latest.current;
      if (!source) {
        current.answer = undefined;
        rendered = undefined;
        return;
      }
      const previous = current.answer?.source.key === source.key ? current.answer : undefined;
      const sameSource = previous?.source.text === source.text;
      if (
        rendered &&
        mappedRenderer === renderAnswer &&
        sameSource &&
        previous.source.firstSegment === source.firstSegment
      ) {
        return;
      }

      const body = getMessageRow(stack, source.key)?.querySelector<HTMLElement>('[data-assistant-content]');
      if (!body) {
        rendered = undefined;
        return;
      }

      rendered = readPassage(body);
      mappedRenderer = renderAnswer;
      // Compare visible Markdown, not source whitespace, generated IDs or interactive widget state.
      current.answer = {
        source,
        text: rendered.text,
        unread: baseline
          ? undefined
          : unreadAfterChange(previous, rendered.text, addedSource(source, previous?.source, rowSegments), sameSource)
      };
    };

    const refreshJump = () => {
      const answer = current.answer;
      if (!rendered || !answer?.unread) {
        setJumpAvailable(false);
        return false;
      }

      const bottom = element.getBoundingClientRect().top + element.clientHeight;
      const below = extendsBelow(rendered, answer.unread, bottom + 1);
      if (!below) answer.unread = undefined;
      setJumpAvailable(below);
      return below;
    };

    const reconcile = (contentChanged: boolean) => {
      if (!element.clientHeight || !element.clientWidth || (!contentChanged && !geometryChanged())) return;

      if (current.follow) {
        writeTop(bottomTop());
        setJumpAvailable(false);
      } else {
        if (current.anchor) {
          // Ignore resize clamping but preserve user movement whose scroll event has not been delivered yet.
          const measuredTop = Math.min(top ?? element.scrollTop, bottomTop());
          const readerMovement = element.scrollTop - measuredTop;
          const { key } = current.anchor.row;
          if (anchorRow?.parentElement !== stack || anchorRow.dataset.messageKey !== key) {
            anchorRow = getMessageRow(stack, key);
          }
          const drift = anchorDrift(element, stack, current.anchor, anchorRow, latest.current.rowSegments);
          writeTop(element.scrollTop + drift + readerMovement);
          // Keep the same character through successive reflows unless the reader has actually moved.
          if (Math.abs(readerMovement) > 1) {
            current.anchor = captureAnchor(element, stack, latest.current.rowSegments) ?? current.anchor;
          }
        }
        syncAnswer();
        refreshJump();
      }

      height = element.clientHeight;
      width = element.clientWidth;
      contentHeight = element.scrollHeight;
      top = element.scrollTop;
      loadIfAtStart();
    };

    const onScroll = () => {
      if (!element.clientHeight) return;

      if (!interacting && expectedTop !== undefined && Math.abs(element.scrollTop - expectedTop) <= 1) {
        expectedTop = undefined;
        return;
      }

      expectedTop = undefined;
      if (!interacting && geometryChanged()) {
        reconcile(false);
        return;
      }

      interacting = false;
      const scrollTop = element.scrollTop;
      const nearLatest = scrollTop >= (top ?? 0) - 1 && bottomTop() - scrollTop <= 48;
      if (current.follow && !nearLatest) syncAnswer(true);
      const unread = refreshJump();
      current.follow = nearLatest && !unread;
      if (current.follow) {
        current.answer = undefined;
        rendered = undefined;
        current.anchor = undefined;
      } else {
        current.anchor = captureAnchor(element, stack, latest.current.rowSegments);
      }
      top = scrollTop;
      loadIfAtStart();
    };

    const jumpToLatest = () => {
      interacting = false;
      current.follow = true;
      current.answer = undefined;
      rendered = undefined;
      current.anchor = undefined;
      writeTop(bottomTop());
      top = element.scrollTop;
      element.focus({ preventScroll: true });
      setJumpAvailable(false);
    };

    handlers.current = { reconcile, onScroll, jumpToLatest };
    reconcile(true);

    const interaction = (event: Event) => {
      if (event instanceof KeyboardEvent) {
        if (!['ArrowUp', 'ArrowDown', 'PageUp', 'PageDown', 'Home', 'End', ' '].includes(event.key)) return;
        if (
          event.target instanceof Element &&
          event.target.closest('input, textarea, select, button, summary, [contenteditable]')
        )
          return;
      }
      if (event.type === 'pointerdown' && event.target !== element) return;

      interacting = true;
      expectedTop = undefined;
    };

    element.addEventListener('wheel', interaction, { passive: true });
    element.addEventListener('touchmove', interaction, { passive: true });
    element.addEventListener('keydown', interaction);
    element.addEventListener('pointerdown', interaction);

    const observer = new ResizeObserver(() => reconcile(false));
    observer.observe(element);
    observer.observe(stack);

    return () => {
      observer.disconnect();
      element.removeEventListener('wheel', interaction);
      element.removeEventListener('touchmove', interaction);
      element.removeEventListener('keydown', interaction);
      element.removeEventListener('pointerdown', interaction);
      handlers.current = undefined;
    };
  }, [scope, conversationKey, visible]);

  return {
    viewport,
    content,
    jumpAvailable,
    onScroll: () => handlers.current?.onScroll(),
    jumpToLatest: () => handlers.current?.jumpToLatest()
  };
};
