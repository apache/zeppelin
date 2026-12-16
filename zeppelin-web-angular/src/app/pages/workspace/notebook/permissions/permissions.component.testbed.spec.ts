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

import { NO_ERRORS_SCHEMA, provideZoneChangeDetection } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { FormsModule } from '@angular/forms';
import { NzMessageService } from 'ng-zorro-antd/message';
import { NzModalService } from 'ng-zorro-antd/modal';
import { NzSelectModule } from 'ng-zorro-antd/select';
import { of } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import { SecurityService, TicketService } from '@zeppelin/services';

import { NotebookPermissionsComponent } from './permissions.component';
import template from './permissions.component.html?raw';

describe('Notebook permissions (TestBed)', () => {
  it('shows the saved owner immediately after cancelling the empty Owners confirmation', async () => {
    const create = vi.fn<(options: { nzOnCancel: () => void }) => void>();
    const setPermissions = vi.fn();
    await TestBed.configureTestingModule({
      declarations: [NotebookPermissionsComponent],
      imports: [FormsModule, NzSelectModule],
      providers: [
        provideZoneChangeDetection(),
        { provide: SecurityService, useValue: { setPermissions, searchUsers: () => of({ users: [], roles: [] }) } },
        { provide: TicketService, useValue: { ticket: { principal: 'alice' } } },
        { provide: NzMessageService, useValue: {} },
        { provide: NzModalService, useValue: { create } }
      ],
      schemas: [NO_ERRORS_SCHEMA]
    })
      .overrideComponent(NotebookPermissionsComponent, {
        set: { template, templateUrl: undefined, styles: [], styleUrls: [] }
      })
      .compileComponents();

    const fixture = TestBed.createComponent(NotebookPermissionsComponent);
    fixture.componentRef.setInput('permissions', { owners: ['alice'], writers: [], readers: [], runners: [] });
    fixture.autoDetectChanges();
    await fixture.whenStable();
    const owners = fixture.nativeElement.querySelector('nz-select[name="owners"]') as HTMLElement;
    expect(owners.textContent).toContain('alice');

    owners.querySelector<HTMLElement>('.ant-select-selection-item-remove')!.click();
    await fixture.whenStable();
    expect(owners.textContent).not.toContain('alice');

    fixture.componentInstance.savePermissions();
    create.mock.calls[0][0].nzOnCancel();
    await fixture.whenStable();

    expect(owners.textContent).toContain('alice');
    expect(setPermissions).not.toHaveBeenCalled();
  });
});
