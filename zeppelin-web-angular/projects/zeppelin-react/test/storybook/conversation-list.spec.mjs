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

import { expect, test } from '@playwright/test';

test('a conversation title fits at the same width before and after resizing', async ({ page }) => {
  await page.goto('/iframe.html?id=assistant-conversationlist--today-and-earlier&viewMode=story');
  const list = page.getByRole('region', { name: 'Conversations', exact: true });
  const title = 'Draft a query for monthly orders';
  const conversation = list.getByRole('button', { name: title, exact: true });
  const expand = list.getByRole('button', { name: `Show full title for ${title}` });
  const collapse = list.getByRole('button', { name: `Collapse title for ${title}` });
  const resize = width => list.evaluate((element, px) => (element.style.width = `${px}px`), width);

  await expect(conversation).toBeVisible();
  await page.evaluate(() => document.fonts.ready);
  // Leave less than one button's width to spare, using the browser's actual text metrics.
  const fittingWidth = await list.getByText(title, { exact: true }).evaluate(element => {
    const range = document.createRange();
    range.selectNodeContents(element);
    return (
      Math.ceil(element.closest('section').clientWidth - element.clientWidth + range.getBoundingClientRect().width) + 4
    );
  });

  await resize(fittingWidth);
  await expect(expand).toHaveCount(0);
  await resize(fittingWidth - 40);
  await expect(expand).toBeVisible();
  await resize(fittingWidth);
  await expect(expand).toHaveCount(0);

  await resize(fittingWidth - 40);
  await expand.press('Enter');
  await expect(collapse).toBeFocused();
  await resize(fittingWidth);
  await collapse.press('Enter');
  await expect(conversation).toBeFocused();
  await expect(conversation).toHaveAttribute('aria-current', 'false');
  await expect(expand).toHaveCount(0);
});
