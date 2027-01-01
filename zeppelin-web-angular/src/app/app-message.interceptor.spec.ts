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

import { Router } from '@angular/router';
import { NzModalService } from 'ng-zorro-antd/modal';
import { NzNotificationService } from 'ng-zorro-antd/notification';

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MessageReceiveDataTypeMap, OP, WebSocketMessage } from '@zeppelin/sdk';
import { TicketService } from '@zeppelin/services';

import authInfoCapture from '../../e2e/fixtures/notebook-auth/ws-global-auth-info.json?raw';
import errorInfoCapture from '../../e2e/fixtures/notebook-auth/ws-global-error-info.json?raw';
import sessionLogoutCapture from '../../e2e/fixtures/notebook-auth/ws-session-logout.json?raw';
import { AppMessageInterceptor } from './app-message.interceptor';

type Message = WebSocketMessage<MessageReceiveDataTypeMap>;
type PairableReadOp = OP.GET_NOTE | OP.NOTE_REVISION | OP.LIST_REVISION_HISTORY;

/** The first frame of `op` the server sent in a captured fixture. */
const capturedFrame = (raw: string, op: string): Message => {
  const { records } = JSON.parse(raw) as {
    records: Array<{ kind: string; websocket?: { direction: string; payloadText: string } }>;
  };
  const frame = records
    .filter(record => record.kind === 'websocket' && record.websocket!.direction === 'receive')
    .map(record => JSON.parse(record.websocket!.payloadText) as Message)
    .find(message => message.op === op);
  if (!frame) throw new Error(`No captured ${op}`);
  return frame;
};

const authInfo = (
  requestOp?: PairableReadOp,
  noteId?: string,
  info?: string,
  requestGroupId?: unknown,
  msgId = 'auth-request'
): Message =>
  ({
    op: OP.AUTH_INFO,
    msgId,
    data: { info, requestOp, noteId, requestGroupId }
  }) as unknown as Message;

const standaloneMetadataCases: Array<[string, string | undefined, string | undefined, PairableReadOp | undefined]> = [
  ['missing info', undefined, 'note-1', OP.GET_NOTE],
  ['empty info', '', 'note-1', OP.GET_NOTE],
  ['blank info', '  ', 'note-1', OP.GET_NOTE],
  ['missing note', 'denied', undefined, OP.GET_NOTE],
  ['missing operation', 'denied', 'note-1', undefined]
];

const pairedOpOrders: Array<[PairableReadOp, PairableReadOp]> = [
  [OP.GET_NOTE, OP.LIST_REVISION_HISTORY],
  [OP.LIST_REVISION_HISTORY, OP.GET_NOTE],
  [OP.NOTE_REVISION, OP.LIST_REVISION_HISTORY],
  [OP.LIST_REVISION_HISTORY, OP.NOTE_REVISION]
];

describe('AppMessageInterceptor with captured shell messages', () => {
  let navigate: ReturnType<typeof vi.fn>;
  let warning: ReturnType<typeof vi.fn>;
  let create: ReturnType<typeof vi.fn>;
  let confirm: ReturnType<typeof vi.fn>;
  let ticketService: TicketService;

  const interceptor = () =>
    new AppMessageInterceptor(
      { navigate } as unknown as Router,
      { warning } as unknown as NzNotificationService,
      ticketService,
      { create, confirm } as unknown as NzModalService
    );

  beforeEach(() => {
    navigate = vi.fn(() => Promise.resolve(true));
    warning = vi.fn();
    create = vi.fn();
    confirm = vi.fn();
    ticketService = { ticket: { principal: 'signed-in', ticket: 'kept', roles: '["role3"]' } } as TicketService;
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('presents a captured AUTH_INFO without changing the authentication state', () => {
    const before = structuredClone(ticketService.ticket);
    const message = capturedFrame(authInfoCapture, 'AUTH_INFO');

    expect(interceptor().received(message)).toBe(message);

    expect(create).toHaveBeenCalledOnce();
    expect(create.mock.calls[0][0]).toMatchObject({ nzTitle: 'Insufficient privileges' });
    expect(confirm).not.toHaveBeenCalled();
    expect(ticketService.ticket).toEqual(before);
    expect(navigate).not.toHaveBeenCalled();
  });

  it('presents a captured AUTH_INFO to an anonymous ticket as a plain confirmation', () => {
    ticketService.ticket.roles = '[]';

    interceptor().received(capturedFrame(authInfoCapture, 'AUTH_INFO'));

    expect(confirm).toHaveBeenCalledOnce();
    expect(create).not.toHaveBeenCalled();
  });

  it.each(pairedOpOrders)('presents one dialog for a shared request group in either order', (firstOp, secondOp) => {
    const host = interceptor();

    host.received(authInfo(firstOp, 'note-1', 'denied', 'group-1', 'first-response'));
    host.received(authInfo(secondOp, 'note-1', 'denied', 'group-1', 'second-response'));

    expect(create).toHaveBeenCalledOnce();
  });

  it('suppresses a duplicate first response in a request group', () => {
    const host = interceptor();
    const first = authInfo(OP.GET_NOTE, 'note-1', 'denied', 'group-1', 'get-response');

    host.received(first);
    host.received(first);

    expect(create).toHaveBeenCalledOnce();
  });

  it('suppresses a duplicate second response after the group was matched', () => {
    const host = interceptor();
    const second = authInfo(OP.LIST_REVISION_HISTORY, 'note-1', 'denied', 'group-1', 'history-response');

    host.received(authInfo(OP.GET_NOTE, 'note-1', 'denied', 'group-1', 'get-response'));
    host.received(second);
    host.received(second);

    expect(create).toHaveBeenCalledOnce();
  });

  it('presents one dialog for each of nine distinct request groups', () => {
    const host = interceptor();
    for (let index = 0; index < 9; index++) {
      host.received(authInfo(OP.GET_NOTE, 'note-1', 'denied', `group-${index}`, `get-${index}`));
      host.received(authInfo(OP.LIST_REVISION_HISTORY, 'note-1', 'denied', `group-${index}`, `history-${index}`));
    }

    expect(create).toHaveBeenCalledTimes(9);
  });

  it('does not suppress the same note and info from different request groups', () => {
    const host = interceptor();

    host.received(authInfo(OP.GET_NOTE, 'note-1', 'denied', 'group-1', 'get-response'));
    host.received(authInfo(OP.LIST_REVISION_HISTORY, 'note-1', 'denied', 'group-2', 'history-response'));

    expect(create).toHaveBeenCalledTimes(2);
  });

  it('does not suppress the same top-level msgId from different request groups', () => {
    const host = interceptor();

    host.received(authInfo(OP.GET_NOTE, 'note-1', 'denied', 'group-1', 'same-response'));
    host.received(authInfo(OP.LIST_REVISION_HISTORY, 'note-1', 'denied', 'group-2', 'same-response'));

    expect(create).toHaveBeenCalledTimes(2);
  });

  it.each([
    ['missing', undefined],
    ['blank', '  '],
    ['malformed', 42]
  ])('does not suppress a %s request group', (_case, requestGroupId) => {
    const host = interceptor();

    host.received(authInfo(OP.GET_NOTE, 'note-1', 'denied', requestGroupId, 'get-response'));
    host.received(authInfo(OP.LIST_REVISION_HISTORY, 'note-1', 'denied', requestGroupId, 'history-response'));

    expect(create).toHaveBeenCalledTimes(2);
  });

  it.each(standaloneMetadataCases)('keeps %s standalone', (_case, info, noteId, requestOp) => {
    const host = interceptor();

    host.received(authInfo(requestOp, noteId, info, 'group-1', 'first-response'));
    host.received(authInfo(requestOp, noteId, info, 'group-1', 'second-response'));

    expect(create).toHaveBeenCalledTimes(2);
  });

  it('treats a request group as new after its TTL expires', () => {
    let now = 0;
    vi.spyOn(Date, 'now').mockImplementation(() => now);
    const host = interceptor();

    host.received(authInfo(OP.GET_NOTE, 'note-1', 'denied', 'group-1', 'get-response'));
    now = 1001;
    host.received(authInfo(OP.LIST_REVISION_HISTORY, 'note-1', 'denied', 'group-1', 'history-response'));

    expect(create).toHaveBeenCalledTimes(2);
  });

  it('evicts the oldest request group at the fixed cap and fails open', () => {
    vi.spyOn(Date, 'now').mockReturnValue(0);
    const host = interceptor();
    for (let index = 0; index < 65; index++) {
      host.received(authInfo(OP.GET_NOTE, 'note-1', 'denied', `group-${index}`, `response-${index}`));
    }
    host.received(authInfo(OP.LIST_REVISION_HISTORY, 'note-1', 'denied', 'group-0', 'late-history'));

    expect(create).toHaveBeenCalledTimes(66);
  });

  it.each(['logout', 'reconnect'])('clears request groups on %s', event => {
    const host = interceptor();
    host.received(authInfo(OP.GET_NOTE, 'note-1', 'denied', 'group-1', 'get-response'));

    if (event === 'logout') {
      host.received(capturedFrame(sessionLogoutCapture, 'SESSION_LOGOUT'));
    } else {
      host.connected();
    }
    host.received(authInfo(OP.LIST_REVISION_HISTORY, 'note-1', 'denied', 'group-1', 'history-response'));

    expect(create).toHaveBeenCalledTimes(2);
  });

  it('shows a captured global ERROR_INFO as a host notification', () => {
    const message = capturedFrame(errorInfoCapture, 'ERROR_INFO');

    interceptor().received(message);

    expect(warning).toHaveBeenCalledExactlyOnceWith(
      'ERROR',
      (message.data as { info: string }).info,
      expect.anything()
    );
    expect(create).not.toHaveBeenCalled();
  });

  it('prompts once to refresh or sign in for a captured SESSION_LOGOUT', () => {
    const before = structuredClone(ticketService.ticket);
    const host = interceptor();
    const logout = capturedFrame(sessionLogoutCapture, 'SESSION_LOGOUT');

    expect(host.received(logout)).toBe(logout);
    host.received(logout);

    expect(create).toHaveBeenCalledOnce();
    expect(create.mock.calls[0][0]).toMatchObject({
      nzTitle: 'WebSocket session expired',
      nzContent: (logout.data as { info: string }).info,
      nzOkText: 'Refresh',
      nzCancelText: 'Sign in'
    });
    expect(confirm).not.toHaveBeenCalled();
    expect(warning).not.toHaveBeenCalled();
    expect(navigate).not.toHaveBeenCalled();
    expect(ticketService.ticket).toEqual(before);

    create.mock.calls[0][0].nzOnCancel();
    expect(navigate).toHaveBeenCalledExactlyOnceWith(['/login']);
  });
});
