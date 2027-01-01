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
import { AssistantConversationWireMock } from '../../../models/assistant-conversation-page.util';
import { NotebookAssistantPage } from '../../../models/notebook-assistant-page';
import { addPageAnnotationBeforeEach, createTestNotebook, PAGES, waitForZeppelinReady } from '../../../utils';

test.describe('Notebook AI Assistant conversations over REST and WebSocket', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK_ASSISTANT);

  let assistant: NotebookAssistantPage;
  let wire: AssistantConversationWireMock;
  let noteId: string | undefined;

  test.beforeEach(async ({ page }) => {
    noteId = undefined;
    assistant = new NotebookAssistantPage(page);
    wire = await AssistantConversationWireMock.install(page);

    await page.goto('/#/');
    await waitForZeppelinReady(page);
    ({ noteId } = await createTestNotebook(page));
    wire.useNote(noteId);

    await page.goto(`/#/notebook/${noteId}?reactAssistant=true`);
    await waitForZeppelinReady(page);
    await assistant.toggleButton.click();
    await expect(assistant.question).toBeEditable();
    await expect
      .poll(() => wire.restRequests)
      .toContainEqual({ method: 'GET', path: `/api/notes/${noteId}/conversations` });
  });

  test.afterEach(async ({ page }) => {
    if (noteId) {
      const response = await page.request.delete(`/api/notebook/${noteId}`);
      expect(response.ok(), 'Delete the disposable notebook').toBe(true);
    }
  });

  test('streams a new answer without remounting on completion and restores its saved history', async () => {
    const question = 'Explain the revenue results for this new conversation.';

    await assistant.sendQuestion(question);
    await expect.poll(() => wire.sent).toEqual([{ noteId, conversationId: 'c-created-1', content: question }]);
    expect(wire.restRequests).toContainEqual({
      method: 'POST',
      path: `/api/notes/${noteId}/conversations`,
      body: { title: question }
    });

    const answer = assistant.messages.getByRole('article', { name: 'Assistant answer', exact: true });
    await expect(answer).toHaveAttribute('aria-busy', 'true');
    await expect(answer).toContainText('I checked');
    const original = await answer.elementHandle();
    expect(original).not.toBeNull();
    wire.completeRun(0);

    await expect(answer.getByRole('table')).toBeVisible();
    await expect(answer).not.toHaveAttribute('aria-busy', 'true');
    await expect(assistant.question).toBeEditable();
    await expect(assistant.messages).not.toHaveAttribute('aria-busy', 'true');
    expect(await original!.evaluate(element => element.isConnected)).toBe(true);
    await expect(assistant.messages.getByRole('article', { name: 'Your question', exact: true })).toContainText(
      question
    );
    await expect(answer).toHaveCount(1);

    const previousHistoryReads = wire.historyRequests.length;
    await assistant.closeButton.click();
    await expect(assistant.panel).toBeHidden();
    await assistant.toggleButton.click();
    await assistant.selectConversation(question);
    await expect.poll(() => wire.historyRequests.length).toBeGreaterThan(previousHistoryReads);
    expect(wire.historyRequests).toContainEqual({ conversationId: 'c-created-1', cursor: null, limit: 50 });

    await expect(assistant.messages).not.toHaveAttribute('aria-busy', 'true');
    await expect(assistant.messages.getByRole('article', { name: 'Your question', exact: true })).toContainText(
      question
    );
    await expect(answer).toHaveCount(1);
    await expect(answer.getByRole('table')).toBeVisible();
  });

  test('keeps Send reachable on a short viewport and only refocuses the composer on submission', async ({ page }) => {
    const viewport = { width: 1000, height: 300 };
    await page.setViewportSize(viewport);
    const { panel, question, sendButton, messages } = assistant;
    const conversation = panel.getByRole('region', { name: 'Assistant conversation panel' });
    const initialLines = Array.from({ length: 6 }, (_, index) => `Question line ${index + 1}`).join('\n');
    const lastLine = 'Question line 7';
    const multilineQuestion = `${initialLines}\n${lastLine}`;

    await question.fill(initialLines);
    await question.press('Shift+Enter');
    await page.keyboard.insertText(lastLine);
    await expect(question).toHaveValue(multilineQuestion);
    await expect
      .poll(() =>
        question.evaluate(element => ({
          overflowing: element.clientHeight > 0 && element.scrollHeight > element.clientHeight,
          overflowY: getComputedStyle(element).overflowY
        }))
      )
      .toEqual({ overflowing: true, overflowY: 'auto' });
    await expect.poll(() => question.evaluate(element => element.scrollTop)).toBeGreaterThan(0);

    // Playwright's visibility check alone also passes for a button clipped by an overflow:hidden ancestor.
    await expect
      .poll(
        async () => {
          const [button, sidebar, section] = await Promise.all([
            sendButton.boundingBox(),
            panel.boundingBox(),
            conversation.boundingBox()
          ]);
          if (!button || !sidebar || !section) return false;
          return [{ x: 0, y: 0, ...viewport }, sidebar, section].every(
            bounds =>
              button.x >= bounds.x &&
              button.y >= bounds.y &&
              button.x + button.width <= bounds.x + bounds.width &&
              button.y + button.height <= bounds.y + bounds.height
          );
        },
        { message: 'Send fits fully within the viewport and both clipped Assistant containers' }
      )
      .toBe(true);

    await page.keyboard.press('Tab');
    await expect(sendButton).toBeFocused();
    await sendButton.click();
    await expect(question).toBeFocused();
    const firstSend = { noteId, conversationId: 'c-created-1', content: multilineQuestion };
    await expect.poll(() => wire.sent).toEqual([firstSend]);
    await expect(question).not.toBeEditable();
    await question.press('Enter');
    wire.completeRun(0);
    await expect(question).toBeEditable();

    const followUp = 'Show the regional breakdown.';
    await question.fill(followUp);
    await question.press('Enter');
    await expect(question).toBeFocused();
    const expectedSends = [firstSend, { ...firstSend, content: followUp }];
    await expect.poll(() => wire.sent).toEqual(expectedSends);

    const notebookControl = page.getByRole('button', { name: 'Toggle Table of Contents' });
    await notebookControl.focus();
    await expect(notebookControl).toBeFocused();
    const delta = 'The results are grouped by region.';
    wire.appendRunDelta(1, ` ${delta}`);
    const answer = messages.getByRole('article', { name: 'Assistant answer', exact: true }).filter({ hasText: delta });
    await expect(answer).toHaveAttribute('aria-busy', 'true');
    await expect(notebookControl).toBeFocused();

    wire.completeRun(1);
    await expect(answer.getByRole('table')).toBeVisible();
    await expect(answer).not.toHaveAttribute('aria-busy', 'true');
    await expect(question).toBeEditable();
    await expect(notebookControl).toBeFocused();
    expect(wire.sent).toEqual(expectedSends);
  });

  test('keeps B draft and results separate when switching away from an active A run', async () => {
    const aQuestion = 'Compare revenue for conversation A.';
    const bQuestion = 'Summarize the regions for conversation B.';
    const summary = 'This notebook compares monthly revenue across regions.';

    await assistant.selectConversation('Notebook summary');
    await expect(assistant.messages).toContainText(summary);
    await assistant.question.fill(bQuestion);
    await assistant.selectConversation('Revenue analysis');
    await expect(assistant.question).toBeEditable();

    await assistant.sendQuestion(aQuestion);
    await expect.poll(() => wire.sent).toEqual([{ noteId, conversationId: 'c1', content: aQuestion }]);

    await expect(
      assistant.messages.getByRole('article', { name: 'Assistant answer', exact: true }).last()
    ).toHaveAttribute('aria-busy', 'true');

    await assistant.selectConversation('Notebook summary');
    await expect(assistant.question).toHaveValue(bQuestion);
    await expect(assistant.question).toBeEditable();
    await expect(assistant.messages).toContainText(summary);
    await expect(assistant.messages).not.toContainText(aQuestion);

    await assistant.sendButton.click();
    const bAnswer = assistant.messages.getByRole('article', { name: 'Assistant answer', exact: true }).last();

    await expect
      .poll(() => wire.sent)
      .toEqual([
        { noteId, conversationId: 'c1', content: aQuestion },
        { noteId, conversationId: 'c2', content: bQuestion }
      ]);
    await expect(bAnswer).toHaveAttribute('aria-busy', 'true');
    wire.completeRun(1);
    await expect(bAnswer.getByRole('table')).toBeVisible();
    await expect(bAnswer.getByRole('table')).toContainText('Strongest regional growth');
    await expect(bAnswer).not.toHaveAttribute('aria-busy', 'true');
    await expect(assistant.question).toBeEditable();
    await expect(assistant.messages).not.toHaveAttribute('aria-busy', 'true');
    await expect(assistant.messages.getByText(bQuestion, { exact: true })).toHaveCount(1);
    await expect(assistant.messages).toContainText(summary);
    await expect(assistant.messages).not.toContainText(aQuestion);

    await assistant.question.fill('Keep this next B draft.');
    wire.completeRun(0);
    await expect(bAnswer.getByRole('table')).not.toContainText('118');

    await assistant.selectConversation('Revenue analysis');
    await expect(assistant.messages.getByText(aQuestion, { exact: true })).toHaveCount(1);
    await expect(assistant.messages.getByRole('table')).toHaveCount(1);
    await expect(assistant.messages.getByRole('table')).toContainText('118');
    await expect(assistant.messages).not.toContainText('Strongest regional growth');
    await expect(assistant.question).toBeEditable();
    await expect(assistant.messages).not.toContainText(bQuestion);

    await assistant.selectConversation('Notebook summary');

    await expect(assistant.question).toHaveValue('Keep this next B draft.');
    await expect(assistant.messages.getByText(bQuestion, { exact: true })).toHaveCount(1);
    await expect(assistant.messages.getByRole('table')).toHaveCount(1);
    await expect(assistant.messages.getByRole('table')).toContainText('Strongest regional growth');
    await expect(assistant.messages.getByRole('table')).not.toContainText('118');
    await expect(assistant.messages).toContainText(summary);
  });

  const distanceFromBottom = () =>
    assistant.messages.evaluate(element => element.scrollHeight - element.clientHeight - element.scrollTop);
  const sections = Array.from(
    { length: 24 },
    (_, index) => `Revenue section ${index + 1}: compare order volume and average order value for every region.`
  );
  sections[7] += ` ${Array.from({ length: 14 }, (_, index) => `Use reporting period ${index + 1} for comparison.`).join(
    ' '
  )}`;

  const streamRevenue = async (reference?: string) => {
    await assistant.selectConversation('Revenue analysis');
    await assistant.sendQuestion('Give me a detailed regional revenue analysis.');
    await expect.poll(() => wire.sent.length).toBe(1);
    const paragraphs = reference
      ? sections.map((text, index) => (index <= 7 ? `${reference} ${text}` : text))
      : sections;
    wire.appendRunDelta(0, `\n\n${paragraphs.join('\n\n')}`);
    const passage = assistant.messages.getByText(paragraphs[7], { exact: true });
    await expect(passage).toBeAttached();
    await expect.poll(distanceFromBottom).toBeLessThanOrEqual(1);
    return passage;
  };

  const sendWhileAway = async (delta: string, marker: string) => {
    wire.appendRunDelta(0, delta);
    wire.appendRunDelta(1, `\n\n${marker}`);
    await expect(assistant.messages.getByText(marker, { exact: true })).toBeVisible();
    await assistant.selectConversation('Revenue analysis');
  };

  test('resumes following an active answer after switching away and back', async ({ page }) => {
    await streamRevenue();
    await assistant.selectConversation('Notebook summary');
    await assistant.sendQuestion('Keep the summary selected while the revenue answer streams.');
    await expect.poll(() => wire.sent.length).toBe(2);
    const whileAway = 'Revenue arrived while the summary conversation was open.';
    await sendWhileAway(`\n\n${whileAway}`, 'Summary advanced while revenue was in the background.');
    await expect(assistant.messages.getByText(whileAway, { exact: true })).toBeInViewport();
    await expect.poll(distanceFromBottom).toBeLessThanOrEqual(1);

    const afterReturn = 'Revenue continued after returning to the active answer.';
    wire.appendRunDelta(0, `\n\n${afterReturn}`);
    await expect(assistant.messages.getByText(afterReturn, { exact: true })).toBeInViewport();
    await expect.poll(distanceFromBottom).toBeLessThanOrEqual(1);
    await expect(page.getByRole('button', { name: 'Jump to latest', exact: true })).not.toBeVisible();
  });

  test('keeps the reading position when wheeling up during streaming', async ({ page }, testInfo) => {
    await streamRevenue();
    const messages = assistant.messages;
    const scrollTop = () => messages.evaluate(element => element.scrollTop);
    const bottom = await scrollTop();
    const duringWheel = 'Europe: new revenue figures arrived during the wheel gesture.';
    await page.exposeFunction('streamRevenueOnWheel', () => wire.appendRunDelta(0, `\n\n${duringWheel}`));
    await messages.hover();
    const timeline = await messages.evaluateHandle((element, marker) => {
      const events: Array<Record<string, unknown>> = [];
      const start = performance.now();
      const record = (event: string, details?: Record<string, unknown>) => {
        if (events.length >= 100) return;
        events.push({
          event,
          ms: Math.round(performance.now() - start),
          top: element.scrollTop,
          bottom: element.scrollHeight - element.clientHeight,
          ...details
        });
      };
      const scrollTop = Object.getOwnPropertyDescriptor(Element.prototype, 'scrollTop')!;
      Object.defineProperty(element, 'scrollTop', {
        configurable: true,
        get: scrollTop.get,
        set(value: number) {
          record('scrollTop write', { value, stack: new Error().stack });
          scrollTop.set!.call(this, value);
        }
      });
      const streamRevenue = 'streamRevenueOnWheel' in window && window.streamRevenueOnWheel;
      if (typeof streamRevenue !== 'function') throw new Error('Missing wheel stream binding');
      record('before wheel');
      element.addEventListener(
        'wheel',
        event => {
          if (!(event instanceof WheelEvent)) return;
          record('wheel', { deltaY: event.deltaY, deltaMode: event.deltaMode, trusted: event.isTrusted });
          void streamRevenue();
        },
        { once: true }
      );
      element.addEventListener('scroll', () => record('scroll'), { passive: true });
      const observer = new MutationObserver(() => {
        if (!element.textContent?.includes(marker)) return;
        record('first delta rendered');
        observer.disconnect();
      });
      observer.observe(element, { childList: true, subtree: true, characterData: true });
      return events;
    }, duringWheel);

    try {
      await page.mouse.wheel(0, -480);
      await expect(messages.getByText(duringWheel, { exact: true })).toBeAttached();
      await expect.poll(scrollTop).toBeLessThan(bottom - 80);

      const readingTop = await scrollTop();
      const later = 'Americas: another update arrived while reading above the latest answer.';
      wire.appendRunDelta(0, `\n\n${later}`);
      const update = messages.getByText(later, { exact: true });
      await expect(update).toBeAttached();
      await expect(update).not.toBeInViewport();
      await expect(page.getByRole('button', { name: 'Jump to latest', exact: true })).toBeVisible();
      // Native wheel scrolling may still be moving up, but the stream must not move the view down.
      await expect.poll(scrollTop).toBeLessThanOrEqual(readingTop + 1);
    } finally {
      const events = await timeline.jsonValue();
      await testInfo.attach('assistant-wheel-timeline', {
        body: JSON.stringify(events, null, 2),
        contentType: 'application/json'
      });
      await timeline.dispose();
    }
  });

  test('keeps the centered Jump action over the viewport and resumes following on Enter', async ({ page }) => {
    const jump = page.getByRole('button', { name: 'Jump to latest', exact: true });
    const passage = await streamRevenue();
    const original = (await assistant.messages.boundingBox())!;
    const passageOffset = () =>
      assistant.measurePassage(
        passage,
        ({ element, viewport }) => element.getBoundingClientRect().top - viewport.getBoundingClientRect().top,
        undefined
      );
    await assistant.measurePassage(
      passage,
      async ({ element, viewport }) => {
        const { promise, resolve } = Promise.withResolvers<void>();
        viewport.addEventListener('scroll', () => resolve(), { once: true });
        viewport.scrollTop += element.getBoundingClientRect().top - viewport.getBoundingClientRect().top + 4;
        await promise;
      },
      undefined
    );
    const offset = await passageOffset();
    expect(await distanceFromBottom()).toBeGreaterThan(48);
    await expect(jump).not.toBeVisible();

    await assistant.question.focus();
    const newText = 'Europe: new answer text arrives while I read an earlier passage.';
    wire.appendRunDelta(0, `\n\n${newText}`);
    const paragraph = assistant.messages.getByText(newText, { exact: true });
    await expect(paragraph).toBeAttached();
    await expect(paragraph).not.toBeInViewport();
    await expect(jump).toBeVisible();
    await expect(assistant.question).toBeFocused();
    await assistant.messages.focus();
    await expect(jump).toHaveCSS('opacity', '1');
    await expect(jump).toHaveCSS('pointer-events', 'auto');
    await assistant.question.focus();
    await expect.poll(() => passageOffset().then(top => Math.abs(top - offset))).toBeLessThanOrEqual(1);
    const button = (await jump.boundingBox())!;
    const viewport = (await assistant.messages.boundingBox())!;
    expect(Math.abs(viewport.height - original.height)).toBeLessThanOrEqual(1);
    expect(Math.abs(button.x + button.width / 2 - viewport.x - viewport.width / 2)).toBeLessThanOrEqual(2);
    const sidesOpen = await assistant.messages.evaluate((element, button) => {
      const { x, width } = element.getBoundingClientRect();
      const y = button.y + button.height / 2;
      return [0.2, 0.8].every(fraction => element.contains(document.elementFromPoint(x + width * fraction, y)));
    }, button);
    expect(sidesOpen).toBe(true);

    const clipped = await assistant.measurePassage(
      paragraph,
      async ({ element, viewport }) => {
        const text = element.lastChild as Text;
        const range = document.createRange();
        range.setStart(text, text.length - 1);
        range.setEnd(text, text.length);
        const bottom = viewport.getBoundingClientRect().top + viewport.clientHeight;
        const { promise, resolve } = Promise.withResolvers<void>();
        viewport.addEventListener('scroll', () => resolve(), { once: true });
        viewport.scrollTop += range.getBoundingClientRect().bottom - bottom - 4;
        await promise;
        return range.getBoundingClientRect().bottom - bottom;
      },
      undefined
    );
    expect(clipped).toBeGreaterThan(1);
    expect(await distanceFromBottom()).toBeLessThanOrEqual(48);
    await expect(jump).toBeVisible();

    await page.keyboard.press('Shift+Tab');
    await expect(jump).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(jump).not.toBeVisible();
    await expect(assistant.messages).toBeFocused();
    await expect.poll(distanceFromBottom).toBeLessThanOrEqual(1);
    await expect(paragraph).toBeInViewport();

    const followText = 'New streamed text after activating Jump to latest.';
    wire.appendRunDelta(0, `\n\n${followText}`);
    await expect(assistant.messages.getByText(followText, { exact: true })).toBeInViewport();
    await expect.poll(distanceFromBottom).toBeLessThanOrEqual(1);
    await expect(assistant.messages).toBeFocused();
    wire.completeRun(0);
    await expect(assistant.messages.getByRole('table')).toBeInViewport();
    await expect.poll(distanceFromBottom).toBeLessThanOrEqual(1);
  });

  test('restores the same mid-paragraph line after switching conversations and reflowing', async ({ page }) => {
    const resize = page.getByRole('separator', { name: 'Resize AI Assistant panel' });
    const jump = page.getByRole('button', { name: 'Jump to latest', exact: true });
    await resize.press('Home');
    const referenceId = 'regional order volume and average order value for this notebook report';
    const reference = `[Report][${referenceId}]`;
    const passage = await streamRevenue(reference);
    const imageUrl = 'https://example.com/reading-position-chart.svg';
    await page.route(imageUrl, route =>
      route.fulfill({
        contentType: 'image/svg+xml',
        body: '<svg xmlns="http://www.w3.org/2000/svg" width="20" height="20"><title>Revenue chart</title></svg>'
      })
    );
    wire.appendRunDelta(0, `\n\n![Revenue chart](${imageUrl})`);
    const loadImage = assistant.messages.getByRole('button', { name: 'Load image: Revenue chart' });
    const image = assistant.messages.getByRole('img', { name: 'Revenue chart' });
    await loadImage.click();
    await expect.poll(() => image.evaluate(element => (element as HTMLImageElement).naturalWidth)).toBe(20);
    const anchor = await assistant.measurePassage(
      passage,
      async ({ element, viewport }) => {
        const text = element.firstChild as Text;
        const range = document.createRange();
        const topAt = (offset: number) => {
          range.setStart(text, offset);
          range.setEnd(text, offset + 1);
          return range.getBoundingClientRect().top;
        };
        let character = Math.floor(text.length / 2);
        const line = topAt(character);
        while (character > 0 && topAt(character - 1) === line) character--;
        const { promise, resolve } = Promise.withResolvers<void>();
        viewport.addEventListener('scroll', () => resolve(), { once: true });
        viewport.scrollTop += line - viewport.getBoundingClientRect().top + 4;
        await promise;
        return {
          character,
          offset: topAt(character) - viewport.getBoundingClientRect().top,
          width: viewport.clientWidth,
          height: element.getBoundingClientRect().height
        };
      },
      undefined
    );

    await assistant.selectConversation('Notebook summary');
    await resize.press('End');
    await assistant.sendQuestion('Keep the summary selected while the revenue answer streams.');
    await expect.poll(() => wire.sent.length).toBe(2);
    await sendWhileAway(
      '\n\n[unused-reading-position-reference]: https://example.com/unused\n\n',
      'Summary advanced after the non-rendering reference.'
    );
    await expect(loadImage).toBeAttached();
    await expect(image).toHaveCount(0);
    await expect.poll(() => assistant.messages.evaluate(element => element.clientWidth)).toBeGreaterThan(anchor.width);
    await expect
      .poll(() => passage.evaluate(element => element.getBoundingClientRect().height))
      .toBeLessThan(anchor.height);
    const lineDrift = (paragraph: typeof passage, character: number) =>
      assistant.measurePassage(
        paragraph,
        ({ element, viewport, options: { character, offset } }) => {
          const range = document.createRange();
          range.setStart(element.lastChild!, character);
          range.setEnd(element.lastChild!, character + 1);
          const viewportTop = viewport.getBoundingClientRect().top;
          return Math.abs(range.getBoundingClientRect().top - viewportTop - offset);
        },
        { character, offset: anchor.offset }
      );
    await passage.evaluate(element =>
      Promise.all(
        element
          .closest('article')!
          .getAnimations()
          .map(animation => animation.finished)
      )
    );
    await expect.poll(() => lineDrift(passage, anchor.character)).toBeLessThanOrEqual(2);
    await expect(jump).not.toBeVisible();

    await assistant.selectConversation('Notebook summary');
    const awayText = 'Americas: this answer text arrived while a different conversation was open.';
    await sendWhileAway(
      `\n\n[${referenceId}]: https://example.com/report\n\n${awayText}`,
      'Summary advanced after the new revenue paragraph.'
    );
    const reparsed = assistant.messages.getByText(`Report ${sections[7]}`, { exact: true });
    await expect(reparsed.getByRole('link', { name: 'Report' })).toBeAttached();
    await expect.poll(() => lineDrift(reparsed, anchor.character - reference.length)).toBeLessThanOrEqual(2);
    const paragraph = assistant.messages.getByText(awayText, { exact: true });
    await expect(paragraph).toBeAttached();
    await expect(paragraph).not.toBeInViewport();
    await expect(jump).toBeVisible();
  });

  test('scrolling to earlier history joins the split answer without replacing the later answer', async ({ page }) => {
    await assistant.selectConversation('Revenue analysis');
    const laterAnswer = assistant.messages.getByRole('article', { name: 'Assistant answer', exact: true }).filter({
      hasText: 'Compare Europe’s order volume with its average order value.'
    });
    await expect(laterAnswer).toBeVisible();
    const original = await laterAnswer.elementHandle();
    expect(original).not.toBeNull();
    expect(wire.historyRequests).toContainEqual({ conversationId: 'c1', cursor: null, limit: 50 });
    await expect(assistant.messages).not.toContainText('How did revenue change by region?');

    const beforePrepend = assistant.messages.getByText(
      'Revenue increased in [Europe][europe], leading all three regions.',
      { exact: true }
    );
    const savedPassage = assistant.messages.getByText('Revenue increased in Europe, leading all three regions.', {
      exact: true
    });
    const passageTop = () =>
      assistant.measurePassage(
        savedPassage,
        ({ element, viewport }) => element.getBoundingClientRect().top - viewport.getBoundingClientRect().top,
        undefined
      );
    const originalTop = await assistant.measurePassage(
      beforePrepend,
      ({ element, viewport }) => {
        viewport.scrollTop = 0;
        return element.getBoundingClientRect().top - viewport.getBoundingClientRect().top;
      },
      undefined
    );

    await expect
      .poll(() => wire.historyRequests)
      .toContainEqual({ conversationId: 'c1', cursor: 'c1-tool-1-result', limit: 50 });
    await expect(assistant.messages.getByText('How did revenue change by region?', { exact: true })).toHaveCount(1);
    await expect(assistant.messages).not.toHaveAttribute('aria-busy', 'true');
    const joinedAnswer = assistant.messages.getByRole('article', { name: 'Assistant answer', exact: true }).filter({
      hasText: 'I checked the regional revenue paragraph.'
    });
    await expect(joinedAnswer.getByRole('link', { name: 'Europe', exact: true })).toBeAttached();
    await expect.poll(async () => Math.abs((await passageTop()) - originalTop)).toBeLessThanOrEqual(1);
    await expect(page.getByRole('button', { name: 'Jump to latest', exact: true })).not.toBeVisible();
    await expect(assistant.messages.getByRole('article', { name: 'Assistant answer', exact: true })).toHaveCount(2);
    await expect(laterAnswer).toHaveCount(1);
    expect(await original!.evaluate(element => element.isConnected)).toBe(true);
    await expect(assistant.question).toBeEditable();
  });
});
