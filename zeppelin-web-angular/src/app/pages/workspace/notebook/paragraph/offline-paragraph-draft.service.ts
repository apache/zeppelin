/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { inject, Injectable } from '@angular/core';
import { NzModalService } from 'ng-zorro-antd/modal';
import { filter, finalize, switchMap, take, takeUntil } from 'rxjs/operators';

import { OP } from '@zeppelin/sdk';
import { MessageService, TicketService } from '@zeppelin/services';

import { OfflineDraftConflictComponent } from './offline-draft-conflict.component';

@Injectable({ providedIn: 'root' })
export class OfflineParagraphDraftService {
  private readonly messages = inject(MessageService);
  private readonly modals = inject(NzModalService);
  private readonly logout = inject(TicketService).logout$.pipe(filter(Boolean));
  private readonly queuedDrafts = new Map<string, { text: string }>();

  confirmQueuedSave({ id, name }: { id: string; name: string }, paragraphId: string, draft: string): void {
    const key = JSON.stringify([id, paragraphId]);
    const existing = this.queuedDrafts.get(key);
    if (existing) {
      existing.text = draft;
      return;
    }

    const pending = { text: draft };
    this.queuedDrafts.set(key, pending);
    this.messages
      .opened()
      .pipe(
        // The complete replay precedes opened(), including any Run that persists the same draft.
        switchMap(() => {
          // A subsequent disconnect starts a new batch, even if this reply never arrived.
          if (this.queuedDrafts.get(key) === pending) this.queuedDrafts.delete(key);
          const readId = this.messages.send(OP.GET_PARAGRAPH, { id: paragraphId, noteId: id, textOnly: true });
          return this.messages.receiveEnvelope(OP.GET_PARAGRAPH).pipe(filter(message => message.msgId === readId));
        }),
        take(1),
        takeUntil(this.logout),
        finalize(() => {
          if (this.queuedDrafts.get(key) === pending) this.queuedDrafts.delete(key);
        })
      )
      .subscribe(({ data }) => {
        if (data?.text !== pending.text) {
          this.showConflict(name, pending.text);
        }
      });
  }

  private showConflict(noteName: string, draft: string): void {
    const title = 'Offline draft was not saved';
    const modal = this.modals.create({
      nzTitle: title,
      nzContent: OfflineDraftConflictComponent,
      nzData: { noteName, draft },
      nzOkText: 'Discard draft',
      nzCancelText: null,
      nzAutofocus: null,
      nzMaskClosable: false,
      nzKeyboard: false,
      nzClosable: false,
      nzCloseOnNavigation: false
    });
    modal.getElement().setAttribute('aria-label', title);
    modal.afterOpen.pipe(take(1)).subscribe(() => modal.getContentComponent().focusDraft());
    this.logout.pipe(take(1), takeUntil(modal.afterClose)).subscribe(() => modal.close());
  }
}
