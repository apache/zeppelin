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

import { provideZoneChangeDetection } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';

import { ShortcutComponent } from './shortcut.component';
import template from './shortcut.component.html?raw';

describe('ShortcutComponent accessibility', () => {
  it('exposes the shortcut table inside the host dialog', async () => {
    await TestBed.configureTestingModule({
      declarations: [ShortcutComponent],
      providers: [provideZoneChangeDetection()]
    })
      .overrideComponent(ShortcutComponent, {
        set: { template, templateUrl: undefined }
      })
      .compileComponents();
    const fixture = TestBed.createComponent(ShortcutComponent);
    fixture.detectChanges();
    const table = (fixture.nativeElement as HTMLElement).querySelector('table')!;
    expect(table.closest('[aria-hidden="true"]')).toBeNull();
    expect(table.closest('[role="dialog"]')).toBeNull();
  });
});
