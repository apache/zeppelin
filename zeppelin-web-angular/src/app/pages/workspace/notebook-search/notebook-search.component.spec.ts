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

import { HttpClient, HttpErrorResponse, HttpResponse } from '@angular/common/http';
import { ChangeDetectorRef } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { of, Subject, throwError } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import { NotebookSearchResultItem } from '@zeppelin/interfaces';
import { BaseUrlService } from '@zeppelin/services/base-url.service';
import { NotebookService } from '@zeppelin/services/notebook.service';

import { NotebookSearchComponent } from './notebook-search.component';

vi.mock('@zeppelin/services', () => ({ NotebookService: class {} }));

const setup = (service?: NotebookService) => {
  const params = new Subject<{ queryStr: string }>();
  const search = vi.fn<NotebookService['search']>();
  const component = new NotebookSearchComponent(
    { markForCheck: vi.fn() } as unknown as ChangeDetectorRef,
    { params } as unknown as ActivatedRoute,
    service ?? ({ search, clearQuery: vi.fn() } as unknown as NotebookService)
  );
  component.ngOnInit();
  return { component, params, search };
};

describe('NotebookSearchComponent', () => {
  it('keeps handling route changes after a failed request', () => {
    const { component, params, search } = setup();
    const match: NotebookSearchResultItem = { id: 'note', name: 'good', snippet: '', text: '', header: '' };
    search
      .mockReturnValueOnce(throwError(() => new HttpErrorResponse({ status: 500 })))
      .mockReturnValueOnce(of([match]));

    params.next({ queryStr: 'bad' });
    expect.soft(component.searching).toBe(false);
    expect(component.hasNoResults).toBe(false);
    expect.soft(component.searchFailed).toBe(true);

    params.next({ queryStr: 'good' });
    expect(search.mock.calls).toEqual([['bad'], ['good']]);
    expect(component.searchFailed).toBe(false);
    expect(component.results).toEqual([match]);
    component.ngOnDestroy();
  });

  it('retries the failed term without a route change and clears the error while waiting', () => {
    const { component, params, search } = setup();
    const retry = new Subject<NotebookSearchResultItem[]>();
    const match: NotebookSearchResultItem = { id: 'note', name: 'same', snippet: '', text: '', header: '' };
    search.mockReturnValueOnce(throwError(() => new HttpErrorResponse({ status: 500 }))).mockReturnValueOnce(retry);

    params.next({ queryStr: 'same' });
    expect(component.searchFailed).toBe(true);
    component.retry();
    expect(search.mock.calls).toEqual([['same'], ['same']]);
    expect(component.searchFailed).toBe(false);
    expect(component.searching).toBe(true);

    retry.next([match]);
    expect(component.results).toEqual([match]);
    expect(component.searching).toBe(false);
    component.ngOnDestroy();
  });

  it('retries the failed query without replacing a different draft in the header', () => {
    const queries: Array<string | null> = [];
    const http = new HttpClient({
      handle(request) {
        queries.push(request.params.get('q'));
        return queries.length === 1
          ? throwError(() => new HttpErrorResponse({ status: 500 }))
          : of(new HttpResponse({ body: [] }));
      }
    });
    const service = new NotebookService(http, new BaseUrlService());
    const { component, params } = setup(service);
    let headerInput: string | null = null;
    const subscription = service.queried().subscribe(query => (headerInput = query));

    params.next({ queryStr: 'old' });
    expect(component.searchFailed).toBe(true);
    expect(headerInput).toBe('old');
    headerInput = 'new';
    component.retry();

    expect(queries).toEqual(['old', 'old']);
    expect(component.searchFailed).toBe(false);
    expect(headerInput).toBe('new');

    params.next({ queryStr: 'another' });
    expect(headerInput).toBe('another');
    component.ngOnDestroy();
    expect(headerInput).toBeNull();
    subscription.unsubscribe();
  });

  it('distinguishes an empty response from a failure and cancels a superseded request', () => {
    const { component, params, search } = setup();
    const pending = new Subject<NotebookSearchResultItem[]>();
    search.mockReturnValueOnce(pending).mockReturnValueOnce(of([]));

    params.next({ queryStr: 'slow' });
    expect(component.searching).toBe(true);
    params.next({ queryStr: 'empty' });
    pending.error(new HttpErrorResponse({ status: 500 }));

    expect(component.hasNoResults).toBe(true);
    expect(component.searchTerm).toBe('empty');
    component.ngOnDestroy();
  });

  it('unsubscribes from an in-flight search when leaving the page', () => {
    const { component, params, search } = setup();
    const pending = new Subject<NotebookSearchResultItem[]>();
    search.mockReturnValue(pending);

    params.next({ queryStr: 'slow' });
    expect(pending.observed).toBe(true);
    component.ngOnDestroy();
    expect(pending.observed).toBe(false);
  });
});
