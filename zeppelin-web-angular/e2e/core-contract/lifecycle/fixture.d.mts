/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
import type { Page } from '@playwright/test';
import type { FixtureMetadata, FixtureRest, FixtureWebSocket } from '../transport/fixture.mjs';

export interface RouteContext {
  state: 'active' | 'inactive';
  noteId: string;
  revisionId: string | null;
}
interface SessionRecord {
  sequence: number;
  sessionId: string;
}

export type LifecycleRecord = SessionRecord &
  (
    | { kind: 'connection'; event: 'open' | 'close'; connectionId: string }
    | { kind: 'context'; context: RouteContext }
    | { kind: 'rest'; requestId: string; redirectedFrom?: string; rest: FixtureRest }
    | {
        kind: 'websocket';
        connectionId: string;
        delivery?: 'dropped-before-server';
        websocket: FixtureWebSocket & { payloadText: string };
      }
  );
export interface LifecycleFixture {
  version: number;
  metadata: LifecycleMetadata;
  sessions: { id: string }[];
  records: LifecycleRecord[];
}

interface CaptureEnvironment {
  authentication: 'anonymous' | 'auth';
  browser: { name: string; version: string };
  origin: string;
  interpreterExecution: 'none';
}

interface ServerCaptureEnvironment extends CaptureEnvironment {
  serverPort: number;
  paragraphStatusProgress: string;
  configuredInterpreterGroups?: string[];
  configurationSource: 'capture-helper' | 'configuration-api-and-capture-helper';
  storage: string;
  directories: { notebook: string; search: string; recovery: string; logs: string; pid: string };
  serverPidFile: string;
}

// Auth captures omit both local paths before writing the fixture.
type AuthCaptureEnvironment = Omit<ServerCaptureEnvironment, 'directories' | 'serverPidFile'> & {
  directories?: never;
  serverPidFile?: never;
};

export interface LifecycleMetadata extends FixtureMetadata {
  source?: { repository: string; commit: string; serverCommit: string };
  environment?:
    | ServerCaptureEnvironment
    | AuthCaptureEnvironment
    | (CaptureEnvironment & { revisionSupported: boolean });
  collaboration?: { independentBrowserContexts: true; distinctAuthenticatedUsers: boolean | null };
  routeTransition?: {
    boundary: 'browser-message';
    intervention: string;
    sessionId: string;
    noteId: string;
    heldNoteSequence: number;
    releaseAfterSequence: number;
    deliveredSequences: number[];
  };
  commitLoss?: {
    loss: 'request' | 'reply';
    faults: LifecycleFault[];
    observationDeadlineMs: number;
    localDraft: string;
    canonicalText: string;
    reconciliation: string;
    protocolGap: string;
    lifecycleGate: string;
  };
  authoritativeInputs?: {
    ingress: 'rest' | 'websocket';
    commands: string[];
    frames: string[];
  }[];
}

export interface LifecycleFault {
  sequence: number;
  copies?: number;
  delayMs?: number;
  afterSequence?: number;
}

export interface LifecycleRecorder {
  install(page: Page, sessionId: string): void;
  context(sessionId: string, context: RouteContext): void;
  droppedSend(sessionId: string, payloadText: string): void;
  clientDelivery(sessionId: string, envelopes: unknown[]): number[];
  snapshot(): LifecycleFixture;
  stop(): Promise<void>;
  write(file: string): Promise<LifecycleFixture>;
}

export interface LifecycleReplay {
  install(page: Page, sessionId: string): Promise<void>;
  context(sessionId: string, context: RouteContext): void;
  assertComplete(): void;
  isComplete(): boolean;
  position(): number;
  waitForPosition(sequence: number): Promise<number>;
  waitForComplete(): Promise<void>;
  dispose(error?: Error): void;
}

export declare const lifecycleFixtureVersion: number;
export declare function validateLifecycleFixture(fixture: unknown): string[];
export declare function createLifecycleRecorder(
  metadata: LifecycleMetadata,
  options?: { authentication?: boolean }
): LifecycleRecorder;
export declare function createLifecycleReplay(fixture: LifecycleFixture, faults?: LifecycleFault[]): LifecycleReplay;
