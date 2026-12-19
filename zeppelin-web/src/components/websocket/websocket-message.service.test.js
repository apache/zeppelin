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

describe('Service: websocketMsgSrv', function() {
  let sent;
  let websocketMsgSrv;

  beforeEach(angular.mock.module('zeppelinWebApp', function($provide) {
    sent = [];
    $provide.value('websocketEvents', {
      sendNewEvent: function(event) {
        event.msgId = 'assigned-' + (sent.length + 1);
        sent.push(event);
        return 'transport-return';
      },
    });
  }));

  beforeEach(inject(function(_websocketMsgSrv_) {
    websocketMsgSrv = _websocketMsgSrv_;
  }));

  it('returns the synchronously assigned GET_NOTE msgId', function() {
    expect(websocketMsgSrv.getNote('note-1')).toBe('assigned-1');
    expect(sent[0]).toEqual({
      op: 'GET_NOTE',
      msgId: 'assigned-1',
      data: {id: 'note-1'},
    });
  });

  it('returns the synchronously assigned NOTE_REVISION msgId', function() {
    expect(websocketMsgSrv.getNoteByRevision('note-1', 'revision-1')).toBe('assigned-1');
    expect(sent[0]).toEqual({
      op: 'NOTE_REVISION',
      msgId: 'assigned-1',
      data: {noteId: 'note-1', revisionId: 'revision-1'},
    });
  });

  it('adds request groups to live-note and revision-view history requests', function() {
    websocketMsgSrv.listRevisionHistory('live-note', 'get-note-msg');
    websocketMsgSrv.listRevisionHistory('revision-note', 'revision-msg');

    expect(sent.map(function(event) {
      return event.data;
    })).toEqual([
      {noteId: 'live-note', requestGroupId: 'get-note-msg'},
      {noteId: 'revision-note', requestGroupId: 'revision-msg'},
    ]);
  });
});
