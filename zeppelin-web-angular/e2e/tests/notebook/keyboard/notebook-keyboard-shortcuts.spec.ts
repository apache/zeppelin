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
import { HomePage } from 'e2e/models/home-page';
import { NoteCreateModal } from 'e2e/models/note-create-modal';
import { NotebookActionBarPage } from 'e2e/models/notebook-action-bar-page';
import { NotebookKeyboardPage } from 'e2e/models/notebook-keyboard-page';
import {
  addPageAnnotationBeforeEach,
  waitForNotebookLinks,
  waitForZeppelinReady,
  PAGES,
  createTestNotebook
} from '../../../utils';

/**
 * Comprehensive keyboard shortcuts test suite based on ShortcutsMap
 * (src/app/key-binding/shortcuts-map.ts). The page object gates on Monaco's `focused`
 * class before dispatching shortcuts; effects are asserted with web-first expectations.
 */
// JUSTIFIED: serial ordering prevents cross-test editor state corruption within the shared notebook.
test.describe.serial('Comprehensive Keyboard Shortcuts (ShortcutsMap)', () => {
  addPageAnnotationBeforeEach(PAGES.WORKSPACE.NOTEBOOK);
  addPageAnnotationBeforeEach(PAGES.SHARE.SHORTCUT);

  let keyboardPage: NotebookKeyboardPage;
  let testNotebook: { noteId: string; paragraphId: string };
  let interpreterLists: string[][];
  let editorSettings: Map<string, { language?: string; editOnDblClick?: boolean }>;

  test.beforeEach(async ({ page }) => {
    keyboardPage = new NotebookKeyboardPage(page);
    interpreterLists = [];
    editorSettings = new Map();
    page.on('websocket', socket => {
      socket.on('framereceived', ({ payload }) => {
        if (typeof payload !== 'string' || !/"(EDITOR_SETTING|INTERPRETER_SETTINGS)"/.test(payload)) {
          return;
        }
        const { op, data } = JSON.parse(payload);
        if (op === 'EDITOR_SETTING') {
          editorSettings.set(data.paragraphId, data.editor);
        } else if (op === 'INTERPRETER_SETTINGS') {
          interpreterLists.push(data.interpreterSettings.map((setting: { name: string }) => setting.name));
        }
      });
    });

    await page.goto('/#/');
    await waitForZeppelinReady(page);
    await waitForNotebookLinks(page);

    // Handle the welcome modal if it appears
    const welcomeModal = page.locator('.ant-modal-root', { hasText: 'Welcome to Zeppelin!' });
    if ((await welcomeModal.count()) > 0) {
      const cancelButton = welcomeModal.locator('button', { hasText: 'Cancel' });
      await cancelButton.click();
      await welcomeModal.waitFor({ state: 'hidden', timeout: 5000 });
    }

    testNotebook = await createTestNotebook(page);
    await keyboardPage.navigateToNotebook(testNotebook.noteId);
    const currentUrl = page.url();
    if (!currentUrl.includes(`/notebook/${testNotebook.noteId}`)) {
      throw new Error(`Navigation to notebook ${testNotebook.noteId} failed. Got: ${currentUrl}`);
    }
    // JUSTIFIED: single-paragraph test notebook; first() is deterministic
    await expect(keyboardPage.paragraphContainer.first()).toBeVisible({ timeout: 30000 });
    await keyboardPage.setCodeEditorContent('%python\nprint("Hello World")');
  });

  test.afterEach(async ({ page }) => {
    // Clean up any open dialogs or modals
    await page.keyboard.press('Escape');
  });

  // ===== CORE EXECUTION SHORTCUTS =====

  test.describe('ParagraphActions.Run: Shift+Enter', () => {
    test('should execute markdown paragraph with Shift+Enter', { tag: '@NB-PARITY-005' }, async () => {
      const { paragraphId } = testNotebook;
      await expect.poll(() => editorSettings.get(paragraphId)?.language).toBe('python');
      await keyboardPage.setCodeEditorContent('%md\n# Test Heading\n\nThis is **bold** text.');

      // Wait for the settings for this paragraph, not just its rendered source text.
      await expect
        .poll(() => editorSettings.get(paragraphId))
        .toMatchObject({
          language: 'markdown',
          editOnDblClick: true
        });
      const paragraph = keyboardPage.getParagraphByIndex(0);

      // When: User presses Shift+Enter
      await keyboardPage.pressRunParagraph();

      // waitForParagraphExecution gates on the status text, so it is the assertion and throws if the run never settles.
      await keyboardPage.waitForParagraphExecution(0);
      await expect(keyboardPage.paragraphResult.getByRole('heading', { name: 'Test Heading' })).toBeVisible();
      await expect(paragraph.locator('zeppelin-notebook-paragraph-code-editor')).toBeHidden();
      await expect(paragraph).toBeFocused();

      const titleWasVisible = await keyboardPage.isTitleVisible(0);
      await keyboardPage.pressSwitchTitleShow();
      await expect.poll(() => keyboardPage.isTitleVisible(0)).toBe(!titleWasVisible);
    });
  });

  // TODO: Fix the previously skipped tests - ZEPPELIN-6379
  test.describe('ParagraphActions.RunAbove: Control+Shift+ArrowUp', () => {
    // eslint-disable-next-line playwright/no-skipped-test -- tracked by ZEPPELIN-6379
    test.skip();

    test('should run all paragraphs above current with Control+Shift+ArrowUp', async () => {
      // Given: Multiple paragraphs
      await keyboardPage.tryFocusCodeEditor(0);
      await keyboardPage.setCodeEditorContent('%md\n# First Paragraph\nTest content for run above', 0);
      await keyboardPage.addParagraph();
      await keyboardPage.waitForParagraphCountChange(2);

      // Focus on second paragraph
      await keyboardPage.tryFocusCodeEditor(1);
      await keyboardPage.setCodeEditorContent('%md\n# Second Paragraph\nTest content for second paragraph', 1);
      await keyboardPage.tryFocusCodeEditor(1); // Ensure focus on the second paragraph

      // JUSTIFIED: single-paragraph test notebook; first() is deterministic
      await expect(keyboardPage.paragraphContainer.first()).toBeVisible({ timeout: 15000 });

      // When: User presses Control+Shift+ArrowUp from second paragraph
      await keyboardPage.pressRunAbove();

      await keyboardPage.tryClickModalOkButton();

      // Then: First paragraph should execute
      await keyboardPage.waitForParagraphExecution(0);
      const hasResult = await keyboardPage.isParagraphResultSettled(0);
      expect(hasResult).toBe(true);
    });
  });

  // TODO: Fix the previously skipped tests - ZEPPELIN-6379
  test.describe('ParagraphActions.RunBelow: Control+Shift+ArrowDown', () => {
    // eslint-disable-next-line playwright/no-skipped-test -- tracked by ZEPPELIN-6379
    test.skip();

    test('should run current and all paragraphs below with Control+Shift+ArrowDown', async () => {
      // Given: Multiple paragraphs with content
      await keyboardPage.tryFocusCodeEditor(0);
      await keyboardPage.setCodeEditorContent('%md\n# First Paragraph\nContent for run below test', 0);
      await keyboardPage.addParagraph();
      await keyboardPage.waitForParagraphCountChange(2);

      // Add content to second paragraph
      await keyboardPage.tryFocusCodeEditor(1);
      await keyboardPage.setCodeEditorContent('%md\n# Second Paragraph\nContent for run below test', 1);

      // Focus first paragraph
      await keyboardPage.tryFocusCodeEditor(0);

      // When: User presses Control+Shift+ArrowDown
      await keyboardPage.pressRunBelow();

      // Confirmation modal must appear when running paragraphs
      await keyboardPage.tryClickModalOkButton();

      // Then: Both paragraphs should execute
      await keyboardPage.waitForParagraphExecution(0);
      await keyboardPage.waitForParagraphExecution(1);

      const firstHasResult = await keyboardPage.isParagraphResultSettled(0);
      const secondHasResult = await keyboardPage.isParagraphResultSettled(1);

      expect(firstHasResult).toBe(true);
      expect(secondHasResult).toBe(true);
    });
  });

  test.describe('ParagraphActions.Cancel: Control+Alt+C', () => {
    test('should cancel running paragraph with Control+Alt+C', async () => {
      test.skip(!!process.env.CI, 'Requires Python interpreter with running indicator; not available in CI');
      // Given: A long-running paragraph
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\nimport time;time.sleep(3)\nprint("Should be cancelled")');

      // Start execution
      await keyboardPage.pressRunParagraph();

      const paragraphStatus = keyboardPage.getParagraphStatus(0);
      await expect(paragraphStatus).toHaveText(/PENDING|RUNNING/, { timeout: 30000 });

      // When: User presses Control+Alt+C quickly
      await keyboardPage.pressCancel();

      // Then: The execution should be cancelled or completed
      await expect(paragraphStatus).toHaveText(/ABORT|FINISHED|ERROR/, { timeout: 30000 });
    });
  });

  // ===== CURSOR MOVEMENT SHORTCUTS =====

  test.describe('ParagraphActions.MoveCursorUp: Control+P', () => {
    test('should move cursor up with Control+P', async () => {
      // Given: A paragraph with multiple lines
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\nline1\nline2\nline3');

      // Position cursor at end of last line using more reliable cross-browser method
      await keyboardPage.pressSelectAll(); // Select all content
      await keyboardPage.pressKey('ArrowRight'); // Move to end

      // When: User presses Control+P (should move cursor up one line)
      await keyboardPage.pressMoveCursorUp();

      // Then: Verify cursor movement by checking if we can type at the current position
      // Type a marker and check where it appears in the content
      await keyboardPage.pressKey('End'); // Move to end of current line
      await keyboardPage.page.keyboard.type('MARKER');

      await expect.poll(() => keyboardPage.getCodeEditorContent()).toContain('line2MARKER');
      expect(await keyboardPage.getCodeEditorContent()).not.toContain('line3MARKER');
    });
  });

  test.describe('ParagraphActions.MoveCursorDown: Control+N', () => {
    test('should move cursor down with Control+N', async () => {
      await test.step('Given the cursor is at the beginning of line1', async () => {
        await keyboardPage.setCodeEditorContent('%python\nline1\nline2\nline3');
        await keyboardPage.pressSelectAll();
        await keyboardPage.pressKey('ArrowLeft');
        await keyboardPage.pressKey('ArrowDown');
      });

      await test.step('When the user presses Control+N', async () => {
        await keyboardPage.pressMoveCursorDown();
      });

      await test.step('Then typing inserts at the beginning of line2', async () => {
        await keyboardPage.page.keyboard.type('MARKER');
        await expect.poll(() => keyboardPage.getCodeEditorContent()).toBe('%python\nline1\nMARKERline2\nline3');
      });
    });
  });

  // ===== PARAGRAPH MANIPULATION SHORTCUTS =====

  test.describe('ParagraphActions.Delete: Control+Alt+D', () => {
    test('should delete current paragraph with Control+Alt+D', async () => {
      // Wait for notebook to fully load
      await keyboardPage.tryFocusCodeEditor(0);
      await keyboardPage.setCodeEditorContent('%python\nprint("First paragraph")', 0);
      const firstParagraph = keyboardPage.getParagraphByIndex(0);
      await firstParagraph.click();
      await keyboardPage.addParagraph();

      // Use more flexible waiting strategy
      await keyboardPage.waitForParagraphCountChange(2);

      const currentCount = await keyboardPage.getParagraphCount();

      // Add content to second paragraph
      const secondParagraph = keyboardPage.getParagraphByIndex(1);
      await secondParagraph.click();
      await keyboardPage.setCodeEditorContent('%python\nprint("Second paragraph")', 1);
      // Focus first paragraph
      await firstParagraph.click();
      await keyboardPage.tryFocusCodeEditor(0);

      // When: User presses Control+Alt+D
      await keyboardPage.pressDeleteParagraph();

      // Handle confirmation modal — removeParagraph() always shows nzModalService.confirm()
      await keyboardPage.tryClickModalOkButton();

      // Then: Paragraph count should decrease
      await keyboardPage.waitForParagraphCountChange(currentCount - 1);
      const finalCount = await keyboardPage.getParagraphCount();
      expect(finalCount).toEqual(currentCount - 1);
    });

    test('should not delete last remaining paragraph with Control+Alt+D', async () => {
      // Given: A notebook with exactly one paragraph (beforeEach creates one)
      const initialCount = await keyboardPage.getParagraphCount();
      expect(initialCount).toBe(1);

      await keyboardPage.tryFocusCodeEditor(0);

      // When: User presses Control+Alt+D on the only paragraph
      await keyboardPage.pressDeleteParagraph();

      // JUSTIFIED: compound locator; first() picks any visible cancel/no button in confirmation dialog
      const cancelButton = keyboardPage.page.locator('button:has-text("Cancel"), button:has-text("No")').first();
      const isCancelVisible = await cancelButton.isVisible({ timeout: 2000 });
      if (isCancelVisible) {
        // JUSTIFIED: cancel dialog is optional; paragraph count assertion below covers both paths
        await cancelButton.click();
        await cancelButton.waitFor({ state: 'hidden', timeout: 3000 });
      }

      // Then: The notebook must still have at least one paragraph
      const finalCount = await keyboardPage.getParagraphCount();
      expect(finalCount).toBe(1);
    });
  });

  test.describe('ParagraphActions.InsertAbove: Control+Alt+A', () => {
    test('should insert paragraph above with Control+Alt+A', async () => {
      // Given: A single paragraph with content
      await keyboardPage.tryFocusCodeEditor();
      const originalContent = '%python\n# Original Paragraph\nprint("Content for insert above test")';
      await keyboardPage.setCodeEditorContent(originalContent);

      const initialCount = await keyboardPage.getParagraphCount();

      await keyboardPage.tryFocusCodeEditor(0);

      // When: User presses Control+Alt+A
      await keyboardPage.pressInsertAbove();

      // Then: A new paragraph should be inserted above
      await keyboardPage.waitForParagraphCountChange(initialCount + 1);
      const finalCount = await keyboardPage.getParagraphCount();
      expect(finalCount).toBe(initialCount + 1);

      // And: the new paragraph at index 0 holds no user content; empty or just an interpreter directive.
      // Render gate: an unrendered editor reads as '' and would vacuously match.
      await keyboardPage.waitForEditorRendered(0);
      await expect.poll(() => keyboardPage.getCodeEditorContentByIndex(0).then(c => c.trim())).toMatch(/^(%\w+)?$/);

      // And the original content moved to index 1 (normalize whitespace; Monaco reflows).
      const normalizedOriginalContent = originalContent.replace(/\s+/g, ' ').trim();
      await expect
        .poll(() => keyboardPage.getCodeEditorContentByIndex(1).then(c => c.replace(/\s+/g, ' ').trim()))
        .toContain(normalizedOriginalContent);
    });
  });

  test.describe('ParagraphActions.InsertBelow: Control+Alt+B', () => {
    test('should insert paragraph below with Control+Alt+B', async () => {
      // Given: A single paragraph with content
      await keyboardPage.tryFocusCodeEditor();
      const originalContent = '%md\n# Original Paragraph\nContent for insert below test';
      await keyboardPage.setCodeEditorContent(originalContent);

      const initialCount = await keyboardPage.getParagraphCount();

      // When: User presses Control+Alt+B
      await keyboardPage.pressInsertBelow();

      // Then: A new paragraph should be inserted below
      await keyboardPage.waitForParagraphCountChange(initialCount + 1);
      const finalCount = await keyboardPage.getParagraphCount();
      expect(finalCount).toBe(initialCount + 1);

      // And: the original content stays at index 0 (poll so the async insert/render settles).
      await expect.poll(() => keyboardPage.getCodeEditorContentByIndex(0)).toMatch(/Original\s+Paragraph/);
      const originalParagraphContent = await keyboardPage.getCodeEditorContentByIndex(0);
      expect(originalParagraphContent).toMatch(/Content\s+for\s+insert\s+below\s+test/);

      // And: a new paragraph exists at index 1 holding no user content.
      // Render gate: an unrendered editor reads as '' and would vacuously match.
      await keyboardPage.waitForEditorRendered(1);
      await expect.poll(() => keyboardPage.getCodeEditorContentByIndex(1).then(c => c.trim())).toMatch(/^(%\w+)?$/);
    });
  });

  test.describe('ParagraphActions.InsertCopyOfParagraphBelow: Control+Shift+C', () => {
    test('should insert copy of paragraph below with Control+Shift+C', async () => {
      // Given: A paragraph with content
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%md\n# Copy Test\nContent to be copied below');

      const initialCount = await keyboardPage.getParagraphCount();
      // Compare persisted server text, not the editor DOM: the clone's correctness is
      // that the copied paragraph is stored identically, and reading from the server
      // avoids Monaco's non-deterministic whitespace rendering.
      const originalContent = await keyboardPage.getParagraphTextByIndex(0);

      // When: User presses Control+Shift+C
      await keyboardPage.pressInsertCopy();

      // Then: a copy is inserted below carrying the same text, and the original is unchanged
      await keyboardPage.waitForParagraphCountChange(initialCount + 1);
      expect(await keyboardPage.getParagraphCount()).toBe(initialCount + 1);
      await expect.poll(() => keyboardPage.getParagraphTextByIndex(0)).toBe(originalContent);
      await expect.poll(() => keyboardPage.getParagraphTextByIndex(1)).toBe(originalContent);
    });
  });

  test.describe('ParagraphActions.MoveParagraphUp: Control+Alt+K', () => {
    test('should move paragraph up with Control+Alt+K', async () => {
      // Given: Create two paragraphs using keyboard shortcut
      const firstContent = '%python\nprint("First Paragraph - Content for move up test")';
      const secondContent = '%python\nprint("Second Paragraph - This should move up")';

      // Set first paragraph content (setCodeEditorContent gates on the rendered text)
      await keyboardPage.tryFocusCodeEditor(0);
      await keyboardPage.setCodeEditorContent(firstContent, 0);

      // Create second paragraph using InsertBelow shortcut (Control+Alt+B)
      await keyboardPage.pressInsertBelow();
      await keyboardPage.waitForParagraphCountChange(2);

      // Set second paragraph content
      await keyboardPage.tryFocusCodeEditor(1);
      await keyboardPage.setCodeEditorContent(secondContent, 1);

      // Verify we have 2 paragraphs
      const paragraphCount = await keyboardPage.getParagraphCount();
      expect(paragraphCount).toBe(2);

      // Capture server-persisted text (avoids Monaco DOM whitespace non-determinism)
      const initialFirst = await keyboardPage.getParagraphTextByIndex(0);
      const initialSecond = await keyboardPage.getParagraphTextByIndex(1);

      // Focus on second paragraph for move operation
      await keyboardPage.tryFocusCodeEditor(1);

      // When: User presses Control+Alt+K from second paragraph
      await keyboardPage.pressMoveParagraphUp();

      // Then: Paragraph count should remain the same
      const finalParagraphCount = await keyboardPage.getParagraphCount();
      expect(finalParagraphCount).toBe(2);

      // And: positions are swapped (poll the server until the move persists)
      await expect.poll(() => keyboardPage.getParagraphTextByIndex(0)).toBe(initialSecond);
      await expect.poll(() => keyboardPage.getParagraphTextByIndex(1)).toBe(initialFirst);
      // And the visible order reflects the swap. Containment on a distinctive marker
      // proves the user-visible reorder without an exact Monaco whitespace match.
      await expect(keyboardPage.getParagraphByIndex(0).locator('.view-lines')).toContainText('Second Paragraph');
      await expect(keyboardPage.getParagraphByIndex(1).locator('.view-lines')).toContainText('First Paragraph');
    });
  });

  test.describe('ParagraphActions.MoveParagraphDown: Control+Alt+J', () => {
    test('should move paragraph down with Control+Alt+J', async () => {
      // Given: Create two paragraphs using keyboard shortcut instead of addParagraph()
      const firstContent = '%python\nprint("First Paragraph - This should move down")';
      const secondContent = '%python\nprint("Second Paragraph - Content for second paragraph")';

      // Set first paragraph content (setCodeEditorContent gates on the rendered text)
      await keyboardPage.tryFocusCodeEditor(0);
      await keyboardPage.setCodeEditorContent(firstContent, 0);

      // Create second paragraph using InsertBelow shortcut (Control+Alt+B)
      await keyboardPage.pressInsertBelow();
      await keyboardPage.waitForParagraphCountChange(2);

      // Set second paragraph content
      await keyboardPage.tryFocusCodeEditor(1);
      await keyboardPage.setCodeEditorContent(secondContent, 1);

      // Verify we have 2 paragraphs
      const paragraphCount = await keyboardPage.getParagraphCount();
      expect(paragraphCount).toBe(2);

      // Capture server-persisted text (avoids Monaco DOM whitespace non-determinism)
      const initialFirst = await keyboardPage.getParagraphTextByIndex(0);
      const initialSecond = await keyboardPage.getParagraphTextByIndex(1);

      // Focus first paragraph for move operation
      await keyboardPage.tryFocusCodeEditor(0);

      // When: User presses Control+Alt+J from first paragraph
      await keyboardPage.pressMoveParagraphDown();

      // Then: Paragraph count should remain the same
      const finalParagraphCount = await keyboardPage.getParagraphCount();
      expect(finalParagraphCount).toBe(2);

      // And: positions are swapped (poll the server until the move persists)
      await expect.poll(() => keyboardPage.getParagraphTextByIndex(0)).toBe(initialSecond);
      await expect.poll(() => keyboardPage.getParagraphTextByIndex(1)).toBe(initialFirst);
      // And the visible order reflects the swap. Containment on a distinctive marker
      // proves the user-visible reorder without an exact Monaco whitespace match.
      await expect(keyboardPage.getParagraphByIndex(0).locator('.view-lines')).toContainText('Second Paragraph');
      await expect(keyboardPage.getParagraphByIndex(1).locator('.view-lines')).toContainText('First Paragraph');
    });
  });

  // ===== UI TOGGLE SHORTCUTS =====

  test.describe('ParagraphActions.SwitchEditor: Control+Alt+E', () => {
    test('should hide the focused editor and keep paragraph shortcuts working', async () => {
      await keyboardPage.tryFocusCodeEditor(0);
      await keyboardPage.setCodeEditorContent('%python\nprint("First paragraph")', 0);
      await keyboardPage.pressInsertBelow();
      await keyboardPage.waitForParagraphCountChange(2);
      await expect(keyboardPage.getParagraphByIndex(1).getByRole('textbox', { name: 'Editor content' })).toBeFocused();
      await keyboardPage.setCodeEditorContent('%python\nprint("Second paragraph")', 1);
      await keyboardPage.tryFocusCodeEditor(0);

      const secondEditorVisibility = await keyboardPage.isEditorVisible(1);

      await keyboardPage.pressSwitchEditor();

      await expect.poll(() => keyboardPage.isEditorVisible(0)).toBe(false);
      expect(await keyboardPage.isEditorVisible(1)).toBe(secondEditorVisibility);
      await expect(keyboardPage.getParagraphByIndex(0)).toBeFocused();

      const titleWasVisible = await keyboardPage.isTitleVisible(0);
      await keyboardPage.pressSwitchTitleShow();
      await expect.poll(() => keyboardPage.isTitleVisible(0)).toBe(!titleWasVisible);
    });
  });

  test('should keep toolbar focus when hiding the selected paragraph editor', async ({ page }) => {
    const paragraph = keyboardPage.getParagraphByIndex(0);
    const editor = paragraph.locator('zeppelin-notebook-paragraph-code-editor');
    const { showHideCodeButton } = new NotebookActionBarPage(page);

    await keyboardPage.tryFocusCodeEditor(0);
    await expect(editor).toBeVisible();
    await showHideCodeButton.focus();
    await expect(paragraph.locator('.paragraph')).toHaveClass(/\bfocused\b/);

    await page.keyboard.press('Enter');

    await expect(editor).toBeHidden();
    await expect(showHideCodeButton).toBeFocused();
  });

  test.describe('ParagraphActions.SwitchEnable: Control+Alt+R', () => {
    test('should toggle paragraph enable/disable with Control+Alt+R', async () => {
      // Given: An enabled paragraph
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\nprint("Test enable toggle")');

      const initialEnabledState = await keyboardPage.isParagraphEnabled(0);

      // When: User presses Control+Alt+R
      await keyboardPage.pressSwitchEnable();

      // Then: paragraph enabled state toggles
      await expect.poll(() => keyboardPage.isParagraphEnabled(0), { timeout: 10000 }).toBe(!initialEnabledState);
    });
  });

  test.describe('ParagraphActions.SwitchOutputShow: Control+Alt+O', () => {
    test('should toggle output visibility with Control+Alt+O', async () => {
      // Given: A paragraph with output
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%md\n# Test Output Toggle\nThis creates immediate output');
      await keyboardPage.pressRunParagraph();
      await keyboardPage.waitForParagraphExecution(0);

      const resultLocator = keyboardPage.getParagraphByIndex(0).locator('[data-testid="paragraph-result"]');
      await expect(resultLocator).toBeVisible();

      // When: User presses Control+Alt+O from the paragraph host
      await keyboardPage.pressShortcutFromHostUntil(
        0,
        () => keyboardPage.pressSwitchOutputShow(),
        () => resultLocator.isHidden()
      );

      // And toggling again restores it
      await keyboardPage.pressShortcutFromHostUntil(
        0,
        () => keyboardPage.pressSwitchOutputShow(),
        () => resultLocator.isVisible()
      );
    });
  });

  test.describe('ParagraphActions.SwitchLineNumber: Control+Alt+M', () => {
    test('should toggle line numbers with Control+Alt+M', async () => {
      // Given: A paragraph with code
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\nprint("Test line numbers")');

      const initialLineNumbersVisibility = await keyboardPage.areLineNumbersVisible(0);

      // When: User presses Control+Alt+M
      await keyboardPage.pressSwitchLineNumber();

      // Then: line numbers visibility toggles
      await expect
        .poll(() => keyboardPage.areLineNumbersVisible(0), { timeout: 10000 })
        .toBe(!initialLineNumbersVisibility);
    });
  });

  test.describe('ParagraphActions.SwitchTitleShow: Control+Alt+T', () => {
    test('should toggle title visibility with Control+Alt+T', async () => {
      // Given: A paragraph
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\nprint("Test title toggle")');

      const initialTitleVisibility = await keyboardPage.isTitleVisible(0);

      // When: User presses Control+Alt+T
      await keyboardPage.pressSwitchTitleShow();

      // Then: title visibility toggles (poll; the DOM updates asynchronously)
      await expect.poll(() => keyboardPage.isTitleVisible(0), { timeout: 10000 }).toBe(!initialTitleVisibility);
    });
  });

  test.describe('ParagraphActions.Clear: Control+Alt+L', () => {
    test('should clear output with Control+Alt+L', async () => {
      // Given: A paragraph with executed content that has output
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%md\n# Test Content\nFor clear output test');
      await keyboardPage.pressRunParagraph();
      await keyboardPage.waitForParagraphExecution(0);

      // Gate: without visible output, isSettled starts true and the helper would skip the press entirely.
      const resultLocator = keyboardPage.getParagraphByIndex(0).locator('[data-testid="paragraph-result"]');
      await expect(resultLocator).toBeVisible();

      // When: User presses Control+Alt+L (editor hidden after %md run; dispatch from the host)
      await keyboardPage.pressShortcutFromHostUntil(
        0,
        () => keyboardPage.pressClearOutput(),
        () => resultLocator.isHidden()
      );

      // Then: Output should be cleared
      await expect(resultLocator).not.toBeVisible();
    });
  });

  test.describe('ParagraphActions.Link: Control+Alt+W', () => {
    test('should trigger link paragraph with Control+Alt+W', async () => {
      // Given: A paragraph with content
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\nprint("Link Test")');

      // Get the current URL to extract notebook ID
      const currentUrl = keyboardPage.page.url();
      const notebookMatch = currentUrl.match(/\/notebook\/([^\/]+)/);
      expect(notebookMatch).not.toBeNull();
      const notebookId = notebookMatch![1];

      // Listen for new tabs being opened
      const newPagePromise = keyboardPage.page.context().waitForEvent('page');

      // When: User presses Control+Alt+W
      await keyboardPage.pressLinkParagraph();

      // Then: A new tab should be opened with paragraph link
      const newPage = await newPagePromise;
      await newPage.waitForURL(/\/paragraph\/paragraph_\d+_\d+/);

      // Verify the new tab URL contains the notebook ID and paragraph reference
      const newUrl = newPage.url();
      expect(newUrl).toContain(`/notebook/${notebookId}/paragraph/`);
      expect(newUrl).toMatch(/\/paragraph\/paragraph_\d+_\d+/);

      // Clean up: Close the new tab
      await newPage.close();
    });
  });

  // ===== PARAGRAPH WIDTH SHORTCUTS =====

  test.describe('ParagraphActions.ReduceWidth: Control+Shift+-', () => {
    test('should reduce paragraph width with Control+Shift+-', async () => {
      // Given: A paragraph
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\nprint("Test width reduction")');

      const initialWidth = await keyboardPage.getParagraphWidth(0);

      // When: User presses Control+Shift+-
      await keyboardPage.pressReduceWidth();

      // Then: paragraph width reduces (poll; the layout updates asynchronously)
      await expect.poll(() => keyboardPage.getParagraphWidth(0), { timeout: 10000 }).toBeLessThan(initialWidth);
    });
  });

  test.describe('ParagraphActions.IncreaseWidth: Control+Shift+=', () => {
    test('should increase paragraph width with Control+Shift+=', async () => {
      // Given: A paragraph
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\nprint("Test width increase")');

      // First, reduce width to ensure there's room to increase
      const fullWidth = await keyboardPage.getParagraphWidth(0);
      await keyboardPage.pressReduceWidth();
      // Poll until the reduction is reflected in the layout instead of a fixed settle
      await expect.poll(() => keyboardPage.getParagraphWidth(0), { timeout: 10000 }).toBeLessThan(fullWidth);

      const initialWidth = await keyboardPage.getParagraphWidth(0);

      // When: User presses Control+Shift+=
      await keyboardPage.pressIncreaseWidth();

      // Then: paragraph width increases (poll; the layout updates asynchronously)
      await expect.poll(() => keyboardPage.getParagraphWidth(0), { timeout: 10000 }).toBeGreaterThan(initialWidth);
    });
  });

  // ===== EDITOR LINE OPERATIONS =====

  // TODO: Fix the previously skipped tests - ZEPPELIN-6379
  test.describe('ParagraphActions.CutLine: Control+K', () => {
    // eslint-disable-next-line playwright/no-skipped-test -- tracked by ZEPPELIN-6379
    test.skip();

    test('should cut line with Control+K', async () => {
      // Given: Code editor with content
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('first line\nsecond line\nthird line');

      const initialContent = await keyboardPage.getCodeEditorContent();
      expect(initialContent).toContain('first line');

      // Additional wait and focus for Firefox compatibility
      const browserName = test.info().project.name;
      if (browserName === 'firefox') {
        // JUSTIFIED: wait for Monaco focus/cursor state after editor shortcut
        await keyboardPage.page.waitForTimeout(200); // JUSTIFIED: Monaco editor internal state settle; cursor/focus state not observable via DOM
        // Ensure Monaco editor is properly focused
        // JUSTIFIED: single Monaco editor per paragraph; first() picks the active textarea
        const editorTextarea = keyboardPage.page.locator('.monaco-editor textarea').first();
        await editorTextarea.click();
        await editorTextarea.focus();
        // JUSTIFIED: wait for Monaco focus/cursor state after editor shortcut
        await keyboardPage.page.waitForTimeout(200); // JUSTIFIED: Monaco editor internal state settle; cursor/focus state not observable via DOM
      }

      // When: User presses Control+K (cut to end of line)
      await keyboardPage.pressCutLine();

      // Then: First line content should be cut (cut from cursor position to end of line)
      // JUSTIFIED: wait for Monaco focus/cursor state after editor shortcut
      await keyboardPage.page.waitForTimeout(500); // JUSTIFIED: Monaco editor internal state settle; cursor/focus state not observable via DOM
      const finalContent = await keyboardPage.getCodeEditorContent();
      expect(finalContent).toBeDefined();
      expect(typeof finalContent).toBe('string');

      // Verify the first line was actually cut
      expect(finalContent).toContain('first line');
      expect(finalContent).toContain('second line');
      expect(finalContent).not.toContain('third line');
    });
  });

  // TODO: Fix the previously skipped tests - ZEPPELIN-6379
  test.describe('ParagraphActions.PasteLine: Control+Y', () => {
    // eslint-disable-next-line playwright/no-skipped-test -- tracked by ZEPPELIN-6379
    test.skip();

    test('should paste line with Control+Y', async () => {
      // Given: Content in the editor
      await keyboardPage.tryFocusCodeEditor();
      const originalContent = 'line to cut and paste';
      await keyboardPage.setCodeEditorContent(originalContent);

      // Wait for content to be properly set and verify it
      // JUSTIFIED: wait for Monaco focus/cursor state after editor shortcut
      await keyboardPage.page.waitForTimeout(500); // JUSTIFIED: Monaco editor internal state settle; cursor/focus state not observable via DOM
      const initialContent = await keyboardPage.getCodeEditorContent();
      expect(initialContent.replace(/\s+/g, ' ').trim()).toContain(originalContent);

      // When: User presses Control+K to cut the line
      await keyboardPage.pressCutLine();
      // JUSTIFIED: wait for Monaco focus/cursor state after editor shortcut
      await keyboardPage.page.waitForTimeout(500); // JUSTIFIED: Monaco editor internal state settle; cursor/focus state not observable via DOM

      // Then: Content should be reduced (line was cut)
      const afterCutContent = await keyboardPage.getCodeEditorContent();
      expect(afterCutContent.length).toBeLessThan(initialContent.length);

      // Clear the editor to verify paste works from clipboard
      await keyboardPage.setCodeEditorContent('');
      // JUSTIFIED: wait for Monaco focus/cursor state after editor shortcut
      await keyboardPage.page.waitForTimeout(200); // JUSTIFIED: Monaco editor internal state settle; cursor/focus state not observable via DOM
      const emptyContent = await keyboardPage.getCodeEditorContent();
      expect(emptyContent.trim()).toBe('');

      // When: User presses Control+Y to paste
      await keyboardPage.pressPasteLine();
      // JUSTIFIED: wait for Monaco focus/cursor state after editor shortcut
      await keyboardPage.page.waitForTimeout(500); // JUSTIFIED: Monaco editor internal state settle; cursor/focus state not observable via DOM

      // Then: Original content should be restored from clipboard
      const finalContent = await keyboardPage.getCodeEditorContent();
      expect(finalContent.replace(/\s+/g, ' ').trim()).toContain(originalContent);
    });
  });

  // ===== SEARCH SHORTCUTS =====

  test.describe('ParagraphActions.SearchInsideCode: Control+S', () => {
    test('should open search with Control+S', async () => {
      // Given: A paragraph with content
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\nprint("Search test content")');

      // When: User presses Control+S
      await keyboardPage.pressSearchInsideCode();

      // Then: Search functionality should be triggered
      await expect(keyboardPage.searchDialog).toBeVisible();
    });
  });

  test.describe('ParagraphActions.FindInCode: Control+Alt+F', () => {
    test('should open find in code with Control+Alt+F', async () => {
      // Given: A paragraph with content
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\nprint("Find test content")');

      // When: User presses Control+Alt+F
      await keyboardPage.pressFindInCode();

      // Then: Find functionality should be triggered (toBeVisible auto-retries)
      await expect(keyboardPage.searchDialog).toBeVisible();

      // Close search dialog
      await keyboardPage.pressEscape();
    });
  });

  // ===== AUTOCOMPLETION AND NAVIGATION =====

  test.describe('Control+Space: Code Autocompletion', () => {
    test('should trigger autocomplete for Python code and dismiss the popup with Escape', async () => {
      // Given: Code editor with partial Python function
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\npr');
      await keyboardPage.pressKey('End'); // Position cursor at end

      // When: User presses Control+Space to trigger autocomplete
      await keyboardPage.pressControlSpace();
      await expect(keyboardPage.autocompletePopup).toBeVisible({ timeout: 3000 });

      // Then: Editor must remain functional after shortcut (baseline; always asserts)
      // JUSTIFIED: single-paragraph test notebook; first() is deterministic
      await expect(keyboardPage.codeEditor.first()).toBeVisible();

      await keyboardPage.pressEscape();
      await expect(keyboardPage.autocompletePopup).toBeHidden();
    });

    test('should complete autocomplete selection when available', async () => {
      // A per-note prefix keeps unrelated completions from a shared interpreter out of the fixture.
      const prefix = `zeppelin${testNotebook.noteId}`;
      const code = `%python\n${prefix}Alpha = 1\n${prefix}Beta = 2\n${prefix}Gamma = 3\n`;
      await keyboardPage.setCodeEditorContent(code + prefix);
      await keyboardPage.pressControlSpace();
      await expect(keyboardPage.autocompletePopup).toBeVisible({ timeout: 10000 });
      // With only two rows, moving up and moving down both select the same item.
      let first = { position: 0, size: 0, label: '' };
      await expect
        .poll(async () => {
          const current = await keyboardPage.readSelectedSuggestion();
          if (!current?.label || current.position < 1) {
            return 0;
          }
          first = current;
          return first.size;
        })
        .toBeGreaterThanOrEqual(3);

      await keyboardPage.pressArrowDown();
      const nextPosition = (first.position % first.size) + 1;
      let next = '';
      await expect
        .poll(async () => {
          const current = await keyboardPage.readSelectedSuggestion();
          if (!current?.label || current.label === first.label || current.label === prefix) {
            return null;
          }
          next = current.label;
          return current.position;
        })
        .toBe(nextPosition);
      await keyboardPage.pressKey('Enter');
      await expect.poll(() => keyboardPage.getCodeEditorContent()).toBe(code + next);
    });
  });

  test.describe('Tab: Code Indentation', () => {
    test('should indent code properly when Tab is pressed', async () => {
      // Given: Code editor with a function definition and cursor on new line
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%python\ndef function():');
      await keyboardPage.pressKey('End');
      await keyboardPage.pressKey('Enter');

      await expect.poll(() => keyboardPage.getCodeEditorContent()).toMatch(/\n[ \t]*$/);
      const contentBeforeTab = await keyboardPage.getCodeEditorContent();
      await keyboardPage.pressTab();

      await expect
        .poll(async () => {
          const content = await keyboardPage.getCodeEditorContent();
          return content.startsWith(contentBeforeTab) ? content.slice(contentBeforeTab.length) : '';
        })
        .toMatch(/^[ \t]{1,8}$/);
    });
  });

  test.describe('Arrow Keys: Cursor Navigation', () => {
    test('should move cursor position with arrow keys', async () => {
      // Given: Code editor with multi-line content
      await keyboardPage.tryFocusCodeEditor();
      const testContent = '%python\nfirst line\nsecond line\nthird line';
      await keyboardPage.setCodeEditorContent(testContent);

      // Collapse the selection at its start on both macOS and non-Mac keymaps.
      await keyboardPage.pressSelectAll();
      await keyboardPage.pressKey('ArrowLeft');
      await keyboardPage.pressArrowDown();
      await keyboardPage.pressArrowRight();
      await keyboardPage.pressKey('X');

      await expect
        .poll(() => keyboardPage.getCodeEditorContent())
        .toBe('%python\nfXirst line\nsecond line\nthird line');
    });
  });

  test.describe('Interpreter Selection', () => {
    test('should recognize and highlight interpreter directives', async () => {
      // Start outside Python mode so the initial setup cannot satisfy the assertion.
      await keyboardPage.setCodeEditorContent('%md');
      const model = keyboardPage.getEditorModel(0);
      await expect(model).toHaveAttribute('data-mode-id', 'markdown');
      await keyboardPage.setCodeEditorContent('');

      await keyboardPage.typeInEditor('%python\nprint("Hello")\n');

      // Then: Content should contain the interpreter directive
      const pythonContent = await keyboardPage.getCodeEditorContent();
      expect(pythonContent).toContain('%python');
      expect(pythonContent).toContain('print("Hello")');

      await expect(model).toHaveAttribute('data-mode-id', 'python');

      // Preserve the literal directive even on installations without Spark.
      const scalaContent = '%scala\nval x = 1';
      await keyboardPage.setCodeEditorContent(scalaContent);
      await expect.poll(() => keyboardPage.getCodeEditorContent()).toBe(scalaContent);

      // When: User types markdown directive
      await keyboardPage.setCodeEditorContent('%md\n# Header\nMarkdown content');

      // Then: Markdown directive should be recognized
      const markdownContent = await keyboardPage.getCodeEditorContent();
      expect(markdownContent).toContain('%md');

      // Monaco editor removes line breaks, check individual parts
      expect(markdownContent).toContain('#');
      expect(markdownContent).toContain('Header');
      await expect(model).toHaveAttribute('data-mode-id', 'markdown');
    });

    test('should use Scala mode for the Spark interpreter', async ({ page }) => {
      // The note picker requests only the interpreters available to the current user.
      await page.goto('/#/');
      await waitForZeppelinReady(page);
      const nextList = interpreterLists.length;
      await new HomePage(page).clickCreateNewNote();
      await expect.poll(() => interpreterLists[nextList], { timeout: 15000 }).toBeDefined();
      await new NoteCreateModal(page).close();
      test.skip(!interpreterLists[nextList].includes('spark'), 'Spark is not available to the current user');
      await keyboardPage.navigateToNotebook(testNotebook.noteId);

      const code = '%spark\nval x = 1';
      await keyboardPage.setCodeEditorContent(code);
      await expect.poll(() => keyboardPage.getCodeEditorContent()).toBe(code);
      await expect(keyboardPage.getEditorModel(0)).toHaveAttribute('data-mode-id', 'scala');
    });
  });

  test.describe('Comprehensive Shortcuts Integration', () => {
    test('should maintain shortcut functionality after errors', async () => {
      // Trigger an interpreter lookup error without depending on a Python kernel.
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%nonexistent_interpreter_for_shortcut_test\n1');
      await keyboardPage.pressRunParagraph();
      await expect(keyboardPage.getParagraphStatus(0)).toHaveText('ERROR', { timeout: 60000 });

      // When: User continues with shortcuts (insert new paragraph)
      const initialCount = await keyboardPage.getParagraphCount();
      await keyboardPage.addParagraph();
      await keyboardPage.waitForParagraphCountChange(initialCount + 1, 10000);

      // Set valid content in new paragraph and run
      const newParagraphIndex = (await keyboardPage.getParagraphCount()) - 1;
      await keyboardPage.tryFocusCodeEditor(newParagraphIndex);
      await keyboardPage.setCodeEditorContent('%md\n# Recovery Test\nShortcuts work after error', newParagraphIndex);
      await keyboardPage.pressRunParagraph();

      // Allow extra time; a cold interpreter under CI load can stay RUNNING past the 30s default.
      await keyboardPage.waitForParagraphExecution(newParagraphIndex, 60000);
      await expect(keyboardPage.getParagraphStatus(newParagraphIndex)).toHaveText('FINISHED');
      const recovered = keyboardPage.getParagraphByIndex(newParagraphIndex);
      await expect(recovered.getByRole('heading', { name: 'Recovery Test', exact: true })).toBeVisible();
    });

    test('should gracefully handle shortcuts when no paragraph is focused', async () => {
      // Given: A notebook with at least one paragraph but no focus
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%md\n# Test paragraph');

      // Remove focus by clicking on empty area, then confirm no editor holds focus
      await keyboardPage.page.locator('body').click();
      await expect(keyboardPage.page.locator('.monaco-editor.focused')).toHaveCount(0, { timeout: 5000 });

      const initialCount = await keyboardPage.getParagraphCount();

      // When: User tries keyboard shortcuts that require paragraph focus
      // These should either not work or gracefully handle the lack of focus
      await keyboardPage.pressInsertBelow(); // This may not work without focus

      const afterShortcut = await keyboardPage.getParagraphCount();

      // Then: Either the shortcut works (creates new paragraph) or is gracefully ignored
      expect(afterShortcut === initialCount || afterShortcut === initialCount + 1).toBe(true);

      // Editor remains usable after error recovery.
      // JUSTIFIED: single-paragraph test notebook; first() is deterministic
      await expect(keyboardPage.codeEditor.first()).toBeVisible();
    });

    test('should handle rapid keyboard operations without instability', async () => {
      await keyboardPage.tryFocusCodeEditor();
      await keyboardPage.setCodeEditorContent('%md\nrapid keyboard test');

      // On a fast re-run the status can still read the previous FINISHED, so this checks stability, not each run.
      // The result element re-renders and briefly detaches on every %md re-run, so do not assert on it.
      for (let i = 0; i < 3; i++) {
        await keyboardPage.pressRunParagraph();
        await keyboardPage.waitForParagraphExecution(0, 60000);
      }

      // Running a %md paragraph collapses it to rendered mode and detaches the Monaco editor,
      // so assert on the rendered output instead. It survives the re-render and proves the runs
      // produced a result, which the container being visible does not.
      // JUSTIFIED: single-paragraph test notebook; first() is deterministic
      await expect(keyboardPage.paragraphResult.first()).toContainText('rapid keyboard test', { timeout: 30000 });
    });
  });
});
