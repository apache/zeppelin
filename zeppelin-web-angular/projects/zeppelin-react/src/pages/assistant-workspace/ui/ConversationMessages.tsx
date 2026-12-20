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
import { AssistantAnswer } from '@/entities/assistant/ui/AssistantAnswer';
import { AssistantMessageItem } from '@/entities/assistant/ui/AssistantMessageItem';
import type { AssistantContentRenderer } from '@/entities/assistant/ui/answerView';
import { note } from '@/shared/ui/assistant-theme/AssistantScope.css';
import { useConversationScroll } from '../lib/useConversationScroll';
import type { AssistantPanelEntry } from '../model/assistantPanelState';
import * as styles from './AssistantConversationPanel.css';

interface ConversationMessagesProps extends Omit<AssistantPanelEntry, 'key' | 'draft'> {
  scope: object;
  sessionKey: string;
  visible: boolean;
  loadEarlier: () => Promise<boolean>;
  onRetry?: () => void;
  renderAnswer?: AssistantContentRenderer;
}

export const ConversationMessages = ({
  scope,
  sessionKey,
  visible,
  loadEarlier,
  onRetry,
  renderAnswer,
  ...entry
}: ConversationMessagesProps) => {
  const { messages, messageKeys, localAnswerViews, answer, answerKey } = entry;

  const savedItems = useMemo(() => {
    return messages.map(message => {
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
  }, [messages, messageKeys, localAnswerViews, renderAnswer]);

  // Keep the live row in the same keyed list when it becomes part of saved history.
  const messageItems = answer
    ? [
        ...savedItems,
        <div key={answerKey} data-message-key={answerKey} className={styles.messageRow}>
          <AssistantAnswer view={answer} renderContent={renderAnswer} onRetry={onRetry} />
        </div>
      ]
    : savedItems;

  const { viewport, content, onScroll, jumpAvailable, jumpToLatest } = useConversationScroll(
    { ...entry, key: sessionKey },
    {
      scope,
      visible,
      loadEarlier,
      renderAnswer
    }
  );
  const noMessages = messages.length === 0 && !answer;

  return (
    // Reset message-local UI on selection, but keep the scroll owner's logical positions.
    <div key={sessionKey} className={styles.messagesArea}>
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
