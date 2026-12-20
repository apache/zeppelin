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

import { HttpClient } from '@angular/common/http';
import { Injectable } from '@angular/core';

import {
  CreateInterpreterRepositoryForm,
  Interpreter,
  InterpreterMap,
  InterpreterPropertyTypes,
  InterpreterRepository,
  InterpreterSettingRequest
} from '@zeppelin/interfaces';
import { BaseRest } from './base-rest';
import { BaseUrlService } from './base-url.service';

type InterpreterRestartResponse = { status: 'OK' };

@Injectable({
  providedIn: 'root'
})
export class InterpreterService extends BaseRest {
  constructor(
    private http: HttpClient,
    baseUrlService: BaseUrlService
  ) {
    super(baseUrlService);
  }

  getRepositories() {
    return this.http.get<InterpreterRepository[]>(this.restUrl`/interpreter/repository`);
  }

  addRepository(repo: CreateInterpreterRepositoryForm) {
    return this.http.post(this.restUrl`/interpreter/repository`, repo);
  }

  removeRepository(repoId: string) {
    return this.http.delete(this.restUrl`/interpreter/repository/${repoId}`);
  }

  getInterpretersSetting() {
    return this.http.get<Interpreter[]>(this.restUrl`/interpreter/setting`);
  }

  getAvailableInterpreters() {
    return this.http.get<InterpreterMap>(this.restUrl`/interpreter`);
  }

  getAvailableInterpreterPropertyTypes() {
    return this.http.get<InterpreterPropertyTypes[]>(this.restUrl`/interpreter/property/types`);
  }

  addInterpreterSetting(setting: InterpreterSettingRequest) {
    return this.http.post<Interpreter>(this.restUrl`/interpreter/setting`, setting);
  }

  updateInterpreter(setting: InterpreterSettingRequest) {
    // PUT only accepts option/properties/dependencies; name is used as the path id
    // and group is immutable after creation (see UpdateInterpreterSettingRequest.java).
    const { option, properties, dependencies } = setting;
    return this.http.put<Interpreter>(this.restUrl`/interpreter/setting/${setting.name}`, {
      option,
      properties,
      dependencies
    });
  }

  restartInterpreter(interpreterId: string, noteId: string) {
    return this.http.put<InterpreterRestartResponse>(this.restUrl`/interpreter/setting/restart/${interpreterId}`, {
      noteId
    });
  }

  removeInterpreterSetting(settingId: string) {
    return this.http.delete(this.restUrl`/interpreter/setting/${settingId}`);
  }

  restartInterpreterSetting(settingId: string) {
    return this.http.put<InterpreterRestartResponse>(this.restUrl`/interpreter/restart/${settingId}`, null);
  }
}
