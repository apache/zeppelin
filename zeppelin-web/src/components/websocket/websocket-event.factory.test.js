/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

describe('Factory: websocketEvents', function() {
  let fakeWebsocket;
  let closeCallback;
  let messageCallback;
  let ngToast;
  let rootScope;
  let saveAsService;
  let websocketEvents;

  beforeEach(function() {
    fakeWebsocket = {
      onOpen: function() {},
      onMessage: function(callback) {
        messageCallback = callback;
      },
      onError: function() {},
      onClose: function(callback) {
        closeCallback = callback;
      },
      send: jasmine.createSpy('send'),
      reconnect: jasmine.createSpy('reconnect'),
      socket: {readyState: 1},
    };
    ngToast = {info: jasmine.createSpy('info')};
    saveAsService = {saveAs: jasmine.createSpy('saveAs')};

    angular.mock.module('zeppelinWebApp', function($provide) {
      $provide.value('$websocket', function() {
        return fakeWebsocket;
      });
      $provide.value('baseUrlSrv', {getWebsocketUrl: function() {
        return 'ws://localhost/ws';
      }});
      $provide.value('saveAsService', saveAsService);
      $provide.value('ngToast', ngToast);
    });
  });

  beforeEach(inject(function($rootScope, _websocketEvents_) {
    rootScope = $rootScope;
    websocketEvents = _websocketEvents_;
  }));

  let sendAuthInfo = function(requestOp, noteId, info, requestGroupId, msgId) {
    let data = {};
    if (requestOp !== undefined) {
      data.requestOp = requestOp;
    }
    if (noteId !== undefined) {
      data.noteId = noteId;
    }
    if (info !== undefined) {
      data.info = info;
    }
    if (requestGroupId !== undefined) {
      data.requestGroupId = requestGroupId;
    }
    messageCallback({
      data: JSON.stringify({op: 'AUTH_INFO', msgId: msgId, data: data}),
    });
  };

  let prepareAuthDialog = function() {
    rootScope.ticket = {principal: 'test-user', ticket: 'ticket', roles: '["users"]'};
    spyOn(BootstrapDialog, 'show');
  };

  it('does not log the ticket or payload when sending a message', function() {
    const ticket = 'websocket-ticket-secret';
    const payloadSecret = 'paragraph-payload-secret';
    rootScope.ticket = {
      principal: 'test-user',
      ticket: ticket,
      roles: '["users"]',
    };
    spyOn(console, 'log');

    websocketEvents.sendNewEvent({
      op: 'RUN_PARAGRAPH',
      data: {paragraph: payloadSecret},
    });

    const sentMessage = JSON.parse(fakeWebsocket.send.calls.mostRecent().args[0]);
    expect(sentMessage.ticket).toBe(ticket);
    expect(sentMessage.data.paragraph).toBe(payloadSecret);
    expect(console.log).toHaveBeenCalledWith('Send >> %o, %o', 'RUN_PARAGRAPH', 'test-user');
    const consoleOutput = JSON.stringify(console.log.calls.allArgs());
    expect(consoleOutput).not.toContain(ticket);
    expect(consoleOutput).not.toContain(payloadSecret);
  });

  it('reconnects the underlying WebSocket on request', function() {
    websocketEvents.reconnect();

    expect(fakeWebsocket.reconnect).toHaveBeenCalled();
  });

  it('does not log the payload when receiving a message', function() {
    const payloadSecret = 'notice-payload-secret';
    spyOn(console, 'log');

    messageCallback({
      data: JSON.stringify({
        op: 'NOTICE',
        data: {notice: payloadSecret},
      }),
    });

    expect(ngToast.info).toHaveBeenCalledWith(payloadSecret);
    expect(console.log).toHaveBeenCalledWith('Receive << %o', 'NOTICE');
    expect(JSON.stringify(console.log.calls.allArgs())).not.toContain(payloadSecret);
  });

  it('shows one dialog for a shared request group in both response orders', function() {
    prepareAuthDialog();

    sendAuthInfo('GET_NOTE', 'note-1', 'denied', 'group-1', 'get-1');
    sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', 'denied', 'group-1', 'history-1');
    sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', 'denied', 'group-2', 'history-2');
    sendAuthInfo('GET_NOTE', 'note-1', 'denied', 'group-2', 'get-2');

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(2);
  });

  it('shows one dialog for a revision-view request group in both response orders', function() {
    prepareAuthDialog();

    sendAuthInfo('NOTE_REVISION', 'note-1', 'denied', 'group-1', 'revision-1');
    sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', 'denied', 'group-1', 'history-1');
    sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', 'denied', 'group-2', 'history-2');
    sendAuthInfo('NOTE_REVISION', 'note-1', 'denied', 'group-2', 'revision-2');

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(2);
  });

  it('suppresses duplicate first and second responses without changing group state', function() {
    prepareAuthDialog();

    sendAuthInfo('GET_NOTE', 'note-1', 'denied', 'group-1', 'get-1');
    sendAuthInfo('GET_NOTE', 'note-1', 'denied', 'group-1', 'get-1');
    sendAuthInfo('GET_NOTE', 'note-1', 'denied', 'group-2', 'get-2');
    sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', 'denied', 'group-2', 'history-2');
    sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', 'denied', 'group-2', 'history-2');

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(2);
  });

  it('shows one dialog for each of nine distinct request groups', function() {
    prepareAuthDialog();
    for (let index = 0; index < 9; index++) {
      sendAuthInfo('GET_NOTE', 'note-1', 'denied', 'group-' + index, 'get-' + index);
      sendAuthInfo(
        'LIST_REVISION_HISTORY',
        'note-1',
        'denied',
        'group-' + index,
        'history-' + index
      );
    }

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(9);
  });

  it('does not suppress the same note and info from different request groups', function() {
    prepareAuthDialog();

    sendAuthInfo('GET_NOTE', 'note-1', 'denied', 'group-1', 'get-response');
    sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', 'denied', 'group-2', 'history-response');

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(2);
  });

  it('does not suppress the same top-level msgId from different request groups', function() {
    prepareAuthDialog();

    sendAuthInfo('GET_NOTE', 'note-1', 'denied', 'group-1', 'same-response');
    sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', 'denied', 'group-2', 'same-response');

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(2);
  });

  it('does not suppress missing, blank, or malformed request groups', function() {
    prepareAuthDialog();

    [undefined, '  ', 42].forEach(function(requestGroupId, index) {
      sendAuthInfo('GET_NOTE', 'note-1', 'denied', requestGroupId, 'get-' + index);
      sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', 'denied', requestGroupId, 'history-' + index);
    });

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(6);
  });

  it('keeps empty info and malformed pairing metadata standalone', function() {
    prepareAuthDialog();

    [undefined, '', '  '].forEach(function(info, index) {
      sendAuthInfo('GET_NOTE', 'note-1', info, 'group-' + index, 'get-' + index);
      sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', info, 'group-' + index, 'history-' + index);
    });
    sendAuthInfo(undefined, 'note-1', 'denied', 'missing-op', 'first-op');
    sendAuthInfo(undefined, 'note-1', 'denied', 'missing-op', 'second-op');
    sendAuthInfo('GET_NOTE', undefined, 'denied', 'missing-note', 'first-note');
    sendAuthInfo('LIST_REVISION_HISTORY', undefined, 'denied', 'missing-note', 'second-note');

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(10);
  });

  it('treats a request group as new after its TTL expires', function() {
    prepareAuthDialog();
    let now = 0;
    spyOn(Date, 'now').and.callFake(function() {
      return now;
    });

    sendAuthInfo('GET_NOTE', 'note-1', 'denied', 'group-1', 'get-response');
    now = 1001;
    sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', 'denied', 'group-1', 'history-response');

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(2);
  });

  it('evicts the oldest request group at the fixed cap and fails open', function() {
    prepareAuthDialog();
    spyOn(Date, 'now').and.returnValue(0);
    for (let index = 0; index < 65; index++) {
      sendAuthInfo('GET_NOTE', 'note-1', 'denied', 'group-' + index, 'response-' + index);
    }
    sendAuthInfo('LIST_REVISION_HISTORY', 'note-1', 'denied', 'group-0', 'late-history');

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(66);
  });

  it('clears request groups on logout and before reconnect', function() {
    prepareAuthDialog();
    sendAuthInfo('GET_NOTE', 'logout-note', 'denied', 'logout-group', 'logout-get');
    messageCallback({data: JSON.stringify({op: 'SESSION_LOGOUT', data: {}})});
    sendAuthInfo('LIST_REVISION_HISTORY', 'logout-note', 'denied', 'logout-group', 'logout-history');

    sendAuthInfo('GET_NOTE', 'reconnect-note', 'denied', 'reconnect-group', 'reconnect-get');
    closeCallback({});
    sendAuthInfo(
      'LIST_REVISION_HISTORY',
      'reconnect-note',
      'denied',
      'reconnect-group',
      'reconnect-history'
    );

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(4);
  });

  it('normalizes a missing authorization message before presenting it', function() {
    prepareAuthDialog();

    sendAuthInfo('GET_NOTE', 'note-1', undefined, undefined, 'get-note');

    expect(BootstrapDialog.show).toHaveBeenCalledTimes(1);
    expect(BootstrapDialog.show.calls.mostRecent().args[0].message).toBe('');
  });

  it('passes the ipynb extension without a leading dot when saving a converted note', function() {
    const nbformat = '{"cells": []}';

    messageCallback({
      data: JSON.stringify({
        op: 'CONVERTED_NOTE_NBFORMAT',
        data: {nbformat: nbformat, noteName: 'test sh'},
      }),
    });

    // saveAsService.saveAs() joins the file name and the extension with a dot itself
    expect(saveAsService.saveAs).toHaveBeenCalledWith(nbformat, 'test sh', 'ipynb');
  });
});
