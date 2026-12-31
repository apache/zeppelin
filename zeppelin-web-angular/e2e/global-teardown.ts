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

import type { FullConfig } from '@playwright/test';
import { cleanupTestNotebooks } from './cleanup-util';
import { LoginTestUtil } from './models/login-page.util';

const globalTeardown = async ({ projects }: FullConfig) => {
  LoginTestUtil.resetCache();

  // The frontend workflow removes its disposable directory. Standalone e2e:ci has no such cleanup.
  if (process.env.CI && process.env.ZEPPELIN_E2E_TEST_NOTEBOOK_DIR) return;

  const browser = projects.find(project => project.use.storageState);
  await cleanupTestNotebooks(browser?.use.storageState);
};

export default globalTeardown;
