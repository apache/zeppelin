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

import type { ChangeDetectorRef } from '@angular/core';
import type { ActivatedRoute, Router } from '@angular/router';
import { of } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import type { MessageService, TicketService } from '@zeppelin/services';

import { LoginComponent } from './login.component';

describe('LoginComponent socket lifecycle', () => {
  it('retires the previous socket before the login request can rotate the session', () => {
    const close = vi.fn();
    const login = vi.fn(() => of({}));
    const component = new LoginComponent(
      { login } as unknown as TicketService,
      { markForCheck: vi.fn() } as unknown as ChangeDetectorRef,
      { navigateByUrl: vi.fn() } as unknown as Router,
      { queryParams: of({}) } as unknown as ActivatedRoute,
      { close } as unknown as MessageService
    );

    component.userName = 'alice';
    component.password = 'secret';
    component.login();

    expect(close).toHaveBeenCalledOnce();
    expect(login).toHaveBeenCalledExactlyOnceWith('alice', 'secret');
    expect(close.mock.invocationCallOrder[0]).toBeLessThan(login.mock.invocationCallOrder[0]);
  });
});
