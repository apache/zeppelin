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

import { Injectable } from '@angular/core';
import { Router } from '@angular/router';

import { NzModalService } from 'ng-zorro-antd/modal';
import { NzNotificationService } from 'ng-zorro-antd/notification';

import { MessageInterceptor } from '@zeppelin/interfaces';
import { MessageReceiveDataTypeMap, OP, WebSocketMessage } from '@zeppelin/sdk';
import { TicketService } from '@zeppelin/services';

const AUTH_PAIR_TTL_MS = 1000;
const MAX_RECENT_AUTH_GROUPS = 64;

interface RecentAuthGroup {
  requestGroupId: string;
  receivedAt: number;
}

@Injectable()
export class AppMessageInterceptor implements MessageInterceptor {
  private recentAuthGroups: RecentAuthGroup[] = [];
  private prevErrorInfo: string | null = null;
  private sessionLogoutPromptOpen = false;

  constructor(
    private router: Router,
    private nzNotificationService: NzNotificationService,
    private ticketService: TicketService,
    private nzModalService: NzModalService
  ) {}

  connected(): void {
    this.clearRecentAuthGroups();
  }

  received(data: WebSocketMessage<MessageReceiveDataTypeMap>): WebSocketMessage<MessageReceiveDataTypeMap> {
    if (data.op === OP.SESSION_LOGOUT) {
      this.clearRecentAuthGroups();
    }
    if (data.op === OP.NEW_NOTE) {
      const rData = data.data as MessageReceiveDataTypeMap[OP.NEW_NOTE];
      if (rData.note?.id) {
        this.router.navigate(['/notebook', rData.note.id]).then();
      }
    } else if (data.op === OP.AUTH_INFO) {
      const rData = data.data as MessageReceiveDataTypeMap[OP.AUTH_INFO];
      const info = typeof rData.info === 'string' ? rData.info : '';
      if (this.shouldSuppressAuthPair(rData)) {
        return data;
      }
      if (this.ticketService.ticket.roles === '[]') {
        this.nzModalService.confirm({
          nzClosable: false,
          nzMaskClosable: false,
          nzTitle: 'Insufficient privileges',
          nzContent: info
        });
      } else {
        this.nzModalService.create({
          nzClosable: false,
          nzMaskClosable: false,
          nzTitle: 'Insufficient privileges',
          nzContent: info,
          nzOkText: 'Login',
          nzOnOk: () => {
            this.router.navigate(['/login']).then();
          },
          nzOnCancel: () => {
            this.router.navigate(['/']).then();
          }
        });
      }
    } else if (data.op === OP.SESSION_LOGOUT && !this.sessionLogoutPromptOpen) {
      const rData = data.data as MessageReceiveDataTypeMap[OP.SESSION_LOGOUT];
      this.sessionLogoutPromptOpen = true;
      this.nzModalService.create({
        nzClosable: false,
        nzMaskClosable: false,
        nzTitle: 'WebSocket session expired',
        nzContent: rData.info,
        nzOkText: 'Refresh',
        nzCancelText: 'Sign in',
        nzOnOk: () => {
          this.sessionLogoutPromptOpen = false;
          window.location.reload();
        },
        nzOnCancel: () => {
          this.sessionLogoutPromptOpen = false;
          this.router.navigate(['/login']).then();
        }
      });
    } else if (data.op === OP.ERROR_INFO) {
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      const rData = data.data as any as MessageReceiveDataTypeMap[OP.ERROR_INFO];
      const isDuplicateError = this.prevErrorInfo === rData.info;

      if (!isDuplicateError && rData.info) {
        this.nzNotificationService.warning('ERROR', rData.info, {
          nzStyle: { wordWrap: 'break-word', wordBreak: 'break-all' }
        });
        this.prevErrorInfo = rData.info;
      }
      if (isDuplicateError) {
        setTimeout(() => {
          this.prevErrorInfo = null;
        }, 500);
      }
    }
    return data;
  }

  private shouldSuppressAuthPair(data: MessageReceiveDataTypeMap[OP.AUTH_INFO]): boolean {
    const now = Date.now();
    this.recentAuthGroups = this.recentAuthGroups.filter(entry => now - entry.receivedAt < AUTH_PAIR_TTL_MS);

    const info = typeof data.info === 'string' ? data.info.trim() : '';
    const noteId = typeof data.noteId === 'string' ? data.noteId.trim() : '';
    const requestGroupId = typeof data.requestGroupId === 'string' ? data.requestGroupId.trim() : '';
    const requestOp = data.requestOp;
    if (
      info === '' ||
      noteId === '' ||
      requestGroupId === '' ||
      (requestOp !== OP.GET_NOTE && requestOp !== OP.NOTE_REVISION && requestOp !== OP.LIST_REVISION_HISTORY)
    ) {
      return false;
    }
    if (this.recentAuthGroups.some(entry => entry.requestGroupId === requestGroupId)) {
      return true;
    }
    if (this.recentAuthGroups.length >= MAX_RECENT_AUTH_GROUPS) {
      this.recentAuthGroups.shift();
    }
    this.recentAuthGroups.push({ receivedAt: now, requestGroupId });
    return false;
  }

  private clearRecentAuthGroups(): void {
    this.recentAuthGroups = [];
  }
}
