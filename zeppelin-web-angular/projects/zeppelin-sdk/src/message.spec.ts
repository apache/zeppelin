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
import { Subject } from 'rxjs';
import type { WebSocketSubject, WebSocketSubjectConfig } from 'rxjs/webSocket';

import type { MessageDataTypeMap, MessageReceiveDataTypeMap } from './interfaces/message-data-type-map.interface';
import { OP } from './interfaces/message-operator.interface';
import type { WebSocketMessage } from './interfaces/websocket-message.interface';
import { Message } from './message';

const asReceivedMessage = (message: unknown): WebSocketMessage<MessageReceiveDataTypeMap> =>
  message as WebSocketMessage<MessageReceiveDataTypeMap>;

afterEach(() => {
  vi.useRealTimers();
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
  const connectedMessage = () => {
    const message = new Message();
    const next = vi.fn();
    (message as unknown as { ws: { next: typeof next } }).ws = { next };
    return { message, next };
  };

  it('returns the msgId of each sent message', () => {
    const { message, next } = connectedMessage();

    const commitMsgId = message.commitParagraph('p1', undefined, 'text', {}, {}, 'n1');
    const insertMsgId = message.insertParagraph(0);
    const copyMsgId = message.copyParagraph(1, undefined, 'text', {}, {});

    expect(next.mock.calls.map(([sent]) => sent.msgId)).toEqual([commitMsgId, insertMsgId, copyMsgId]);
    expect(new Set([commitMsgId, insertMsgId, copyMsgId]).size).toBe(3);
  });

  it('returns the msgId of a note read and a revision read', () => {
    const { message, next } = connectedMessage();

    const noteMsgId = message.getNote('n1');
    const revisionMsgId = message.noteRevision('n1', 'r1');

    expect(next.mock.calls.map(([sent]) => sent.msgId)).toEqual([noteMsgId, revisionMsgId]);
    expect(noteMsgId).not.toBe(revisionMsgId);
  });
});

describe('Message connection lifecycle', () => {
  type SocketMessage = WebSocketMessage<MessageDataTypeMap>;

  class TestMessage extends Message {
    readonly sockets: Array<{
      socket: WebSocketSubject<SocketMessage>;
      config: WebSocketSubjectConfig<SocketMessage>;
      complete: ReturnType<typeof vi.fn>;
    }> = [];

    protected override createWebSocket(config: WebSocketSubjectConfig<SocketMessage>): WebSocketSubject<SocketMessage> {
      const subject = new Subject<SocketMessage>();
      const completeSubject = subject.complete.bind(subject);
      const complete = vi.fn(() => completeSubject());
      const socket = subject as unknown as WebSocketSubject<SocketMessage>;
      socket.complete = complete;
      this.sockets.push({ socket, config, complete });
      return socket;
    }
  }

  const ticket = (value: string) => ({ principal: 'alice', ticket: value, roles: '["reader"]' });

  it('ignores a delayed abnormal close from the socket replaced by a new ticket', () => {
    const message = new TestMessage();

    message.bootstrap(ticket('old-ticket'), 'ws://localhost/ws');
    const first = message.sockets[0];
    first.config.openObserver?.next({} as Event);

    message.bootstrap(ticket('new-ticket'), 'ws://localhost/ws');
    const second = message.sockets[1];
    second.config.openObserver?.next({} as Event);
    first.config.closeObserver?.next({ code: 1005 } as CloseEvent);

    expect(first.complete).toHaveBeenCalledOnce();
    expect(message.sockets).toHaveLength(2);
    expect(message.getWsInstance()).toBe(second.socket);
    expect(message.connectedStatus).toBe(true);
    message.destroy();
  });

  it('actually retires the current socket and ignores its later close event', () => {
    const message = new TestMessage();

    message.bootstrap(ticket('expired-ticket'), 'ws://localhost/ws');
    const socket = message.sockets[0];
    message.close();
    socket.config.closeObserver?.next({ code: 1005 } as CloseEvent);

    expect(socket.complete).toHaveBeenCalledOnce();
    expect(message.getWsInstance()).toBeNull();
    expect(message.sockets).toHaveLength(1);
    expect(message.connectedStatus).toBe(false);
  });

  it('cancels an expired socket reconnect when the session lifecycle closes it', () => {
    vi.useFakeTimers();
    const message = new TestMessage();

    message.bootstrap(ticket('expired-ticket'), 'ws://localhost/ws');
    const socket = message.sockets[0];
    socket.config.closeObserver?.next({ code: 1006 } as CloseEvent);

    message.close();
    vi.advanceTimersByTime(4000);

    expect(socket.complete).toHaveBeenCalledOnce();
    expect(message.sockets).toHaveLength(1);
    expect(message.getWsInstance()).toBeNull();
  });
});
