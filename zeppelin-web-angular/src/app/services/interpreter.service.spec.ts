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

import { EMPTY } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import { InterpreterService } from './interpreter.service';

const createService = () => {
  const http = { put: vi.fn(() => EMPTY) };
  const baseUrl = { getRestApiBase: () => '/api' };
  return { service: new InterpreterService(http as never, baseUrl as never), http };
};

describe('InterpreterService restart endpoints', () => {
  it('uses the note-scoped endpoint with a note id', () => {
    const { service, http } = createService();

    service.restartInterpreter('setting-id', 'note-id');

    expect(http.put).toHaveBeenCalledWith('/api/interpreter/setting/restart/setting-id', {
      noteId: 'note-id'
    });
  });

  it('uses the Shiro-controlled global endpoint from interpreter settings', () => {
    const { service, http } = createService();

    service.restartInterpreterSetting('setting-id');

    expect(http.put).toHaveBeenCalledWith('/api/interpreter/restart/setting-id', null);
  });
});
