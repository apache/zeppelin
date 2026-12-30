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

import type { Ref } from 'react';
import { DeleteOutlined, LockOutlined, PlusOutlined, UnorderedListOutlined } from '@ant-design/icons';
import { Button } from 'antd';
import { visuallyHidden } from '@/shared/ui/assistant-theme/AssistantScope.css';
import type { AssistantConversation } from '../model/assistantContract';
import { conversationTitle, useTitleTooltip } from './conversationTitle';
import * as styles from './ConversationHeader.css';

export interface ConversationHeaderProps {
  conversation?: AssistantConversation;
  onCreate: () => void;
  /** Disables only the New conversation action. */
  newDisabled?: boolean;
  onDelete: (conversationId: string) => void;
  onOpenList?: () => void;
  listTriggerRef?: Ref<HTMLButtonElement>;
}

export const ConversationHeader = ({
  conversation,
  onCreate,
  newDisabled,
  onDelete,
  onOpenList,
  listTriggerRef
}: ConversationHeaderProps) => {
  const title = conversation ? conversationTitle(conversation) : 'No conversation selected';
  const tooltip = useTitleTooltip(title);
  const readOnly = conversation?.canSendMessage === false;
  return (
    <header className={styles.header}>
      {onOpenList && (
        <button
          ref={listTriggerRef}
          type="button"
          className={styles.listTrigger}
          aria-label="Open conversations"
          onClick={onOpenList}
        >
          <UnorderedListOutlined aria-hidden="true" />
        </button>
      )}
      {readOnly && (
        <>
          <LockOutlined className={styles.lock} aria-hidden="true" />
          <span className={visuallyHidden}>Read-only</span>
        </>
      )}
      <span className={styles.title} {...tooltip}>
        {title}
      </span>
      <Button
        size="small"
        type="text"
        icon={<PlusOutlined />}
        aria-label="New conversation"
        disabled={newDisabled}
        onClick={onCreate}
      />
      {conversation && !readOnly && (
        <Button
          size="small"
          type="text"
          icon={<DeleteOutlined />}
          aria-label={`Delete ${title}`}
          onClick={() => onDelete(conversation.id)}
        />
      )}
    </header>
  );
};
