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

import { useId, useLayoutEffect, useRef, useState } from 'react';
import {
  DeleteOutlined,
  DownOutlined,
  LockOutlined,
  PlusOutlined,
  SearchOutlined,
  UpOutlined
} from '@ant-design/icons';
import { Button, Input } from 'antd';
import { isSameDay } from 'date-fns';
import { action, note } from '@/shared/ui/assistant-theme/AssistantScope.css';
import type { AssistantConversation } from '../model/assistantContract';
import type { ConversationListState } from '../model/conversationListState';
import { conversationTitle } from './conversationTitle';
import * as styles from './ConversationList.css';

const MINUTE = 60_000;
const relativeTime = new Intl.RelativeTimeFormat('en', { numeric: 'auto', style: 'short' });

const formatRelative = (iso: string, now: number): string => {
  const minutes = Math.round((Date.parse(iso) - now) / MINUTE);
  if (minutes > -1) return 'now';
  if (minutes > -60) return relativeTime.format(minutes, 'minute');
  return relativeTime.format(Math.round(minutes / 60), 'hour');
};

const matchesSearch = (conversation: AssistantConversation, needle: string) =>
  conversationTitle(conversation).toLowerCase().includes(needle);

export interface ConversationListProps {
  listState: ConversationListState;
  onRetry: () => void;
  selectedId?: string;
  onSelect: (conversationId: string) => void;
  onCreate: () => void;
  /** Disables only the New conversation action. */
  newDisabled?: boolean;
  onDelete: (conversationId: string) => void;
  searchTerm?: string;
  onSearchTermChange: (term: string) => void;
  now?: number;
}

const ConversationRow = ({
  conversation,
  selected,
  showTime,
  now,
  onSelect,
  onDelete
}: {
  conversation: AssistantConversation;
  selected: boolean;
  showTime: boolean;
  now: number;
  onSelect: (id: string) => void;
  onDelete: (id: string) => void;
}) => {
  const title = conversationTitle(conversation);
  const readOnly = conversation.canSendMessage === false;
  const titleId = useId();
  const groupRef = useRef<HTMLDivElement>(null);
  const buttonRef = useRef<HTMLButtonElement>(null);
  const titleRef = useRef<HTMLSpanElement>(null);
  const [clipped, setClipped] = useState(false);
  const [expanded, setExpanded] = useState(false);

  useLayoutEffect(() => {
    const element = titleRef.current;
    const group = groupRef.current;
    const button = buttonRef.current;
    if (!element || !group || !button || expanded) return;

    const measure = () => {
      // Compare against the space the title would have without the toggle and its gap.
      const toggleSpace = group.clientWidth - button.offsetWidth;
      const needsToggle = element.scrollWidth > element.clientWidth + toggleSpace;
      if (!needsToggle && group.contains(document.activeElement) && document.activeElement !== button) {
        button.focus();
      }
      setClipped(needsToggle);
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(group);
    observer.observe(element);
    return () => observer.disconnect();
  }, [title, expanded]);

  return (
    <li className={styles.row}>
      <div className={styles.conversation} ref={groupRef}>
        <button
          ref={buttonRef}
          type="button"
          className={styles.rowButton}
          aria-current={selected}
          onClick={() => onSelect(conversation.id)}
        >
          <span id={titleId} ref={titleRef} className={expanded ? styles.fullTitle : styles.rowTitle}>
            {title}
          </span>
          {readOnly || showTime ? (
            <span className={styles.rowMeta}>
              {readOnly ? (
                <>
                  <LockOutlined aria-hidden="true" />
                  <span className={styles.visuallyHidden}>Read-only</span>
                </>
              ) : null}
              {showTime && conversation.updatedAt ? (
                <>
                  <span className={styles.visuallyHidden}>, </span>
                  <time dateTime={conversation.updatedAt}>{formatRelative(conversation.updatedAt, now)}</time>
                </>
              ) : null}
            </span>
          ) : null}
        </button>
        {clipped && (
          <Button
            size="small"
            type="text"
            icon={expanded ? <UpOutlined /> : <DownOutlined />}
            aria-label={expanded ? `Collapse title for ${title}` : `Show full title for ${title}`}
            aria-expanded={expanded}
            aria-controls={titleId}
            onClick={() => setExpanded(value => !value)}
          />
        )}
      </div>
      {!readOnly && (
        <Button
          size="small"
          type="text"
          icon={<DeleteOutlined />}
          aria-label={`Delete ${title}`}
          onClick={() => onDelete(conversation.id)}
        />
      )}
    </li>
  );
};

export const ConversationList = ({
  listState: { conversations, hasLoaded, loading, error },
  onRetry,
  selectedId,
  onSelect,
  onCreate,
  newDisabled,
  onDelete,
  searchTerm: controlledSearch,
  onSearchTermChange,
  now = Date.now()
}: ConversationListProps) => {
  const [localSearch, setLocalSearch] = useState('');
  const searchTerm = controlledSearch ?? localSearch;
  const needle = searchTerm.trim().toLowerCase();
  const searching = needle.length > 0;
  const shown = searching ? conversations.filter(conversation => matchesSearch(conversation, needle)) : conversations;
  const today = shown.filter(conversation => conversation.updatedAt && isSameDay(conversation.updatedAt, now));
  const earlier = shown.filter(conversation => !today.includes(conversation));

  const handleSearchChange = (value: string) => {
    if (controlledSearch === undefined) setLocalSearch(value);
    onSearchTermChange(value);
  };

  const row = (conversation: AssistantConversation, showTime: boolean) => (
    <ConversationRow
      key={conversation.id}
      conversation={conversation}
      selected={conversation.id === selectedId}
      showTime={showTime}
      now={now}
      onSelect={onSelect}
      onDelete={onDelete}
    />
  );

  return (
    <>
      {loading && (
        <p role="status" className={note}>
          Loading conversations…
        </p>
      )}
      {error && (
        <div className={styles.listError}>
          <div role="alert" className={styles.listErrorMessage}>
            {error}
          </div>
          <button
            type="button"
            className={action}
            aria-label="Retry loading conversations"
            disabled={loading}
            onClick={onRetry}
          >
            Retry
          </button>
        </div>
      )}
      <section aria-label="Conversations" className={styles.list}>
        <div className={styles.header}>
          <h3 className={styles.title}>Conversations</h3>
          <Button
            size="small"
            type="text"
            icon={<PlusOutlined />}
            aria-label="New conversation"
            disabled={newDisabled}
            onClick={onCreate}
          />
        </div>
        <div className={styles.search}>
          <Input
            allowClear
            prefix={<SearchOutlined aria-hidden="true" />}
            placeholder="Search conversations"
            aria-label="Search conversations"
            value={searchTerm}
            onChange={event => handleSearchChange(event.target.value)}
          />
        </div>
        {hasLoaded && shown.length === 0 && (
          <p className={styles.empty} role="status">
            {searching ? 'No conversations match your search.' : 'No conversations yet.'}
          </p>
        )}
        {shown.length > 0 && (
          <>
            {!searching && today.length > 0 && (
              <>
                <div className={styles.sectionLabel}>Today</div>
                <ul className={styles.items}>{today.map(conversation => row(conversation, true))}</ul>
              </>
            )}
            {!searching && earlier.length > 0 && (
              <>
                <div className={styles.sectionLabel}>Earlier</div>
                <ul className={styles.items}>{earlier.map(conversation => row(conversation, false))}</ul>
              </>
            )}
            {searching && <ul className={styles.items}>{shown.map(conversation => row(conversation, false))}</ul>}
          </>
        )}
      </section>
    </>
  );
};
