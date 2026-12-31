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

import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { AssistantConnectionError, type AssistantRunEvent } from '@/entities/assistant/model/assistantContract';
import { AssistantComposer } from '@/entities/assistant/ui/AssistantComposer';
import { ConversationHeader } from '@/entities/assistant/ui/ConversationHeader';
import { createAssistantFixture, type AssistantFixtureScenario } from '../fixtures/assistantFixture';
import { ASSISTANT_HISTORY_CONVERSATIONS, FIXTURE_NOW } from '../fixtures/assistantFixtureData';
import type { AssistantDataSource } from '../model/assistantDataSource';
import { useAssistantPanel } from '../model/useAssistantPanel';
import {
  AssistantConversationPanel as ConversationPanel,
  type AssistantConversationPanelProps
} from './AssistantConversationPanel';
import { ConversationMessages } from './ConversationMessages';

// Spy on the component functions inside the panel's memo boundaries, keeping their real implementations.
vi.mock('@/entities/assistant/ui/ConversationHeader', { spy: true });
vi.mock('./ConversationMessages', { spy: true });
vi.mock('@/entities/assistant/ui/AssistantComposer', { spy: true });

const AssistantConversationPanel = ({
  source,
  ...props
}: Omit<AssistantConversationPanelProps, 'panel' | 'scope'> & { source: AssistantDataSource }) => {
  const panel = useAssistantPanel(source);
  return <ConversationPanel {...props} panel={panel} scope={source} />;
};

const flush = async () => {
  await act(async () => {});
};

const deferred = () => {
  let resolve!: () => void;
  const promise = new Promise<void>(accept => {
    resolve = accept;
  });

  return { promise, resolve };
};

const input = () => screen.getByRole('textbox', { name: 'Question' }) as HTMLTextAreaElement;
const send = () => screen.getByRole('button', { name: 'Send' }) as HTMLButtonElement;
const listTrigger = () => screen.getByRole('button', { name: 'Open conversations' });
const messages = () => screen.getByRole('region', { name: 'Conversation messages' });

const mountPanel = async (source: AssistantDataSource, onKeyDown = vi.fn()) => {
  render(
    <div onKeyDown={onKeyDown}>
      <AssistantConversationPanel source={source} now={FIXTURE_NOW} />
    </div>
  );
  await flush();
  return { onKeyDown };
};

const select = async (title: string) => {
  fireEvent.click(listTrigger());
  fireEvent.click(screen.getByRole('button', { name: new RegExp(`^${title}`) }));
  await flush();
};

const submit = async (question: string) => {
  fireEvent.change(input(), { target: { value: question } });
  fireEvent.click(send());
  await flush();
};

const fixture = (scenario?: AssistantFixtureScenario) =>
  createAssistantFixture({ conversations: ASSISTANT_HISTORY_CONVERSATIONS, now: FIXTURE_NOW, scenario, delayMs: 0 });

const streamingFixture = () => {
  const source = fixture();
  const firstDelta = deferred();
  const secondDelta = deferred();
  const finish = deferred();
  const run = vi.fn(async function* (): AsyncIterable<AssistantRunEvent> {
    yield { type: 'run.started' };
    await firstDelta.promise;
    yield { type: 'message.delta', messageId: 'controlled-answer', delta: 'Only revenue A' };
    await secondDelta.promise;
    yield { type: 'message.delta', messageId: 'controlled-answer', delta: ' continues' };
    await finish.promise;
    yield { type: 'run.failed', message: 'Controlled run stopped.' };
  });

  return { source: { ...source, run }, run, firstDelta, secondDelta, finish };
};

describe('AssistantConversationPanel', () => {
  it('only runs the composer for draft edits and the message list for answer deltas', async () => {
    const harness = streamingFixture();
    await mountPanel(harness.source);
    await select('Revenue analysis');
    expect(ConversationHeader).toHaveBeenCalled();

    vi.clearAllMocks();
    fireEvent.change(input(), { target: { value: 'Compare regions' } });
    expect(AssistantComposer).toHaveBeenCalled();
    expect(ConversationHeader).not.toHaveBeenCalled();
    expect(ConversationMessages).not.toHaveBeenCalled();

    fireEvent.click(send());
    await flush();
    vi.clearAllMocks();
    await act(async () => harness.firstDelta.resolve());
    await act(async () => harness.secondDelta.resolve());
    expect(ConversationMessages).toHaveBeenCalled();
    expect(ConversationHeader).not.toHaveBeenCalled();
    expect(AssistantComposer).not.toHaveBeenCalled();
    expect(within(messages()).getByText('Only revenue A continues')).toBeTruthy();
    await act(async () => harness.finish.resolve());
  });

  it('keeps saved answers out of draft and streaming updates', async () => {
    const harness = streamingFixture();
    const renderAnswer = vi.fn((content: string) => <pre>{content}</pre>);
    render(<AssistantConversationPanel source={harness.source} now={FIXTURE_NOW} renderAnswer={renderAnswer} />);
    await flush();
    await select('Revenue analysis');

    const savedText = 'Revenue increased in all three regions, led by Europe.';
    const saved = within(messages()).getByText(savedText);
    renderAnswer.mockClear();
    fireEvent.change(input(), { target: { value: 'Compare regions' } });
    expect(input().value).toBe('Compare regions');
    expect(renderAnswer).not.toHaveBeenCalled();

    fireEvent.click(send());
    await flush();
    renderAnswer.mockClear();
    await act(async () => harness.firstDelta.resolve());
    const live = within(messages()).getByText('Only revenue A');
    await act(async () => harness.secondDelta.resolve());

    expect(renderAnswer).not.toHaveBeenCalledWith(savedText);
    expect(within(messages()).getByText(savedText)).toBe(saved);
    expect(within(messages()).getByText('Only revenue A continues')).toBe(live);
    expect(input().readOnly).toBe(true);
    await act(async () => harness.finish.resolve());
    expect(input().readOnly).toBe(false);
  });

  it('uses the supplied renderer for saved, streaming and failed partial answers', async () => {
    const harness = streamingFixture();
    render(
      <AssistantConversationPanel
        source={harness.source}
        now={FIXTURE_NOW}
        renderAnswer={content => <pre>{content}</pre>}
      />
    );
    await flush();
    await select('Revenue analysis');
    expect(within(messages()).getByText('Revenue increased in all three regions, led by Europe.').tagName).toBe('PRE');

    await submit('Render this streamed answer');
    await act(async () => harness.firstDelta.resolve());
    expect(within(messages()).getByText('Only revenue A').tagName).toBe('PRE');

    await act(async () => {
      harness.secondDelta.resolve();
      harness.finish.resolve();
    });
    expect(within(messages()).getByText('Only revenue A continues').tagName).toBe('PRE');
    expect(within(messages()).getByText('Controlled run stopped.')).toBeTruthy();
  });

  it('updates answer rendering without losing the draft or selected conversation and uses it after completion', async () => {
    const source = fixture();
    const createConversation = vi.spyOn(source.api, 'createConversation');
    const { rerender } = render(
      <AssistantConversationPanel source={source} now={FIXTURE_NOW} renderAnswer={content => <pre>{content}</pre>} />
    );
    await flush();
    await select('Notebook summary');
    fireEvent.change(input(), { target: { value: 'Keep this question' } });

    rerender(
      <AssistantConversationPanel
        source={source}
        now={FIXTURE_NOW}
        renderAnswer={content => <blockquote>{content}</blockquote>}
      />
    );
    await flush();
    expect(input().value).toBe('Keep this question');
    expect(within(messages()).getByText('This notebook compares monthly revenue across regions.').tagName).toBe(
      'BLOCKQUOTE'
    );
    await submit('Keep this question');

    expect(createConversation).not.toHaveBeenCalled();
    expect(within(messages()).getByText(/Revenue grew \*\*12%\*\*/).tagName).toBe('BLOCKQUOTE');
    expect(within(messages()).queryByRole('table')).toBeNull();
  });

  it('restores the conversation filter after selecting a result and lets the user clear it', async () => {
    const source = fixture();
    await mountPanel(source);
    const search = () => screen.getByRole('textbox', { name: 'Search conversations' }) as HTMLInputElement;
    fireEvent.click(listTrigger());
    fireEvent.change(search(), { target: { value: 'Revenue' } });
    fireEvent.click(screen.getByRole('button', { name: 'Revenue analysis' }));
    await flush();

    vi.spyOn(source.api, 'listConversations').mockResolvedValueOnce([
      ...ASSISTANT_HISTORY_CONVERSATIONS.map(item => item.conversation),
      { ...ASSISTANT_HISTORY_CONVERSATIONS[0].conversation, id: 'new', title: 'Revenue forecast' }
    ]);
    fireEvent.click(listTrigger());
    await flush();
    expect(search().value).toBe('Revenue');
    expect(screen.getByRole('button', { name: 'Revenue forecast' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Revenue analysis' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: /^Notebook summary/ })).toBeNull();

    fireEvent.change(search(), { target: { value: '' } });
    expect(screen.getByRole('button', { name: /^Notebook summary/ })).toBeTruthy();
  });

  it('forgets the conversation filter when the notebook changes', async () => {
    const { rerender } = render(<AssistantConversationPanel source={fixture()} now={FIXTURE_NOW} />);
    await flush();
    fireEvent.click(listTrigger());
    fireEvent.change(screen.getByRole('textbox', { name: 'Search conversations' }), { target: { value: 'Revenue' } });

    rerender(<AssistantConversationPanel source={fixture()} now={FIXTURE_NOW} />);
    await flush();
    fireEvent.click(listTrigger());
    await flush();
    const search = screen.getByRole('textbox', { name: 'Search conversations' }) as HTMLInputElement;
    expect(search.value).toBe('');
    expect(screen.getByRole('button', { name: /^Notebook summary/ })).toBeTruthy();
  });

  it('opens saved conversations and restores the trigger after select, Back and Escape without closing the shell', async () => {
    const source = fixture();
    const getMessages = vi.spyOn(source.api, 'getMessages');
    const listConversations = vi.spyOn(source.api, 'listConversations');
    const { onKeyDown } = await mountPanel(source);

    await select('Revenue analysis');
    expect(listConversations).toHaveBeenCalledTimes(1);

    expect(screen.getByText('Revenue increased in all three regions, led by Europe.')).toBeTruthy();
    expect(document.activeElement).toBe(listTrigger());

    fireEvent.change(input(), { target: { value: 'Keep my selected draft' } });

    fireEvent.click(listTrigger());

    expect(screen.getByRole('button', { name: /^Revenue analysis/ }).getAttribute('aria-current')).toBe('true');

    fireEvent.click(screen.getByRole('button', { name: 'Back' }));

    expect(input().value).toBe('Keep my selected draft');
    expect(document.activeElement).toBe(listTrigger());
    await flush();

    fireEvent.click(listTrigger());
    const search = screen.getByRole('textbox', { name: 'Search conversations' });
    search.focus();
    fireEvent.keyDown(search, { key: 'Escape' });

    expect(screen.queryByRole('textbox', { name: 'Search conversations' })).toBeNull();
    expect(input().value).toBe('Keep my selected draft');
    expect(document.activeElement).toBe(listTrigger());
    expect(onKeyDown).not.toHaveBeenCalled();
    expect(getMessages.mock.calls).toEqual([['c1']]);
    expect(listConversations).toHaveBeenCalledTimes(3);

    fireEvent.keyDown(input(), { key: 'ArrowLeft' });

    expect(onKeyDown).toHaveBeenCalledTimes(1);
  });

  it('renders a saved answer whose opaque id matches an object property', async () => {
    const source = fixture();
    vi.spyOn(source.api, 'getMessages').mockResolvedValueOnce({
      messages: [
        {
          id: 'constructor',
          role: 'assistant',
          segments: [{ id: 'saved-segment', content: 'This saved answer must remain visible.' }]
        }
      ],
      cursor: null
    });
    await mountPanel(source);

    await select('Revenue analysis');

    expect(within(messages()).getByText('This saved answer must remain visible.')).toBeTruthy();
  });

  it.each([
    [0, 'before delta'],
    [0, 'after delta'],
    [0, 'after idle'],
    [1, 'before delta'],
    [1, 'after delta'],
    [1, 'after idle']
  ])('preserves upward wheel input after %i deltas (native scroll: %s)', async (priorDeltas, timing) => {
    const height = vi.spyOn(Element.prototype, 'clientHeight', 'get').mockReturnValue(100);
    const width = vi.spyOn(Element.prototype, 'clientWidth', 'get').mockReturnValue(300);
    const scrollHeight = vi.spyOn(Element.prototype, 'scrollHeight', 'get').mockReturnValue(800);
    const createRange = document.createRange.bind(document);
    const range = vi
      .spyOn(document, 'createRange')
      .mockImplementation(() =>
        Object.assign(createRange(), { getBoundingClientRect: () => new DOMRect(0, 200, 20, 16) })
      );
    const harness = streamingFixture();
    vi.spyOn(harness.source.api, 'listConversations').mockResolvedValue([]);

    try {
      await mountPanel(harness.source);
      await submit('Stream a long answer');
      if (priorDeltas) await act(async () => harness.firstDelta.resolve());
      const viewport = messages();
      expect(viewport.scrollTop).toBe(700);
      const answerRow = within(viewport)
        .getByRole('article', { name: 'Assistant answer' })
        .closest('[data-message-key]')!;
      vi.spyOn(answerRow, 'getBoundingClientRect').mockImplementation(
        () => new DOMRect(0, 600 - viewport.scrollTop, 300, 100)
      );

      vi.useFakeTimers();
      const moved = timing === 'before delta';
      fireEvent.wheel(viewport, { deltaY: -100 });
      if (moved) viewport.scrollTop = 600;
      scrollHeight.mockReturnValue(900);
      await act(async () => (priorDeltas ? harness.secondDelta : harness.firstDelta).resolve());
      const answer = priorDeltas ? 'Only revenue A continues' : 'Only revenue A';
      expect(within(viewport).getByText(answer)).toBeTruthy();
      if (timing === 'after idle') await act(async () => vi.runOnlyPendingTimersAsync());
      expect(viewport.scrollTop).toBe(moved ? 600 : 700);
      if (!moved) {
        viewport.scrollTop = 600;
        fireEvent.scroll(viewport);
      }
      expect(screen.getByRole('button', { name: 'Jump to latest' }).dataset.available).toBe('true');
      expect(viewport.scrollTop).toBe(600);
    } finally {
      vi.useRealTimers();
      await act(async () => {
        harness.firstDelta.resolve();
        harness.secondDelta.resolve();
        harness.finish.resolve();
      });
      height.mockRestore();
      width.mockRestore();
      scrollHeight.mockRestore();
      range.mockRestore();
    }
  });

  it('resumes following after an upward wheel does not move the viewport', async () => {
    const height = vi.spyOn(Element.prototype, 'clientHeight', 'get').mockReturnValue(100);
    const width = vi.spyOn(Element.prototype, 'clientWidth', 'get').mockReturnValue(300);
    const scrollHeight = vi.spyOn(Element.prototype, 'scrollHeight', 'get').mockReturnValue(800);
    const harness = streamingFixture();
    vi.spyOn(harness.source.api, 'listConversations').mockResolvedValue([]);

    try {
      await mountPanel(harness.source);
      await submit('Stream a long answer');
      const viewport = messages();
      expect(viewport.scrollTop).toBe(700);

      vi.useFakeTimers();
      fireEvent.wheel(viewport, { deltaY: -100 });
      scrollHeight.mockReturnValue(900);
      await act(async () => harness.firstDelta.resolve());
      expect(viewport.scrollTop).toBe(700);

      await act(async () => vi.runOnlyPendingTimersAsync());
      expect(viewport.scrollTop).toBe(700);
      scrollHeight.mockReturnValue(1000);
      await act(async () => harness.secondDelta.resolve());
      expect(viewport.scrollTop).toBe(900);
      expect(screen.getByRole('button', { name: 'Jump to latest' }).dataset.available).toBeUndefined();
    } finally {
      vi.useRealTimers();
      await act(async () => {
        harness.firstDelta.resolve();
        harness.secondDelta.resolve();
        harness.finish.resolve();
      });
      height.mockRestore();
      width.mockRestore();
      scrollHeight.mockRestore();
    }
  });

  it('loads earlier history after a rejected send supersedes its pending page request', async () => {
    // Make the viewport eligible for automatic history loading.
    const height = vi.spyOn(Element.prototype, 'clientHeight', 'get').mockReturnValue(100);
    const width = vi.spyOn(Element.prototype, 'clientWidth', 'get').mockReturnValue(100);
    const earlier = deferred();

    try {
      const source = fixture('send-rejection');
      const run = vi.spyOn(source, 'run');
      const getMessages = source.api.getMessages;
      let pending = true;
      vi.spyOn(source.api, 'getMessages').mockImplementation(async (id, before) => {
        if (before && pending) {
          pending = false;
          await earlier.promise;
        }
        return getMessages(id, before);
      });
      await mountPanel(source);

      await select('Revenue analysis');

      expect(source.api.getMessages).toHaveBeenCalledWith('c1', 'c1:earlier');
      expect(screen.getByText('Loading earlier messages…')).toBeTruthy();
      expect(input().disabled).toBe(false);
      expect(input().readOnly).toBe(false);

      fireEvent.change(input(), { target: { value: 'A question rejected before acceptance' } });

      expect(send().matches(':disabled')).toBe(false);

      fireEvent.click(send());
      await flush();

      expect(run).toHaveBeenCalledExactlyOnceWith(
        'c1',
        'A question rejected before acceptance',
        expect.any(AbortSignal)
      );

      await act(async () => earlier.resolve());

      expect(await within(messages()).findByText('I checked the regional revenue paragraph.')).toBeTruthy();
      expect(input().value).toBe('A question rejected before acceptance');
    } finally {
      earlier.resolve();
      height.mockRestore();
      width.mockRestore();
    }
  });

  it('keeps initial and repeated New local, preserving its draft until the first send', async () => {
    const source = fixture();
    const create = vi.spyOn(source.api, 'createConversation');
    const run = vi.spyOn(source, 'run');
    await mountPanel(source);

    fireEvent.click(screen.getByRole('button', { name: 'New conversation' }));
    fireEvent.change(input(), { target: { value: 'Local draft question' } });
    await select('Notebook summary');
    fireEvent.click(screen.getByRole('button', { name: 'New conversation' }));

    expect(input().value).toBe('Local draft question');

    fireEvent.click(screen.getByRole('button', { name: 'New conversation' }));

    expect(create).not.toHaveBeenCalled();
    expect(run).not.toHaveBeenCalled();

    fireEvent.click(send());
    await flush();

    expect(create).toHaveBeenCalledTimes(1);
    expect(run).toHaveBeenCalledWith('c4', 'Local draft question', expect.any(AbortSignal));
    expect(screen.getAllByRole('article', { name: 'Your question' })).toHaveLength(1);
    expect(
      within(screen.getByRole('article', { name: 'Your question' })).getByText('Local draft question')
    ).toBeTruthy();
    expect(screen.getAllByRole('article', { name: 'Assistant answer' })).toHaveLength(1);
    expect(screen.getByRole('table')).toBeTruthy();
    expect(screen.getByText('12%', { selector: 'strong' })).toBeTruthy();
  });

  it('disables only New during creation, including the list, and enables it before the accepted run finishes', async () => {
    const source = fixture();
    const creation = deferred();
    const acceptance = deferred();
    const create = source.api.createConversation;
    source.api.createConversation = async body => {
      await creation.promise;
      return create(body);
    };
    source.run = async function* () {
      await acceptance.promise;
      yield { type: 'run.started' };
      yield { type: 'run.failed', message: 'Controlled completion.' };
    };
    await mountPanel(source);

    await submit('Create this draft');

    expect(screen.getByRole('button', { name: 'New conversation' }).matches(':disabled')).toBe(true);

    await select('Notebook summary');

    expect(input().disabled).toBe(false);

    fireEvent.change(input(), { target: { value: 'Existing conversation remains editable' } });

    expect(send().matches(':disabled')).toBe(false);
    expect(screen.getByRole('button', { name: 'New conversation' }).matches(':disabled')).toBe(true);

    fireEvent.click(listTrigger());

    expect(screen.getByRole('button', { name: 'New conversation' }).matches(':disabled')).toBe(true);

    await act(async () => creation.resolve());

    expect(screen.getByRole('button', { name: 'New conversation' }).matches(':disabled')).toBe(false);

    fireEvent.click(screen.getByRole('button', { name: 'Back' }));

    expect(input().value).toBe('Existing conversation remains editable');

    fireEvent.click(screen.getByRole('button', { name: 'New conversation' }));

    expect(input().value).toBe('');

    await act(async () => acceptance.resolve());
  });

  it('preserves question selection and expanded tool focus through completion and saved history', async () => {
    const source = fixture();
    const completion = deferred();
    const history = deferred();
    const originalRun = source.run;
    const originalGetMessages = source.api.getMessages;
    source.run = async function* (id, content, signal) {
      for await (const event of originalRun(id, content, signal)) {
        if (event.type === 'run.completed') await completion.promise;
        yield event;
      }
    };
    vi.spyOn(source.api, 'getMessages').mockImplementationOnce(async id => {
      await history.promise;
      return originalGetMessages(id);
    });
    await mountPanel(source);

    await submit('Keep this question selected');

    const summary = screen.getByText('Used 1 tool');
    summary.closest('details')!.open = true;
    summary.focus();
    const selection = window.getSelection()!;
    const range = document.createRange();
    range.selectNodeContents(screen.getByText('Keep this question selected'));
    selection.removeAllRanges();
    selection.addRange(range);

    await act(async () => completion.resolve());

    expect(within(messages()).queryByText('Loading conversation…')).toBeNull();
    expect(screen.getByText('Used 1 tool').closest('details')!.open).toBe(true);
    expect(document.activeElement).toBe(summary);
    expect(selection.toString()).toBe('Keep this question selected');

    await act(async () => history.resolve());

    expect(screen.getByText('Used 1 tool').closest('details')!.open).toBe(true);
    expect(document.activeElement).toBe(summary);
    expect(selection.toString()).toBe('Keep this question selected');
    expect(
      within(messages())
        .getAllByRole('article')
        .map(article => article.getAttribute('aria-label'))
    ).toEqual(['Your question', 'Assistant answer']);

    selection.removeAllRanges();
  });

  it('keeps an earlier identical question selected when another send overtakes its history refresh', async () => {
    const source = fixture();
    const history = deferred();
    const originalGetMessages = source.api.getMessages;
    vi.spyOn(source.api, 'getMessages').mockImplementationOnce(async id => {
      await history.promise;
      return originalGetMessages(id);
    });
    await mountPanel(source);
    await submit('Repeated question');

    const summary = screen.getByText('Used 1 tool');
    summary.closest('details')!.open = true;
    const selection = window.getSelection()!;
    const range = document.createRange();
    range.selectNodeContents(screen.getByText('Repeated question'));
    selection.removeAllRanges();
    selection.addRange(range);

    try {
      await submit('Repeated question');

      expect(within(messages()).getAllByText('Repeated question')).toHaveLength(2);
      expect(selection.toString()).toBe('Repeated question');
      expect(within(messages()).getAllByText('Used 1 tool')[0].closest('details')!.open).toBe(true);

      await act(async () => history.resolve());

      expect(within(messages()).getAllByText('Repeated question')).toHaveLength(2);
      expect(selection.toString()).toBe('Repeated question');
    } finally {
      await act(async () => history.resolve());
      selection.removeAllRanges();
    }
  });

  it('cancels deletion without calling the API, and removes the real fixture conversation only after confirmation', async () => {
    const source = fixture();
    const remove = vi.spyOn(source.api, 'deleteConversation');
    await mountPanel(source);
    await select('Revenue analysis');

    fireEvent.click(screen.getByRole('button', { name: 'Delete Revenue analysis' }));

    const dialog = screen.getByRole('dialog', { name: 'Delete conversation' });
    expect(remove).not.toHaveBeenCalled();

    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));

    expect(screen.queryByRole('dialog')).toBeNull();
    expect(remove).not.toHaveBeenCalled();
    expect(screen.getByText('Revenue increased in all three regions, led by Europe.')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Delete Revenue analysis' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete conversation' }));
    await flush();

    expect(remove).toHaveBeenCalledExactlyOnceWith('c1');
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.queryByText('Revenue increased in all three regions, led by Europe.')).toBeNull();

    fireEvent.click(listTrigger());

    expect(screen.queryByRole('button', { name: /^Revenue analysis/ })).toBeNull();
    expect((await source.api.listConversations()).map(item => item.id)).toEqual(['c2', 'c3']);
  });

  it('consumes modal Escape without deleting or bubbling to the shell', async () => {
    const source = fixture();
    const remove = vi.spyOn(source.api, 'deleteConversation');
    const { onKeyDown } = await mountPanel(source);
    await select('Revenue analysis');

    fireEvent.click(screen.getByRole('button', { name: 'Delete Revenue analysis' }));

    const cancel = within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancel' });
    expect(document.activeElement).toBe(cancel);

    fireEvent.keyDown(cancel, { key: 'Escape' });

    expect(screen.queryByRole('dialog')).toBeNull();
    expect(remove).not.toHaveBeenCalled();
    expect(onKeyDown).not.toHaveBeenCalled();
    expect(screen.getByText('Revenue increased in all three regions, led by Europe.')).toBeTruthy();
  });

  it('shows a delete rejection and retains the conversation rather than pretending it was removed', async () => {
    const source = fixture();
    const remove = vi
      .spyOn(source.api, 'deleteConversation')
      .mockRejectedValueOnce(new Error('Cannot delete this conversation.'));
    await mountPanel(source);

    fireEvent.click(listTrigger());
    fireEvent.click(screen.getByRole('button', { name: 'Delete Revenue analysis' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete conversation' }));
    await flush();

    expect(remove).toHaveBeenCalledExactlyOnceWith('c1');
    expect(
      screen.getAllByRole('alert').some(alert => alert.textContent?.includes('Cannot delete this conversation.'))
    ).toBe(true);
    expect(screen.getByRole('button', { name: /^Revenue analysis/ })).toBeTruthy();
    expect((await source.api.listConversations()).some(item => item.id === 'c1')).toBe(true);
  });

  it('refreshes the reopened list and reuses its pending request across another reopen', async () => {
    const source = fixture();
    const pending = deferred();
    const list = vi.spyOn(source.api, 'listConversations');
    const readList = source.api.listConversations;
    await mountPanel(source);
    fireEvent.click(listTrigger());

    const back = () => screen.getByRole('button', { name: 'Back' });
    const removed = () => screen.queryByRole('button', { name: /^Revenue analysis/ });
    const added = () => screen.queryByRole('button', { name: /^From another tab/ });
    expect(list).toHaveBeenCalledTimes(1);
    expect(removed()).toBeTruthy();
    fireEvent.click(back());

    await source.api.createConversation({ title: 'From another tab' });
    await source.api.deleteConversation('c1');
    const snapshot = await readList();
    list.mockClear();
    list.mockImplementationOnce(async () => {
      await pending.promise;
      return snapshot;
    });

    fireEvent.click(listTrigger());
    expect(list).toHaveBeenCalledTimes(1);
    expect(screen.getByText('Loading conversations…')).toBeTruthy();
    expect(removed()).toBeTruthy();
    expect(added()).toBeNull();
    fireEvent.click(back());
    fireEvent.click(listTrigger());
    expect(list).toHaveBeenCalledTimes(1);

    await act(async () => pending.resolve());

    expect(removed()).toBeNull();
    expect(added()).toBeTruthy();
    expect(screen.queryByText('Loading conversations…')).toBeNull();
    expect(list).toHaveBeenCalledTimes(1);
  });

  it.each(['removed row', 'surviving row', 'external control', 'delete dialog'] as const)(
    'restores focus on list row removal only when focus is lost (focused: %s)',
    async focusTarget => {
      const source = fixture();
      const refresh = deferred();
      const list = vi.spyOn(source.api, 'listConversations');
      render(
        <>
          <AssistantConversationPanel source={source} now={FIXTURE_NOW} />
          <button type="button">Notebook action</button>
        </>
      );
      await flush();
      fireEvent.click(listTrigger());
      fireEvent.click(screen.getByRole('button', { name: 'Back' }));
      list.mockImplementationOnce(async () => {
        await refresh.promise;
        return ASSISTANT_HISTORY_CONVERSATIONS.map(item => item.conversation).filter(item => item.id !== 'c1');
      });
      fireEvent.click(listTrigger());

      const back = screen.getByRole('button', { name: 'Back' });
      const removed = screen.getByRole('button', { name: /^Revenue analysis/ });
      let focused: HTMLElement;
      if (focusTarget === 'delete dialog') {
        fireEvent.click(screen.getByRole('button', { name: 'Delete Notebook summary' }));
        focused = within(screen.getByRole('dialog', { name: 'Delete conversation' })).getByRole('button', {
          name: 'Cancel'
        });
      } else {
        focused = {
          'removed row': removed,
          'surviving row': screen.getByRole('button', { name: /^Notebook summary/ }),
          'external control': screen.getByRole('button', { name: 'Notebook action' })
        }[focusTarget];
        focused.focus();
      }
      expect(document.activeElement).toBe(focused);

      await act(async () => refresh.resolve());

      expect(removed.isConnected).toBe(false);
      expect(document.activeElement).toBe(focusTarget === 'removed row' ? back : focused);
    }
  );

  it('keeps cached rows on a failed reopen and reloads the list on retry', async () => {
    const source = fixture();
    const list = vi.spyOn(source.api, 'listConversations');
    await mountPanel(source);
    fireEvent.click(listTrigger());
    fireEvent.click(screen.getByRole('button', { name: 'Back' }));

    await source.api.createConversation({ title: 'Available after retry' });
    list.mockRejectedValueOnce(new Error('Conversation refresh unavailable.'));
    fireEvent.click(listTrigger());
    await flush();

    expect(screen.getByRole('alert').textContent).toContain('Conversation refresh unavailable.');
    expect(screen.getByRole('button', { name: /^Revenue analysis/ })).toBeTruthy();
    expect(screen.queryByRole('button', { name: /^Available after retry/ })).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Retry loading conversations' }));
    await flush();

    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.getByRole('button', { name: /^Available after retry/ })).toBeTruthy();
    expect(screen.getByRole('button', { name: /^Revenue analysis/ })).toBeTruthy();
    expect(list).toHaveBeenCalledTimes(3);
  });

  it('shows empty and search no-match states only after the initial list loads', async () => {
    const source = fixture();
    const initial = deferred();
    const list = vi.spyOn(source.api, 'listConversations').mockImplementationOnce(async () => {
      await initial.promise;
      return [];
    });
    await mountPanel(source);
    fireEvent.click(listTrigger());
    fireEvent.click(screen.getByRole('button', { name: 'Back' }));
    fireEvent.click(listTrigger());
    expect(list).toHaveBeenCalledTimes(1);

    const search = screen.getByRole('textbox', { name: 'Search conversations' });
    expect(screen.getByText('Loading conversations…')).toBeTruthy();
    expect(screen.queryByText('No conversations yet.')).toBeNull();
    fireEvent.change(search, { target: { value: 'Revenue' } });
    expect(screen.queryByText('No conversations match your search.')).toBeNull();

    await act(async () => initial.resolve());

    expect(screen.queryByText('Loading conversations…')).toBeNull();
    expect(screen.getByText('No conversations match your search.')).toBeTruthy();
    fireEvent.change(search, { target: { value: '' } });
    expect(screen.getByText('No conversations yet.')).toBeTruthy();
  });

  it('keeps a locally created row visible while the initial list is pending', async () => {
    const source = fixture('send-rejection');
    const initial = deferred();
    vi.spyOn(source.api, 'listConversations').mockImplementationOnce(async () => {
      await initial.promise;
      return ASSISTANT_HISTORY_CONVERSATIONS.map(item => item.conversation);
    });
    await mountPanel(source);
    await submit('Create a local row');
    fireEvent.click(listTrigger());

    expect(screen.getByText('Loading conversations…')).toBeTruthy();
    expect(screen.getByRole('listitem').textContent).toContain('New conversation');
    const search = screen.getByRole('textbox', { name: 'Search conversations' });
    fireEvent.change(search, { target: { value: 'Revenue' } });
    expect(screen.queryByText('No conversations match your search.')).toBeNull();

    await act(async () => initial.resolve());

    expect(screen.getByRole('button', { name: /^Revenue analysis/ })).toBeTruthy();
    fireEvent.change(search, { target: { value: 'New conversation' } });
    expect(screen.getByRole('listitem').textContent).toContain('New conversation');
  });

  it.each([false, true])('recovers the list without closing the panel or losing the draft (empty=%s)', async empty => {
    const source = fixture();
    const retry = deferred();
    const recovery = deferred();
    const originalList = source.api.listConversations;
    const list = vi
      .spyOn(source.api, 'listConversations')
      .mockRejectedValueOnce(new Error('Conversations unavailable.'))
      .mockImplementationOnce(async () => {
        await retry.promise;
        throw new Error('Conversations are still unavailable.');
      })
      .mockImplementationOnce(async () => {
        await recovery.promise;
        return empty ? [] : originalList();
      });
    const create = vi.spyOn(source.api, 'createConversation');
    const run = vi.spyOn(source, 'run');
    await mountPanel(source);
    expect(screen.getByRole('alert').textContent).toContain('Conversations unavailable.');
    fireEvent.change(input(), { target: { value: 'Keep this draft through list recovery' } });
    fireEvent.click(listTrigger());
    expect(screen.getByRole('alert').textContent).toContain('Conversations unavailable.');
    expect(screen.queryByText('No conversations yet.')).toBeNull();
    const search = screen.getByRole('textbox', { name: 'Search conversations' });
    fireEvent.change(search, { target: { value: 'Revenue' } });
    expect(screen.queryByText('No conversations match your search.')).toBeNull();
    fireEvent.change(search, { target: { value: '' } });

    const retryButton = () => screen.getByRole('button', { name: 'Retry loading conversations' });
    fireEvent.click(retryButton());
    await flush();

    expect(retryButton().matches(':disabled')).toBe(true);
    expect(screen.getByText('Loading conversations…')).toBeTruthy();
    expect(screen.queryByText('No conversations yet.')).toBeNull();
    fireEvent.change(search, { target: { value: 'Revenue' } });
    expect(screen.queryByText('No conversations match your search.')).toBeNull();
    fireEvent.change(search, { target: { value: '' } });
    fireEvent.click(retryButton());
    expect(list).toHaveBeenCalledTimes(2);
    await act(async () => retry.resolve());

    expect(screen.getByRole('alert').textContent).toContain('Conversations are still unavailable.');
    expect(retryButton().matches(':disabled')).toBe(false);
    fireEvent.click(retryButton());
    expect(screen.getByText('Loading conversations…')).toBeTruthy();
    expect(screen.queryByText('No conversations yet.')).toBeNull();
    await act(async () => recovery.resolve());

    expect(list).toHaveBeenCalledTimes(3);
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.queryByText('Loading conversations…')).toBeNull();
    expect(!!screen.queryByText('No conversations yet.')).toBe(empty);
    expect(!!screen.queryByRole('button', { name: /^Revenue analysis/ })).toBe(!empty);
    fireEvent.click(screen.getByRole('button', { name: 'Back' }));
    expect(input().value).toBe('Keep this draft through list recovery');
    expect(create).not.toHaveBeenCalled();
    expect(run).not.toHaveBeenCalled();

    if (!empty) await select('Revenue analysis');
    expect(!!within(messages()).queryByText('Which region should we investigate next?')).toBe(!empty);
  });

  it('shows create failure, retains the draft, and retries creation only on an explicit send', async () => {
    const source = fixture('create-failure');
    const create = vi.spyOn(source.api, 'createConversation');
    const run = vi.spyOn(source, 'run');
    await mountPanel(source);

    await submit('Retain this question');

    expect(screen.getByRole('alert').textContent).toContain('could not create the conversation');
    expect(input().value).toBe('Retain this question');
    expect(create).toHaveBeenCalledTimes(1);
    expect(run).not.toHaveBeenCalled();
    expect(send().matches(':disabled')).toBe(false);

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await flush();

    expect(create).toHaveBeenCalledTimes(2);
    expect(run).toHaveBeenCalledExactlyOnceWith('c4', 'Retain this question', expect.any(AbortSignal));
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('retries a rejected first send using its confirmed conversation id without creating another conversation', async () => {
    const source = fixture('send-rejection');
    const create = vi.spyOn(source.api, 'createConversation');
    const run = vi.spyOn(source, 'run');
    await mountPanel(source);

    await submit('Retry the same conversation');

    expect(screen.getByRole('alert').textContent).toContain('could not accept this message');
    expect(input().value).toBe('Retry the same conversation');
    expect(send().matches(':disabled')).toBe(false);

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await flush();

    expect(create).toHaveBeenCalledTimes(1);
    expect(run.mock.calls.map(([id]) => id)).toEqual(['c4', 'c4']);
    expect(screen.getAllByRole('article', { name: 'Your question' })).toHaveLength(1);
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('keeps an unknown draft editable and reloads only on explicit recovery without automatically resending', async () => {
    const source = fixture('unknown');
    const run = vi.spyOn(source, 'run');
    const getMessages = vi.spyOn(source.api, 'getMessages');
    await mountPanel(source);

    await submit('Was this accepted?');

    expect(input().value).toBe('Was this accepted?');
    expect(input().disabled).toBe(false);

    fireEvent.change(input(), { target: { value: 'My next explicit question' } });

    expect(input().value).toBe('My next explicit question');
    expect(send().matches(':disabled')).toBe(false);
    expect(run).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole('button', { name: 'Reload conversation' }));
    await flush();

    expect(getMessages).toHaveBeenCalledExactlyOnceWith('c4');
    expect(screen.getByRole('article', { name: 'Your question' }).textContent).toContain('Was this accepted?');
    expect(input().value).toBe('My next explicit question');
    expect(send().matches(':disabled')).toBe(false);
    expect(run).toHaveBeenCalledTimes(1);

    fireEvent.click(send());
    await flush();

    expect(run).toHaveBeenCalledTimes(2);
    expect(run.mock.calls[1][0]).toBe('c4');
    expect(run.mock.calls[1][1]).toBe('My next explicit question');
  });

  it('allows an explicit normal Send immediately after an unknown outcome without a history prerequisite', async () => {
    const source = fixture('unknown');
    const run = vi.spyOn(source, 'run');
    const create = vi.spyOn(source.api, 'createConversation');
    const getMessages = vi.spyOn(source.api, 'getMessages');
    await mountPanel(source);

    await submit('First question with unknown acceptance');

    expect(run).toHaveBeenCalledTimes(1);
    expect(getMessages).not.toHaveBeenCalled();

    fireEvent.change(input(), { target: { value: 'Explicit next question' } });

    expect(send().matches(':disabled')).toBe(false);

    fireEvent.click(send());
    await flush();

    expect(create).toHaveBeenCalledTimes(1);
    expect(run.mock.calls.map(([id, question]) => [id, question])).toEqual([
      ['c4', 'First question with unknown acceptance'],
      ['c4', 'Explicit next question']
    ]);
    expect(screen.getByRole('table')).toBeTruthy();
  });

  it('retries the edited draft after an accepted failure without requiring a history reload', async () => {
    const source = fixture('run-failure');
    const run = vi.spyOn(source, 'run');
    const getMessages = vi.spyOn(source.api, 'getMessages');
    await mountPanel(source);

    await submit('Read the revenue data');

    expect(screen.getAllByRole('alert').some(alert => alert.textContent?.includes('stopped while reading'))).toBe(true);
    expect(input().value).toBe('Read the revenue data');
    expect(send().matches(':disabled')).toBe(false);
    expect(run).toHaveBeenCalledTimes(1);
    expect(getMessages).not.toHaveBeenCalled();

    const failedAnswer = within(messages()).getByRole('article', { name: /^Assistant answer$/ });

    fireEvent.change(input(), { target: { value: 'Read only the Europe revenue data' } });

    expect(failedAnswer.isConnected).toBe(true);
    expect(failedAnswer.textContent).toContain('stopped while reading');

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await flush();

    expect(run).toHaveBeenCalledTimes(2);
    expect(run.mock.calls.map(([id, question]) => [id, question])).toEqual([
      ['c4', 'Read the revenue data'],
      ['c4', 'Read only the Europe revenue data']
    ]);
    expect(within(messages()).getByText('Read only the Europe revenue data', { exact: true })).toBeTruthy();
    expect(screen.getByRole('table')).toBeTruthy();
    expect(input().value).toBe('');
  });

  it('uses the current source for answer recovery after the panel source changes', async () => {
    const first = fixture('run-failure');
    const second = fixture('run-failure');
    const firstRun = vi.spyOn(first, 'run');
    const secondRun = vi.spyOn(second, 'run');
    const view = render(<AssistantConversationPanel source={first} now={FIXTURE_NOW} />);
    await flush();
    await submit('Question for the first source');

    view.rerender(<AssistantConversationPanel source={second} now={FIXTURE_NOW} />);
    await flush();
    await submit('Question for the second source');
    fireEvent.change(input(), { target: { value: 'Retry in the second source' } });

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await flush();

    expect(firstRun).toHaveBeenCalledTimes(1);
    expect(secondRun.mock.calls.map(([, question]) => question)).toEqual([
      'Question for the second source',
      'Retry in the second source'
    ]);
    expect(within(messages()).getByText('Retry in the second source', { exact: true })).toBeTruthy();
    expect(within(messages()).queryByText('Question for the first source', { exact: true })).toBeNull();
    expect(screen.getByRole('table')).toBeTruthy();
  });

  it('keeps a late A stream out of B and returns to A without starting a second consumer', async () => {
    const harness = streamingFixture();
    const getMessages = vi.spyOn(harness.source.api, 'getMessages');
    await mountPanel(harness.source);
    await select('Revenue analysis');
    await submit('Question for A');
    await select('Notebook summary');
    fireEvent.change(input(), { target: { value: 'Question for B' } });
    input().focus();
    const focusedComposer = input();

    await act(async () => harness.firstDelta.resolve());

    expect(screen.queryByText('Only revenue A')).toBeNull();
    expect(screen.getByText('This notebook compares monthly revenue across regions.')).toBeTruthy();
    expect(input().value).toBe('Question for B');
    expect(document.activeElement).toBe(focusedComposer);

    const loads = getMessages.mock.calls.length;
    await select('Revenue analysis');

    expect(screen.getByText('Only revenue A')).toBeTruthy();
    expect(harness.run).toHaveBeenCalledTimes(1);
    expect(getMessages).toHaveBeenCalledTimes(loads);

    await act(async () => {
      harness.secondDelta.resolve();
      harness.finish.resolve();
    });
  });

  it('disables the composer for read-only history without interpreting it as an active run', async () => {
    const source = fixture();
    const run = vi.spyOn(source, 'run');
    await mountPanel(source);

    await select('Shared analysis');

    expect(screen.getByText('This shared conversation can be read, but not changed.')).toBeTruthy();
    expect(input().disabled).toBe(true);
    expect(send().matches(':disabled')).toBe(true);
    expect(screen.queryByRole('button', { name: 'Delete Shared analysis' })).toBeNull();
    expect(screen.queryByText('Thinking…')).toBeNull();

    fireEvent.submit(input().form!);

    expect(run).not.toHaveBeenCalled();
  });

  it.each(['button', 'Enter'] as const)(
    'preserves the draft through initial history failure and retry, then submits with %s',
    async method => {
      const source = fixture();
      const initial = deferred();
      const retry = deferred();
      const originalGetMessages = source.api.getMessages;
      const getMessages = vi
        .spyOn(source.api, 'getMessages')
        .mockImplementationOnce(async () => {
          await initial.promise;
          throw new Error('Saved history is unavailable.');
        })
        .mockImplementationOnce(async id => {
          await retry.promise;
          return originalGetMessages(id);
        });
      const run = vi.spyOn(source, 'run');
      await mountPanel(source);
      await select('Revenue analysis');

      fireEvent.change(input(), { target: { value: 'Keep this draft after the failed lookup' } });
      await act(async () => initial.resolve());

      expect(screen.getByRole('alert').textContent).toContain('Saved history is unavailable.');
      expect(input().value).toBe('Keep this draft after the failed lookup');
      expect(input().disabled).toBe(false);
      expect(input().readOnly).toBe(false);
      expect(send().matches(':disabled')).toBe(true);

      fireEvent.change(input(), { target: { value: 'Edited question after lookup failure' } });
      fireEvent.click(send());
      fireEvent.keyDown(input(), { key: 'Enter' });
      fireEvent.submit(input().form!);
      await flush();

      expect(input().value).toBe('Edited question after lookup failure');
      expect(getMessages.mock.calls).toEqual([['c1']]);
      expect(run).not.toHaveBeenCalled();

      fireEvent.click(screen.getByRole('button', { name: 'Reload conversation' }));
      await flush();

      expect(getMessages.mock.calls).toEqual([['c1'], ['c1']]);
      expect(input().value).toBe('Edited question after lookup failure');
      expect(send().matches(':disabled')).toBe(true);
      expect(run).not.toHaveBeenCalled();

      fireEvent.keyDown(input(), { key: 'Enter' });
      fireEvent.submit(input().form!);
      await flush();

      expect(run).not.toHaveBeenCalled();

      await act(async () => retry.resolve());

      expect(screen.getByText('Revenue increased in all three regions, led by Europe.')).toBeTruthy();
      expect(screen.queryByRole('alert')).toBeNull();
      expect(input().value).toBe('Edited question after lookup failure');
      expect(send().matches(':disabled')).toBe(false);
      expect(run).not.toHaveBeenCalled();

      if (method === 'button') fireEvent.click(send());
      else fireEvent.keyDown(input(), { key: 'Enter' });
      await flush();

      expect(run).toHaveBeenCalledExactlyOnceWith(
        'c1',
        'Edited question after lookup failure',
        expect.any(AbortSignal)
      );
    }
  );

  it('confirms deletion of an active conversation and lets the API decide the result', async () => {
    const harness = streamingFixture();
    const remove = vi
      .spyOn(harness.source.api, 'deleteConversation')
      .mockRejectedValueOnce(new Error('Question active.'));
    await mountPanel(harness.source);
    await select('Revenue analysis');
    await submit('Keep A running');
    await select('Notebook summary');

    fireEvent.click(listTrigger());
    fireEvent.click(screen.getByRole('button', { name: 'Delete Revenue analysis' }));

    expect(screen.getByRole('dialog')).toBeTruthy();
    expect(remove).not.toHaveBeenCalled();

    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete conversation' }));
    await flush();

    expect(remove).toHaveBeenCalledExactlyOnceWith('c1');
    expect(within(screen.getByRole('dialog')).getByRole('alert').textContent).toContain('Question active.');

    await act(async () => {
      harness.firstDelta.resolve();
      harness.secondDelta.resolve();
      harness.finish.resolve();
    });
  });

  it('discards a confirmation when the source changes rather than applying it to the same id in another source', async () => {
    const first = fixture();
    const second = fixture();
    const remove = vi.spyOn(second.api, 'deleteConversation');
    const view = render(<AssistantConversationPanel source={first} now={FIXTURE_NOW} />);
    await flush();
    await select('Revenue analysis');

    fireEvent.click(screen.getByRole('button', { name: 'Delete Revenue analysis' }));

    expect(screen.getByRole('dialog')).toBeTruthy();

    view.rerender(<AssistantConversationPanel source={second} now={FIXTURE_NOW} />);
    await flush();

    expect(screen.queryByRole('dialog')).toBeNull();

    fireEvent.click(listTrigger());

    expect(screen.getByRole('button', { name: /^Revenue analysis/ })).toBeTruthy();
    expect(remove).not.toHaveBeenCalled();
  });

  it('ignores an old deletion continuation without clearing a new source confirmation or its cancel action', async () => {
    const first = fixture();
    const second = fixture();
    const gate = deferred();
    const remove = vi.spyOn(second.api, 'deleteConversation');
    const view = render(<AssistantConversationPanel source={first} now={FIXTURE_NOW} />);
    await flush();

    await submit('Temporary conversation');
    fireEvent.click(screen.getByRole('button', { name: 'Delete New conversation' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete conversation' }));
    await flush();

    await select('Notebook summary');
    fireEvent.click(screen.getByRole('button', { name: 'Delete Notebook summary' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete conversation' }));
    await flush();

    vi.spyOn(first.api, 'deleteConversation').mockImplementationOnce(() => gate.promise);
    await select('Revenue analysis');
    fireEvent.click(screen.getByRole('button', { name: 'Delete Revenue analysis' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete conversation' }));

    view.rerender(<AssistantConversationPanel source={second} now={FIXTURE_NOW} />);
    await flush();
    await select('Revenue analysis');
    fireEvent.click(screen.getByRole('button', { name: 'Delete Revenue analysis' }));

    await act(async () => gate.resolve());

    const dialog = screen.getByRole('dialog');
    expect(within(dialog).queryByRole('alert')).toBeNull();
    const cancel = within(dialog).getByRole('button', { name: 'Cancel' });
    expect(cancel.matches(':disabled')).toBe(false);

    fireEvent.click(cancel);

    expect(screen.queryByRole('dialog')).toBeNull();
    expect(remove).not.toHaveBeenCalled();
    expect(screen.getByText('Revenue increased in all three regions, led by Europe.')).toBeTruthy();
  });

  it('keeps the initial history draft editable but blocks every submission until the read succeeds', async () => {
    const source = fixture();
    const history = deferred();
    const originalGetMessages = source.api.getMessages;
    vi.spyOn(source.api, 'getMessages').mockImplementationOnce(async id => {
      await history.promise;
      return originalGetMessages(id);
    });
    const run = vi.spyOn(source, 'run');
    await mountPanel(source);
    await select('Revenue analysis');
    const field = input();

    expect(screen.getByText('Loading conversation…')).toBeTruthy();
    expect(field.disabled).toBe(false);
    expect(field.readOnly).toBe(false);
    expect(screen.queryByText('Sending question…')).toBeNull();
    expect(screen.queryByText('Thinking…')).toBeNull();

    fireEvent.change(field, { target: { value: 'Question during history lookup' } });

    expect(field.value).toBe('Question during history lookup');
    expect(send().matches(':disabled')).toBe(true);

    fireEvent.click(send());
    fireEvent.keyDown(field, { key: 'Enter' });
    fireEvent.submit(field.form!);
    await flush();

    expect(run).not.toHaveBeenCalled();
    expect(field.value).toBe('Question during history lookup');
    expect(screen.getByText('Loading conversation…')).toBeTruthy();

    fireEvent.change(field, { target: { value: 'Edited question before history arrives' } });
    await act(async () => history.resolve());

    expect(input()).toBe(field);
    expect(field.value).toBe('Edited question before history arrives');
    expect(screen.getByText('Revenue increased in all three regions, led by Europe.')).toBeTruthy();
    expect(send().matches(':disabled')).toBe(false);
    expect(run).not.toHaveBeenCalled();

    fireEvent.keyDown(field, { key: 'Enter' });
    await flush();

    expect(run).toHaveBeenCalledExactlyOnceWith(
      'c1',
      'Edited question before history arrives',
      expect.any(AbortSignal)
    );
  });

  it.each(['Close', 'Escape'])(
    'dismisses a pending delete with %s without cancelling the API or changing a later confirmation',
    async dismissal => {
      const source = fixture();
      const gate = deferred();
      const originalDelete = source.api.deleteConversation;
      const remove = vi.spyOn(source.api, 'deleteConversation').mockImplementationOnce(async id => {
        await gate.promise;
        return originalDelete(id);
      });
      await mountPanel(source);
      await select('Revenue analysis');

      const trigger = screen.getByRole('button', { name: 'Delete Revenue analysis' });
      trigger.focus();
      fireEvent.click(trigger);
      const confirm = within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete conversation' });
      fireEvent.click(confirm);
      fireEvent.click(confirm);

      expect(remove).toHaveBeenCalledExactlyOnceWith('c1');

      const pendingDialog = screen.getByRole('dialog');
      expect(document.activeElement).toBe(pendingDialog);
      const close = within(pendingDialog).getByRole('button', { name: 'Close' });
      if (dismissal === 'Escape') fireEvent.keyDown(pendingDialog, { key: 'Escape' });
      else fireEvent.click(close);

      expect(screen.queryByRole('dialog')).toBeNull();
      expect(document.activeElement).toBe(trigger);

      await select('Notebook summary');
      fireEvent.click(screen.getByRole('button', { name: 'Delete Notebook summary' }));

      await act(async () => gate.resolve());

      const nextDialog = screen.getByRole('dialog');
      expect(within(nextDialog).getByText(/Delete “Notebook summary”/)).toBeTruthy();
      expect(within(nextDialog).queryByRole('alert')).toBeNull();
      expect(within(nextDialog).getByRole('button', { name: 'Delete conversation' }).matches(':disabled')).toBe(false);

      fireEvent.click(within(nextDialog).getByRole('button', { name: 'Delete conversation' }));
      await flush();

      expect(remove.mock.calls).toEqual([['c1'], ['c2']]);
      expect(screen.queryByRole('dialog')).toBeNull();

      fireEvent.click(listTrigger());

      expect(screen.queryByRole('button', { name: /^Revenue analysis/ })).toBeNull();
      expect(screen.queryByRole('button', { name: /^Notebook summary/ })).toBeNull();
    }
  );

  it('closes a reopened confirmation when its pending deletion succeeds for the same conversation', async () => {
    const source = fixture();
    const gate = deferred();
    const originalDelete = source.api.deleteConversation;
    const remove = vi.spyOn(source.api, 'deleteConversation').mockImplementationOnce(async id => {
      await gate.promise;
      return originalDelete(id);
    });
    await mountPanel(source);
    await select('Revenue analysis');

    fireEvent.click(screen.getByRole('button', { name: 'Delete Revenue analysis' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete conversation' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Close' }));
    fireEvent.click(screen.getByRole('button', { name: 'Delete Revenue analysis' }));

    expect(within(screen.getByRole('dialog')).getByRole('button', { name: 'Close' })).toBeTruthy();

    await act(async () => gate.resolve());

    expect(screen.queryByRole('dialog')).toBeNull();
    expect(remove).toHaveBeenCalledExactlyOnceWith('c1');

    fireEvent.click(listTrigger());

    expect(screen.queryByRole('button', { name: /^Revenue analysis/ })).toBeNull();
  });

  it.each(['failed', 'connection'])(
    'retains the previous %s answer outcome when the next question is rejected',
    async outcome => {
      const source = fixture();
      let first = true;
      const failure = outcome === 'failed' ? 'The first run failed.' : new AssistantConnectionError().message;
      source.run = async function* (): AsyncIterable<AssistantRunEvent> {
        if (!first) {
          yield { type: 'run.failed', message: 'The next question was rejected.' };
          return;
        }
        first = false;
        yield { type: 'run.started' };
        yield { type: 'message.delta', messageId: 'partial-answer', delta: 'Partial answer' };
        yield { type: 'tool_call.started', toolCallId: 'unfinished-tool', name: 'read_notebook' };
        if (outcome === 'connection') throw new AssistantConnectionError();
        yield { type: 'run.failed', message: failure };
      };
      await mountPanel(source);
      await select('Revenue analysis');
      await submit('First question');

      await submit('Next question');

      const retained = screen.getByText('Partial answer').closest('article')!;
      expect(within(retained).getByText(/status unknown/)).toBeTruthy();
      expect(within(retained).getByRole('alert').textContent).toContain(failure);
      expect(screen.getByText('The next question was rejected.')).toBeTruthy();
    }
  );

  it('keeps B deletion failure in its dialog when a dismissed A deletion fails later', async () => {
    const source = fixture();
    const a = Promise.withResolvers<void>();
    const b = Promise.withResolvers<void>();
    vi.spyOn(source.api, 'deleteConversation').mockImplementation(id => (id === 'c1' ? a.promise : b.promise));
    await mountPanel(source);
    fireEvent.click(listTrigger());
    fireEvent.click(screen.getByRole('button', { name: 'Delete Revenue analysis' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete conversation' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Close' }));
    fireEvent.click(screen.getByRole('button', { name: 'Delete Notebook summary' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete conversation' }));

    await act(async () => b.reject(new Error('B deletion denied')));

    expect(within(screen.getByRole('dialog')).getByRole('alert').textContent).toContain('B deletion denied');

    await act(async () => a.reject(new Error('A is still running')));

    const dialog = screen.getByRole('dialog');
    expect(within(dialog).getByText(/Delete “Notebook summary”/)).toBeTruthy();
    expect(within(dialog).getByRole('alert').textContent).toContain('B deletion denied');
    expect(within(dialog).queryByText('A is still running')).toBeNull();
  });

  it('keeps initial-history readiness and drafts separate when switching conversations', async () => {
    const source = fixture();
    const history = deferred();
    const getMessages = source.api.getMessages;
    vi.spyOn(source.api, 'getMessages').mockImplementationOnce(async id => {
      await history.promise;
      return getMessages(id);
    });
    const run = vi.spyOn(source, 'run');
    await mountPanel(source);
    await select('Revenue analysis');
    fireEvent.change(input(), { target: { value: 'Keep the pending A draft' } });

    expect(send().matches(':disabled')).toBe(true);

    await select('Notebook summary');
    fireEvent.change(input(), { target: { value: 'Question for loaded B' } });

    expect(send().matches(':disabled')).toBe(false);

    fireEvent.click(send());
    await flush();
    await act(async () => history.resolve());

    expect(run).toHaveBeenCalledExactlyOnceWith('c2', 'Question for loaded B', expect.any(AbortSignal));
    expect(within(messages()).getByText('Question for loaded B', { exact: true })).toBeTruthy();
    expect(within(messages()).queryByText('Keep the pending A draft', { exact: true })).toBeNull();
    expect(input().value).toBe('');

    await select('Revenue analysis');

    expect(input().value).toBe('Keep the pending A draft');
    expect(send().matches(':disabled')).toBe(false);
    expect(run).toHaveBeenCalledTimes(1);
  });
});
