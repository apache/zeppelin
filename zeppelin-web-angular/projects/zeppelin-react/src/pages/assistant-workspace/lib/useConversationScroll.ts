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

import { useLayoutEffect, useMemo, useRef, useState } from 'react';
import { answerText } from '@/entities/assistant/model/messageHistory';
import type { AssistantAnswerView, AssistantContentRenderer } from '@/entities/assistant/ui/answerView';
import type { AssistantPanelEntry } from '../model/assistantPanelState';
import {
  captureAnchor,
  extendsBelow,
  getMessageRow,
  readPassage,
  refreshAnchorFallbacks,
  resolveReadingAnchor,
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
  if (earlier && earlier.end > oldEnd) {
    retain(Math.max(earlier.start, oldEnd) + end - oldEnd, earlier.end + end - oldEnd);
  }
  return unread;
};

const addedSource = (answer: LatestAnswer, previous: LatestAnswer | undefined, rows: ConversationRowSegments) => {
  if (!previous) return true;
  if (previous.text.startsWith(answer.text)) return false;
  return !answer.text.endsWith(previous.text) || !wasPrepended(rows, answer.key, previous.firstSegment);
};

interface ScrollOptions {
  scope: object;
  visible: boolean;
  loadEarlier: () => Promise<boolean>;
  renderAnswer?: AssistantContentRenderer;
}

interface ScrollContent {
  rowSegments: ConversationRowSegments;
  latestAnswer?: LatestAnswer;
}

const answerViewText = (view: AssistantAnswerView) => {
  if (view.status === 'done') return answerText(view.message);
  if ('content' in view) return view.content;
  return undefined;
};

type ScrollEntry = Pick<
  AssistantPanelEntry,
  | 'key'
  | 'messages'
  | 'messageKeys'
  | 'localAnswerViews'
  | 'answer'
  | 'answerKey'
  | 'loadingEarlier'
  | 'phase'
  | 'answerRecovery'
>;

const useScrollContent = ({ messages, messageKeys, answerKey, answer, localAnswerViews }: ScrollEntry) => {
  const completed = answer?.status === 'done' ? answer.message : undefined;
  const rowSegments = useMemo(() => {
    const segments = new Map<string, readonly { id: string }[]>();
    for (const message of messages) {
      if (message.role === 'assistant') {
        segments.set(messageKeys.get(message.id) ?? message.id, message.segments);
      }
    }
    if (answerKey && completed) {
      segments.set(answerKey, completed.segments);
    }
    return segments;
  }, [messages, messageKeys, answerKey, completed]);

  return useMemo<ScrollContent>(() => {
    // Trailing whitespace does not add a new passage to read.
    const activeText = answer && answerViewText(answer)?.trimEnd();
    if (answerKey && activeText) {
      return {
        rowSegments,
        latestAnswer: { key: answerKey, text: activeText, firstSegment: completed?.segments[0]?.id }
      };
    }

    for (let index = messages.length - 1; index >= 0; index--) {
      const message = messages[index];
      if (message.role !== 'assistant') continue;

      const view = localAnswerViews.get(message.id);
      const text = (view ? answerViewText(view) : answerText(message))?.trimEnd();
      if (text) {
        const key = messageKeys.get(message.id) ?? message.id;
        return { rowSegments, latestAnswer: { key, text, firstSegment: message.segments[0]?.id } };
      }
    }
    return { rowSegments };
  }, [answer, answerKey, completed, localAnswerViews, messageKeys, messages, rowSegments]);
};

type CommittedContent = ScrollContent & Pick<ScrollOptions, 'renderAnswer' | 'loadEarlier'>;

const trackUnreadAnswer = (viewport: HTMLElement, stack: HTMLElement, position: ReadingPosition) => {
  let rendered: RenderedPassage | undefined;
  let mappedRenderer: AssistantContentRenderer | undefined;

  const clear = () => {
    position.answer = undefined;
    rendered = undefined;
  };

  const sync = ({ latestAnswer: source, rowSegments, renderAnswer }: CommittedContent, mode?: 'baseline') => {
    if (!source) {
      clear();
      return;
    }
    const previous = position.answer?.source.key === source.key ? position.answer : undefined;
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
    position.answer = {
      source,
      text: rendered.text,
      unread:
        mode === 'baseline'
          ? undefined
          : unreadAfterChange(previous, rendered.text, addedSource(source, previous?.source, rowSegments), sameSource)
    };
  };

  const updateVisibility = () => {
    const answer = position.answer;
    if (!rendered || !answer?.unread) return false;

    const bottom = viewport.getBoundingClientRect().top + viewport.clientHeight;
    const below = extendsBelow(rendered, answer.unread, bottom + 1);
    if (!below) answer.unread = undefined;
    return below;
  };

  return { sync, clear, updateVisibility };
};

const NEAR_LATEST_PX = 48;
const LOAD_EARLIER_PX = 16;
const WHEEL_IDLE_MS = 150;

type ScrollInput = 'scroll' | 'upward-wheel';
type ReconcileReason = 'content' | 'resize' | 'wheel-idle';

interface ScrollSession {
  reconcile(reason: ReconcileReason): void;
  onScroll(): void;
  jumpToLatest(): void;
  noteScrollInput(input?: ScrollInput): void;
  endScrollInput(): void;
}

const createScrollSession = (
  viewport: HTMLElement,
  stack: HTMLElement,
  position: ReadingPosition,
  latest: { current: CommittedContent },
  setJumpAvailable: (available: boolean) => void
): ScrollSession => {
  const unread = trackUnreadAnswer(viewport, stack, position);
  let anchorRow: HTMLElement | undefined;
  let measuredTop: number | undefined;
  let expectedTop: number | undefined;
  let width = 0;
  let height = 0;
  let contentHeight = 0;
  let interaction: ScrollInput | undefined;
  let wheelIdleTimer: number | undefined;

  const endScrollInput = () => {
    interaction = undefined;
    window.clearTimeout(wheelIdleTimer);
    wheelIdleTimer = undefined;
  };

  const bottomTop = () => Math.max(0, viewport.scrollHeight - viewport.clientHeight);
  const geometryChanged = () =>
    height !== viewport.clientHeight || width !== viewport.clientWidth || contentHeight !== viewport.scrollHeight;

  const writeTop = (scrollTop: number) => {
    const target = Math.max(0, Math.min(scrollTop, bottomTop()));
    if (Math.abs(viewport.scrollTop - target) < 0.5) return;

    viewport.scrollTop = target;
    expectedTop = viewport.scrollTop;
  };

  const loadIfAtStart = () => {
    if (viewport.scrollTop <= LOAD_EARLIER_PX) void latest.current.loadEarlier();
  };

  const capturePosition = () => captureAnchor(viewport, stack, latest.current.rowSegments);

  const restorePosition = (anchor: ReadingAnchor, bottom: number) => {
    // Ignore browser clamping, but retain reader movement whose scroll event has not arrived yet.
    const previousTop = Math.min(measuredTop ?? viewport.scrollTop, bottom);
    const movement = viewport.scrollTop - previousTop;
    const { key } = anchor.row;
    if (anchorRow?.parentElement !== stack || anchorRow.dataset.messageKey !== key) {
      anchorRow = getMessageRow(stack, key);
    }
    const restored = resolveReadingAnchor(viewport, stack, anchor, anchorRow, latest.current.rowSegments);
    if (restored) writeTop(viewport.scrollTop + restored.drift + movement);
    const nextAnchor = restored?.anchor ?? anchor;
    if (Math.abs(movement) > 1) {
      position.anchor = capturePosition() ?? nextAnchor;
    } else if (restored?.kind === 'block' && anchorRow) {
      position.anchor = refreshAnchorFallbacks(viewport, anchorRow, nextAnchor);
    }
  };

  const resumeFollowing = () => {
    position.follow = true;
    position.anchor = undefined;
    unread.clear();
  };

  const reconcile = (reason: ReconcileReason) => {
    if (!viewport.clientHeight || !viewport.clientWidth || (reason === 'resize' && !geometryChanged())) {
      if (reason === 'wheel-idle') endScrollInput();
      return;
    }

    const bottom = bottomTop();
    const scrolledUp = measuredTop !== undefined && viewport.scrollTop < Math.min(measuredTop, bottom) - 1;
    if (position.follow && scrolledUp) {
      // A commit can run after the viewport moves but before the browser delivers scroll.
      position.follow = false;
      position.anchor = capturePosition();
      if (!interaction && !position.answer) unread.sync(latest.current, 'baseline');
      measuredTop = viewport.scrollTop;
      expectedTop = measuredTop;
      endScrollInput();
    } else if (reason === 'wheel-idle') {
      endScrollInput();
      // No observed movement yet. Let the next content update resume following without
      // writing over a native wheel scroll that may still be pending.
      return;
    }

    if (position.follow) {
      // Firefox can apply the native wheel movement after the stream commit.
      if (interaction === 'upward-wheel') {
        unread.sync(latest.current);
      } else {
        writeTop(bottom);
        if (interaction) unread.sync(latest.current, 'baseline');
        else unread.clear();
      }
      setJumpAvailable(false);
    } else {
      if (position.anchor) restorePosition(position.anchor, bottom);
      unread.sync(latest.current);
      setJumpAvailable(unread.updateVisibility());
    }

    height = viewport.clientHeight;
    width = viewport.clientWidth;
    contentHeight = viewport.scrollHeight;
    measuredTop = viewport.scrollTop;
    loadIfAtStart();
  };

  const onScroll = () => {
    if (!viewport.clientHeight) return;

    const scrollTop = viewport.scrollTop;
    const expected = expectedTop !== undefined && Math.abs(scrollTop - expectedTop) <= 1;
    expectedTop = undefined;
    const pendingWheel = interaction === 'upward-wheel';
    if (pendingWheel && Math.abs(scrollTop - (measuredTop ?? scrollTop)) <= 1) return;
    if (!interaction && expected) return;
    if (!interaction && geometryChanged()) {
      reconcile('resize');
      return;
    }

    endScrollInput();
    const scrollingUp = scrollTop < (measuredTop ?? 0) - 1;
    const nearLatest = !scrollingUp && bottomTop() - scrollTop <= NEAR_LATEST_PX;
    if (pendingWheel) {
      unread.sync(latest.current);
    } else if (position.follow && !nearLatest && !position.answer) {
      unread.sync(latest.current, 'baseline');
    }
    const jumpAvailable = unread.updateVisibility();
    setJumpAvailable(jumpAvailable);
    if (nearLatest && !jumpAvailable) {
      resumeFollowing();
    } else {
      position.follow = false;
      position.anchor = capturePosition();
    }
    measuredTop = scrollTop;
    loadIfAtStart();
  };

  const jumpToLatest = () => {
    endScrollInput();
    resumeFollowing();
    writeTop(bottomTop());
    measuredTop = viewport.scrollTop;
    viewport.focus({ preventScroll: true });
    setJumpAvailable(false);
  };

  const noteScrollInput = (input: ScrollInput = 'scroll') => {
    // A racing delta needs the visible answer as it was before this scroll.
    if (position.follow && !interaction) unread.sync(latest.current, 'baseline');
    endScrollInput();
    interaction = position.follow && input === 'upward-wheel' && viewport.scrollTop > 1 ? input : 'scroll';
    // Native wheel input need not produce a scroll event (for example, a canceled gesture).
    if (interaction === 'upward-wheel') {
      wheelIdleTimer = window.setTimeout(() => reconcile('wheel-idle'), WHEEL_IDLE_MS);
    }
    expectedTop = undefined;
  };

  return { reconcile, onScroll, jumpToLatest, noteScrollInput, endScrollInput };
};

const SCROLL_KEYS = ['ArrowUp', 'ArrowDown', 'PageUp', 'PageDown', 'Home', 'End', ' '];

const observeScrollViewport = (
  viewport: HTMLElement,
  stack: HTMLElement,
  { reconcile, noteScrollInput }: ScrollSession
) => {
  const onInput = (event: Event) => {
    if (event.defaultPrevented) return;
    if (event instanceof WheelEvent) {
      if (!event.ctrlKey && !event.shiftKey && Math.abs(event.deltaY) > Math.abs(event.deltaX)) {
        noteScrollInput(event.deltaY < 0 ? 'upward-wheel' : 'scroll');
      }
      return;
    }
    if (event instanceof KeyboardEvent) {
      if (!SCROLL_KEYS.includes(event.key)) return;
      if (
        event.target instanceof Element &&
        event.target.closest('input, textarea, select, button, summary, [contenteditable]')
      ) {
        return;
      }
    }
    if (event.type === 'pointerdown' && event.target !== viewport) return;
    noteScrollInput();
  };

  viewport.addEventListener('wheel', onInput, { passive: true });
  viewport.addEventListener('touchmove', onInput, { passive: true });
  viewport.addEventListener('keydown', onInput);
  viewport.addEventListener('pointerdown', onInput);

  const observer = new ResizeObserver(() => reconcile('resize'));
  observer.observe(viewport);
  observer.observe(stack);

  return () => {
    observer.disconnect();
    viewport.removeEventListener('wheel', onInput);
    viewport.removeEventListener('touchmove', onInput);
    viewport.removeEventListener('keydown', onInput);
    viewport.removeEventListener('pointerdown', onInput);
  };
};

const useViewportSession = (
  { key, loadingEarlier, phase, answerRecovery }: ScrollEntry,
  { scope, visible, loadEarlier, renderAnswer }: ScrollOptions,
  scrollContent: ScrollContent
) => {
  const viewport = useRef<HTMLDivElement>(null);
  const content = useRef<HTMLDivElement>(null);
  const positions = useRef<{ scope: object; byKey: Map<string, ReadingPosition> }>(undefined);
  const latest = useRef<CommittedContent>({ ...scrollContent, renderAnswer, loadEarlier });
  const session = useRef<ScrollSession>(undefined);
  const [jumpAvailable, setJumpAvailable] = useState(false);

  // A phase change can re-enable pagination; answer recovery changes the row's controls.
  useLayoutEffect(() => {
    latest.current = { ...scrollContent, renderAnswer, loadEarlier };
    session.current?.reconcile('content');
  }, [scrollContent, renderAnswer, loadEarlier, loadingEarlier, phase, answerRecovery]);

  useLayoutEffect(() => {
    if (positions.current?.scope !== scope) positions.current = { scope, byKey: new Map() };
    const element = viewport.current;
    const stack = content.current;
    if (!visible || !element || !stack) return;

    const { byKey } = positions.current;
    const position = byKey.get(key) ?? { follow: true };
    byKey.set(key, position);

    const mounted = createScrollSession(element, stack, position, latest, setJumpAvailable);
    session.current = mounted;
    mounted.reconcile('content');
    const disconnect = observeScrollViewport(element, stack, mounted);

    return () => {
      disconnect();
      mounted.endScrollInput();
      session.current = undefined;
    };
  }, [scope, key, visible]);

  return {
    viewport,
    content,
    jumpAvailable,
    onScroll: () => session.current?.onScroll(),
    jumpToLatest: () => session.current?.jumpToLatest()
  };
};

/** Restores logical positions within this open panel and tracks unread answer content. */
export const useConversationScroll = (entry: ScrollEntry, options: ScrollOptions) => {
  const scrollContent = useScrollContent(entry);
  return useViewportSession(entry, options, scrollContent);
};
