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

import { afterEach, describe, expect, it, vi } from 'vitest';

import type { MessageReceiveDataTypeMap } from './interfaces/message-data-type-map.interface';
import { OP } from './interfaces/message-operator.interface';
import type { WebSocketMessage } from './interfaces/websocket-message.interface';
import { Message } from './message';

const asReceivedMessage = (message: unknown): WebSocketMessage<MessageReceiveDataTypeMap> =>
  message as WebSocketMessage<MessageReceiveDataTypeMap>;

afterEach(() => {
  vi.restoreAllMocks();
});

describe('Message.receive', () => {
  it('passes a non-removal job update with noteName', () => {
    const message = new Message();
    const listener = vi.fn();
    const data = {
      noteRunningJobs: {
        jobs: [
          {
            noteId: 'note-1',
            noteName: 'Test Note',
            isRemoved: false
          }
        ]
      }
    };

    message.receive(OP.LIST_UPDATE_NOTE_JOBS).subscribe(listener);

    message.shortCircuit(
      asReceivedMessage({
        op: OP.LIST_UPDATE_NOTE_JOBS,
        data
      })
    );

    expect(listener).toHaveBeenCalledWith(data);
  });

  it('passes a partial removal payload without noteName', () => {
    const message = new Message();
    const listener = vi.fn();
    const data = {
      noteRunningJobs: {
        jobs: [
          {
            noteId: 'note-1',
            isRemoved: true
          }
        ]
      }
    };

    message.receive(OP.LIST_UPDATE_NOTE_JOBS).subscribe(listener);

    message.shortCircuit(
      asReceivedMessage({
        op: OP.LIST_UPDATE_NOTE_JOBS,
        data
      })
    );

    expect(listener).toHaveBeenCalledWith(data);
  });

  it('filters a non-removal job update without noteName and warns with the OP only', () => {
    const message = new Message();
    const listener = vi.fn();
    const consoleWarn = vi.spyOn(console, 'warn').mockImplementation(() => {});

    message.receive(OP.LIST_UPDATE_NOTE_JOBS).subscribe(listener);

    message.shortCircuit(
      asReceivedMessage({
        op: OP.LIST_UPDATE_NOTE_JOBS,
        data: {
          noteRunningJobs: {
            jobs: [
              {
                noteId: 'note-1',
                isRemoved: false
              }
            ]
          }
        }
      })
    );

    expect(listener).not.toHaveBeenCalled();
    expect(consoleWarn).toHaveBeenCalledTimes(1);
    expect(consoleWarn).toHaveBeenCalledWith(
      `Dropped WebSocket OP ${String(OP.LIST_UPDATE_NOTE_JOBS)}: payload failed validation`
    );
  });

  it('filters a payload without a jobs array', () => {
    const message = new Message();
    const listener = vi.fn();
    vi.spyOn(console, 'warn').mockImplementation(() => {});

    message.receive(OP.LIST_UPDATE_NOTE_JOBS).subscribe(listener);

    message.shortCircuit(
      asReceivedMessage({
        op: OP.LIST_UPDATE_NOTE_JOBS,
        data: {
          noteRunningJobs: {}
        }
      })
    );

    expect(listener).not.toHaveBeenCalled();
  });

  it('keeps existing behavior for an OP without a guard', () => {
    const message = new Message();
    const listener = vi.fn();
    const data = {};

    message.receive(OP.NOTE).subscribe(listener);

    message.shortCircuit(
      asReceivedMessage({
        op: OP.NOTE,
        data
      })
    );

    expect(listener).toHaveBeenCalledWith(data);
  });

  it('passes the full message envelope with msgId', () => {
    const message = new Message();
    const listener = vi.fn();
    const data = {};

    message.receiveEnvelope(OP.NOTE).subscribe(listener);

    const envelope = asReceivedMessage({
      op: OP.NOTE,
      msgId: 'note-request-1',
      data
    });

    message.shortCircuit(envelope);

    expect(listener).toHaveBeenCalledWith(envelope);
  });
});

describe('Message.send', () => {
  const messages: Message[] = [];
  afterEach(() => {
    for (const message of messages.splice(0)) {
      message.destroy();
    }
  });

  const offlineMessage = () => {
    const message = new Message();
    messages.push(message);
    message.setOnline(false);
    message.bootstrap({ principal: 'anonymous', ticket: 'ticket', roles: '[]' }, 'ws://zeppelin.test/ws');
    const next = vi.fn();
    message.sent().subscribe(next);
    return { message, next };
  };

  it('returns the msgId of each sent message', () => {
    const { message, next } = offlineMessage();

    const commitMsgId = message.commitParagraph('p1', undefined, 'text', {}, {}, 'n1');
    const insertMsgId = message.insertParagraph(0);
    const copyMsgId = message.copyParagraph(1, undefined, 'text', {}, {});

    expect(next.mock.calls.map(([sent]) => sent.msgId)).toEqual([commitMsgId, insertMsgId, copyMsgId]);
    expect(new Set([commitMsgId, insertMsgId, copyMsgId]).size).toBe(3);
  });

  it('returns the msgId of a note read and a revision read', () => {
    const { message, next } = offlineMessage();

    const noteMsgId = message.getNote('n1');
    const revisionMsgId = message.noteRevision('n1', 'r1');

    expect(next.mock.calls.map(([sent]) => sent.msgId)).toEqual([noteMsgId, revisionMsgId]);
    expect(noteMsgId).not.toBe(revisionMsgId);
  });

  it('adds request groups to live-note and revision-view history requests', () => {
    const { message, next } = offlineMessage();

    message.listRevisionHistory('live-note', 'get-note-msg');
    message.listRevisionHistory('revision-note', 'revision-msg');

    expect(next.mock.calls.map(([sent]) => sent.data)).toEqual([
      { noteId: 'live-note', requestGroupId: 'get-note-msg' },
      { noteId: 'revision-note', requestGroupId: 'revision-msg' }
    ]);
  });
});
