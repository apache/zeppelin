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

import { type MouseEvent, useMemo } from 'react';
import type { AssistantConversation } from '../model/assistantContract';

export const conversationTitle = (conversation: AssistantConversation) => conversation.title || 'Untitled conversation';

export const useTitleTooltip = (title: string) =>
  useMemo(() => {
    const update = (element: HTMLSpanElement) => {
      if (element.scrollWidth > element.clientWidth) element.title = title;
      else element.removeAttribute('title');
    };

    return {
      // The title can change under a stationary pointer without another mouseenter.
      ref(element: HTMLSpanElement | null) {
        if (element?.matches(':hover')) update(element);
      },
      onMouseEnter: (event: MouseEvent<HTMLSpanElement>) => update(event.currentTarget),
      onMouseLeave: (event: MouseEvent<HTMLSpanElement>) => event.currentTarget.removeAttribute('title')
    };
  }, [title]);
