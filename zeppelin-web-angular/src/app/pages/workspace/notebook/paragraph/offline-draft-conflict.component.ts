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

import { ChangeDetectionStrategy, Component, ElementRef, inject, viewChild } from '@angular/core';
import { NzInputModule } from 'ng-zorro-antd/input';
import { NZ_MODAL_DATA } from 'ng-zorro-antd/modal';

@Component({
  selector: 'zeppelin-offline-draft-conflict',
  imports: [NzInputModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <p>
      The server has a different version of this paragraph in
      <strong>{{ conflict.noteName }}</strong>
      . Copy your draft before discarding it.
    </p>
    <textarea #draftField nz-input aria-label="Offline draft" rows="8" readonly [value]="conflict.draft"></textarea>
  `
})
export class OfflineDraftConflictComponent {
  readonly conflict = inject<{ noteName: string; draft: string }>(NZ_MODAL_DATA);
  private readonly draftField = viewChild.required<ElementRef<HTMLTextAreaElement>>('draftField');

  focusDraft(): void {
    this.draftField().nativeElement.focus();
  }
}
