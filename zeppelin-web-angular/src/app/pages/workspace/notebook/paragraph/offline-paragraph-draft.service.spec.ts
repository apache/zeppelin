/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { TestBed } from '@angular/core/testing';
import { NzModalService } from 'ng-zorro-antd/modal';
import { NEVER, Subject } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { MessageService, TicketService } from '@zeppelin/services';

import { OfflineParagraphDraftService } from './offline-paragraph-draft.service';

const note = { id: 'note', name: 'Notebook' };
const setup = () => {
  const opened = new Subject<void>();
  const replies = new Subject<{ msgId: string; data?: { text: string } }>();
  const logout$ = new Subject<boolean>();
  let request = 0;
  const send = vi.fn(() => String(++request));
  const drafts: string[] = [];
  TestBed.configureTestingModule({
    providers: [
      { provide: MessageService, useValue: { opened: () => opened, receiveEnvelope: () => replies, send } },
      { provide: TicketService, useValue: { logout$ } },
      {
        provide: NzModalService,
        useValue: {
          create: ({ nzData }: { nzData: { draft: string } }) => {
            drafts.push(nzData.draft);
            return {
              getElement: () => document.createElement('div'),
              afterOpen: NEVER,
              afterClose: NEVER,
              close: vi.fn()
            };
          }
        }
      }
    ]
  });
  return { service: TestBed.inject(OfflineParagraphDraftService), opened, replies, logout$, drafts, send };
};

describe('OfflineParagraphDraftService', () => {
  afterEach(() => TestBed.resetTestingModule());

  it('confirms only the final edit in a single replay batch', () => {
    const { service, opened, replies, logout$, drafts, send } = setup();
    service.confirmQueuedSave(note, 'paragraph', 'first edit');
    service.confirmQueuedSave(note, 'paragraph', 'last edit');
    opened.next();
    replies.next({ msgId: '1', data: { text: 'last edit' } });
    opened.next();
    expect(drafts).toEqual([]);
    expect(send).toHaveBeenCalledTimes(1);
    logout$.next(true);
  });

  it('keeps a conflicting draft if another batch saves before its reply arrives', () => {
    const { service, opened, replies, logout$, drafts } = setup();
    service.confirmQueuedSave(note, 'paragraph', 'rejected draft');
    opened.next(); // The first socket disappears without delivering reply 1.
    service.confirmQueuedSave(note, 'paragraph', 'new draft');
    opened.next();
    replies.next({ msgId: '3', data: { text: 'new draft' } });
    expect(drafts).toEqual([]);
    replies.next({ msgId: '2', data: { text: 'new draft' } });
    expect(drafts).toEqual(['rejected draft']);
    logout$.next(true);
  });

  it('makes an unavailable paragraph draft copyable without retrying indefinitely', () => {
    const { service, opened, replies, logout$, drafts, send } = setup();
    service.confirmQueuedSave(note, 'paragraph', 'draft from deleted paragraph');
    opened.next();
    replies.next({ msgId: '1' });
    opened.next();
    expect(drafts).toEqual(['draft from deleted paragraph']);
    expect(send).toHaveBeenCalledTimes(1);
    logout$.next(true);
  });
});
