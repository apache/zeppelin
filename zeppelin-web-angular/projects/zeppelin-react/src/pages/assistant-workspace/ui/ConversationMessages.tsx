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

import { useMemo } from 'react';
import { answerText } from '@/entities/assistant/model/messageHistory';
import { AssistantAnswer } from '@/entities/assistant/ui/AssistantAnswer';
import { AssistantMessageItem } from '@/entities/assistant/ui/AssistantMessageItem';
import type { AssistantAnswerView, AssistantContentRenderer } from '@/entities/assistant/ui/answerView';
import { note } from '@/shared/ui/assistant-theme/AssistantScope.css';
import { useConversationScroll } from '../lib/useConversationScroll';
import type { AssistantPanelEntry } from '../model/assistantPanelState';
import * as styles from './AssistantConversationPanel.css';

interface ConversationMessagesProps {
  scope: object;
  entry: AssistantPanelEntry;
  visible: boolean;
  loadEarlier: () => Promise<boolean>;
  onRetry?: () => void;
  renderAnswer?: AssistantContentRenderer;
}

const viewText = (view: AssistantAnswerView) => {
  if (view.status === 'done') return answerText(view.message);
  if ('content' in view) return view.content;
  return undefined;
};

export const ConversationMessages = ({
  scope,
  entry,
  visible,
  loadEarlier,
  onRetry,
  renderAnswer
}: ConversationMessagesProps) => {
  const { messages, messageKeys, localAnswerViews, answer, answerKey } = entry;

  const messageItems = useMemo(() => {
    const items = messages.map(message => {
      const key = messageKeys.get(message.id) ?? message.id;
      return (
        <div key={key} data-message-key={key} className={styles.messageRow}>
          {message.role === 'user' ? (
            <AssistantMessageItem role="user" content={message.content} />
          ) : (
            <AssistantAnswer
              view={localAnswerViews.get(message.id) ?? { status: 'done', message }}
              renderContent={renderAnswer}
            />
          )}
        </div>
      );
    });

    if (answer) {
      items.push(
        <div key={answerKey} data-message-key={answerKey} className={styles.messageRow}>
          <AssistantAnswer view={answer} renderContent={renderAnswer} onRetry={onRetry} />
        </div>
      );
    }

    return items;
  }, [messages, messageKeys, localAnswerViews, answer, answerKey, onRetry, renderAnswer]);

  const completedMessage = answer?.status === 'done' ? answer.message : undefined;
  const rowSegments = useMemo(() => {
    const segments = new Map<string, readonly { id: string }[]>();
    for (const message of messages) {
      if (message.role === 'assistant') segments.set(messageKeys.get(message.id) ?? message.id, message.segments);
    }

    if (answerKey && completedMessage) segments.set(answerKey, completedMessage.segments);
    return segments;
  }, [messages, messageKeys, answerKey, completedMessage]);

  const latestAnswer = useMemo(() => {
    // Trailing whitespace does not add a new passage to read.
    const activeText = answer && viewText(answer)?.trimEnd();
    if (answerKey && activeText) {
      return { key: answerKey, text: activeText, firstSegment: completedMessage?.segments[0]?.id };
    }

    for (let index = messages.length - 1; index >= 0; index--) {
      const message = messages[index];
      if (message.role !== 'assistant') continue;

      const view = localAnswerViews.get(message.id) ?? { status: 'done', message };
      const text = viewText(view)?.trimEnd();
      if (text) {
        return { key: messageKeys.get(message.id) ?? message.id, text, firstSegment: message.segments[0]?.id };
      }
    }
    return undefined;
  }, [answer, answerKey, completedMessage, localAnswerViews, messageKeys, messages]);

  const { viewport, content, onScroll, jumpAvailable, jumpToLatest } = useConversationScroll({
    scope,
    conversationKey: entry.key,
    rowSegments,
    latestAnswer,
    renderedRows: messageItems,
    renderAnswer,
    loadingEarlier: entry.loadingEarlier,
    phase: entry.phase,
    visible,
    loadEarlier
  });
  const noMessages = messages.length === 0 && !answer;

  return (
    // Reset message-local UI on selection, but keep the scroll owner's logical positions.
    <div key={entry.key} className={styles.messagesArea}>
      <div
        ref={viewport}
        className={styles.messages}
        role="region"
        aria-label="Conversation messages"
        aria-busy={entry.loading || entry.loadingEarlier || undefined}
        tabIndex={0}
        onScroll={onScroll}
      >
        <div ref={content} className={styles.messageStack}>
          {entry.loadingEarlier && (
            <p className={note} role="status">
              Loading earlier messages…
            </p>
          )}
          {entry.loading && noMessages && (
            <p className={note} role="status">
              Loading conversation…
            </p>
          )}
          {!entry.loading && entry.loaded && noMessages && (
            <p className={styles.empty}>Ask a question about this notebook to start a conversation.</p>
          )}
          {messageItems}
        </div>
      </div>
      <button
        type="button"
        className={styles.jumpToLatest}
        data-available={jumpAvailable || undefined}
        onClick={jumpToLatest}
      >
        Jump to latest
      </button>
    </div>
  );
};
