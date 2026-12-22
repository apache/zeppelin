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
import { filter, take, takeUntil } from 'rxjs/operators';

import { OP } from '@zeppelin/sdk';
import { MessageService, TicketService } from '@zeppelin/services';

import { OfflineDraftConflictComponent } from './offline-draft-conflict.component';

@Injectable({ providedIn: 'root' })
export class OfflineParagraphDraftService {
  private readonly messages = inject(MessageService);
  private readonly modals = inject(NzModalService);
  private readonly logout = inject(TicketService).logout$.pipe(filter(Boolean));

  confirmQueuedSave({ id, name }: { id: string; name: string }, paragraphId: string, draft: string): void {
    // Replay sends the commit before the socket joins the note, so the broadcast cannot confirm it.
    // Queue a direct read next, and keep the draft even if its originating editor is destroyed.
    const readId = this.messages.getParagraph(paragraphId, id);
    this.messages
      .receiveEnvelope(OP.PARAGRAPH)
      .pipe(
        filter(message => message.msgId === readId),
        take(1),
        takeUntil(this.logout)
      )
      .subscribe(({ data }) => {
        if (data?.paragraph.text !== draft) {
          this.showConflict(name, draft);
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
