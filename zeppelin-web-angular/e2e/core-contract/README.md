<!--
Licensed to the Apache Software Foundation (ASF) under one or more
contributor license agreements.  See the NOTICE file distributed with
this work for additional information regarding copyright ownership.
The ASF licenses this file to You under the Apache License, Version 2.0
(the "License"); you may not use this file except in compliance with
the License.  You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
-->

# Notebook transport contract fixtures

Use these tests to replay recorded notebook REST requests and WebSocket messages without a Zeppelin server.
A fixture stores the messages, their order, and the environment that produced them.
The browser tests also compare two viewers' notebook states after disrupted collaboration messages and a full-note refetch.

To run the stored fixtures, follow [Run the tests](#run-the-tests).
To record new server behavior, follow [Recreate the lifecycle captures](#recreate-the-lifecycle-captures).

## Run the tests

Run these commands from `zeppelin-web-angular/` in your working checkout.
Use the Node version in `.nvmrc`:

```bash
nvm use
npm ci
npm run check:core-contract-fixtures
```

This command runs the fixture and Core consumer tests, then checks TypeScript types.
It covers fixture formats, redaction, message order, and the required set of stored captures.
The tests do not start a browser or a Zeppelin server.

For browser replay, install Chromium and run:

```bash
npx playwright install chromium
npm run e2e:core-contract
```

This command uses [the dedicated Playwright configuration](../../playwright.core-contract.config.js).
It checks recorded messages, delivery order, and whether both viewers reach the recorded server state after recovery.
The anonymous and authenticated collaboration captures both run by default.
Replaying them requires no running Zeppelin server or login.

Additional checks cover the capture infrastructure:

| Command                              | Requirements                            | Coverage                                                                          |
| ------------------------------------ | --------------------------------------- | --------------------------------------------------------------------------------- |
| `npm run check:core-contract-server` | Bash, curl, lsof, and a free local port | Server start/stop and process ownership against a stub                            |
| `npm run check:core-contract-auth`   | Installed Chromium                      | Anonymous authentication setup and preservation of the ordinary E2E auth snapshot |
| `npm run e2e:core-contract:live`     | An isolated, built Zeppelin server      | New captures from live notebook operations                                        |

Maven runs the fixture checks in the test phase and server-helper checks in integration-test.
Live capture requires an explicit command.

### How the collaboration tests compare state

Each viewer runs in a separate browser context and has its own Core instance in Node.
[consumer.ts](lifecycle/core/consumer.ts) converts messages received by that browser into events for the [test runtime](lifecycle/core/runtime/).
Replay counts a message as delivered only after the consumer handles it.
A consumer error fails the test.

The tests delay, duplicate, drop, and reorder selected collaboration messages.
Before recovery, they check unsaved local text, received patches, differing viewer titles, and the actual delivery order.
The recorded `GET_NOTE` requests then fetch complete notes.
The tests compare each Core snapshot with its separately recorded REST note and with the other viewer's snapshot.

The comparison includes note IDs, paragraph IDs and order, text, execution status, progress, output, forms, and scheduler and display configuration.
It also requires all paragraphs to be clean, with no unsaved local text.
The latest collaboration-mode message supplies the expected participant list.

These tests exercise message replay and the test runtime's state changes.
They do not mount the production Angular notebook or test when it decides to recover.
Permissions and revision history are outside the state comparison in these two scenarios.

## Captured lifecycle scenarios

The seven version 2 captures and their environment records are in
[notebook-lifecycle](../fixtures/notebook-lifecycle/).
The [manifest](../fixtures/notebook-lifecycle/manifest.json) records capture outcomes.
All seven committed captures use Apache Zeppelin commit
`74b51b28d6f3c1c170f44822beadba299df9a959`.

| Fixture                        | Behavior covered                                                                                                                |
| ------------------------------ | ------------------------------------------------------------------------------------------------------------------------------- |
| `structural.json`              | Paragraph insert, copy, move, remove, and commit. Captures separate WebSocket and REST operations and their replies.            |
| `revision-reconnect.json`      | Checkpoint, history, comparison, restore, and reconnect. Captures live updates while the viewer remains on a revision.          |
| `collaboration-anonymous.json` | Two independent browser contexts, patches, note updates, collaboration status, and final refetches.                             |
| `collaboration-auth.json`      | The collaboration flow with two distinct authenticated users. Credentials and principals are redacted.                          |
| `association.json`             | Navigation between notes, Job Manager, open, reload, home, new, and clone. Captures delivery order when a full note is delayed. |
| `commit-request-loss.json`     | A commit request never reaches the server. A later refetch shows that the server still has the original text.                   |
| `commit-reply-loss.json`       | The server accepts a commit, but its reply is lost. A later refetch shows that the server has the saved text.                   |

The commit scenarios wait up to 250 ms for the save reply, then request the server state through REST and `GET_NOTE`.
The test initiates this refetch, not an automatic Angular save timeout.
A missing reply alone cannot distinguish request loss from reply loss.

## Recreate the lifecycle captures

Live capture uses two checkouts: your working checkout supplies the tests, and a baseline checkout supplies the server and UI.
To reproduce the committed baseline, use the Apache commit listed above.
For a new baseline, select a commit from Apache master and build that exact checkout.
Live capture requires `/api/version` to report the selected commit.

Use a Bash environment with JDK 11, the pinned Node version, curl, and lsof.
Both the checkout and capture-root paths must be free of whitespace, including resolved symlink paths.
The Zeppelin launcher splits JVM arguments on whitespace, so the helper rejects these paths.

### Prepare the baseline

Start in your working repository root. Replace the baseline path with a location for the server checkout:

```bash
export CANDIDATE_CHECKOUT="$(pwd)"
export BASELINE_CHECKOUT=/tmp/zeppelin-capture-baseline
git clone https://github.com/apache/zeppelin.git "$BASELINE_CHECKOUT"
git -C "$BASELINE_CHECKOUT" checkout --detach 74b51b28d6f3c1c170f44822beadba299df9a959

(
  cd "$BASELINE_CHECKOUT"
  ./mvnw clean install -DskipTests -pl zeppelin-web-angular -am
  ./mvnw install -DskipTests -pl markdown -am
)
```

GitNotebookRepo is required for revision capture. A registered interpreter, such as the built
markdown interpreter, is required for clone. The scenarios do not execute interpreter code.

Copy the server helper from your working checkout to the same relative path in the baseline checkout:

```bash
mkdir -p "$BASELINE_CHECKOUT/zeppelin-web-angular/e2e/core-contract/capture"
cp "$CANDIDATE_CHECKOUT/zeppelin-web-angular/e2e/core-contract/capture/server.sh" \
  "$BASELINE_CHECKOUT/zeppelin-web-angular/e2e/core-contract/capture/server.sh"
export CAPTURE_HELPER="$BASELINE_CHECKOUT/zeppelin-web-angular/e2e/core-contract/capture/server.sh"
```

The helper selects the repository from its own file location, not the current working directory.
Running the original helper in your working checkout launches that checkout's server instead of the baseline.

### Capture in anonymous mode

Use a fresh capture root and a separate output directory for review:

```bash
export CAPTURE_ROOT="$(mktemp -d)"
export ZEPPELIN_LIFECYCLE_FIXTURE_DIR="$(mktemp -d)"
bash "$CAPTURE_HELPER" start --root "$CAPTURE_ROOT" --port 18080 --storage git --job-manager

cd "$CANDIDATE_CHECKOUT/zeppelin-web-angular"
export ZEPPELIN_CAPTURE_MASTER_COMMIT="$(git -C "$BASELINE_CHECKOUT" rev-parse HEAD)"
export ZEPPELIN_CAPTURE_ENVIRONMENT="$CAPTURE_ROOT/capture-environment.json"
export ZEPPELIN_E2E_SHIRO_INI="$CAPTURE_ROOT/conf/shiro.ini"
export PLAYWRIGHT_BASE_URL=http://127.0.0.1:18080
npm run e2e:core-contract:live -- lifecycle-fixtures
npm run e2e:core-contract:live -- commit-fixtures

bash "$CAPTURE_HELPER" stop --root "$CAPTURE_ROOT"
```

Stop the server even if a capture command fails. The helper reports startup failures with server logs.
It checks listener ownership before stopping processes.

The server uses isolated configuration, notebook, search, recovery, log, and PID directories.
It clears inherited Zeppelin and JVM configuration and binds to loopback.
`JAVA_HOME` and `PATH` still select your toolchain.

Set `ZEPPELIN_E2E_SHIRO_INI` even in anonymous mode, where that file does not exist.
This path prevents the login helper from selecting credentials from another checkout.
The browser runner creates a unique temporary directory for auth state and results.
Set `ZEPPELIN_CORE_CONTRACT_RUN_DIR` to retain them at a chosen location, using a separate directory for each run.

Without `--home-note <id>`, the home-note scenario captures the null-note response.
To capture a configured home note, prepare it in the isolated notebook directory before starting the server.

### Capture authenticated collaboration

Keep the same fixture output directory so the manifest includes both modes.
Use a new capture root and the helper's isolated Shiro template:

```bash
export CAPTURE_ROOT="$(mktemp -d)"
bash "$CAPTURE_HELPER" start --root "$CAPTURE_ROOT" --port 18080 --storage git --job-manager --mode auth
export ZEPPELIN_CAPTURE_ENVIRONMENT="$CAPTURE_ROOT/capture-environment.json"
export ZEPPELIN_E2E_SHIRO_INI="$CAPTURE_ROOT/conf/shiro.ini"
npm run e2e:core-contract:live -- lifecycle-fixtures -g 'captures collaboration'
bash "$CAPTURE_HELPER" stop --root "$CAPTURE_ROOT"
```

Authenticated collaboration requires two distinct users configured in that template.
Missing capabilities produce a named skip, not a supported capture.
A test failure remains a failure in the manifest.

### Review and replace the captures

Review all seven files and the manifest in `ZEPPELIN_LIFECYCLE_FIXTURE_DIR` before replacing committed fixtures.
Check the scenario, covered operations, exclusions, baseline commit, and capture environment.
The environment includes the server address, browser version, storage paths, authentication mode, interpreter groups, and progress configuration.
In authenticated mode, the helper records configuration that the ordinary capture user cannot read through administrator-only APIs.

Review redaction as described below. New note and paragraph IDs make recaptures differ even when the protocol stays unchanged.
After replacing the committed files in `e2e/fixtures/notebook-lifecycle/`, run:

```bash
npm run check:core-contract-fixtures
npm run e2e:core-contract
```

The inventory check requires all seven captures to be valid, supported, and attributed to Apache master.
The browser command includes both collaboration convergence tests.

## Fixture format and replay rules

Both formats record notebook REST traffic under `/api/notebook` and WebSocket traffic at `/ws`.
Every fixture declares `scenario`, `owner`, `coveredOperations`, and `knownExclusions`.
Use exclusions to name behavior that the scenario does not cover.
Validate fixtures before replay. The version 1 replay adapter checks record shape and order,
but does not check ownership metadata.

This minimal version 1 fixture demonstrates the required metadata and a sent frame:

```json
{
  "version": 1,
  "metadata": {
    "scenario": "Open a notebook",
    "owner": "zeppelin-web-angular",
    "coveredOperations": ["GET_NOTE"],
    "knownExclusions": ["Live interpreter execution is covered by a separate E2E scenario"]
  },
  "records": [
    {
      "kind": "websocket",
      "sequence": 1,
      "websocket": { "direction": "send", "payloadText": "{\"op\":\"GET_NOTE\"}" }
    }
  ]
}
```

Version 1 supports one WebSocket connection. Version 2 adds multiple sessions, reconnects,
route context, and delivery faults. The lifecycle runner rejects version 1 inputs.
See [the version 2 declarations](lifecycle/fixture.d.mts) and the committed captures for complete examples.

A version 2 fixture declares its sessions. Every record has a session ID and a contiguous global sequence starting at 1:

| Record kind  | Meaning                                                                                                                                                                     |
| ------------ | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `connection` | Opens or closes a socket generation identified by `connectionId`. Frames must belong to an open generation.                                                                 |
| `context`    | Records the test observer's active/inactive route, note ID, and revision ID. It is outside the wire payload and is not a server acknowledgement.                            |
| `websocket`  | Records direction, socket generation, and the captured text payload. `delivery: "dropped-before-server"` identifies a proxy-observed command that never reached the server. |
| `rest`       | Records a request or complete response. The pair shares a `requestId` within its session.                                                                                   |

REST response order uses the browser's `requestfinished` observation, even if reading the body completes later.
Consecutive REST requests can arrive in any order within their recorded batch. Responses retain their global order.
A request batch ends at a response or WebSocket record. Version 2 also ends batches at connection and context records.
Concurrent identical requests are indistinguishable by request shape.

A fault plan selects received frames by sequence. `copies: 0` drops a frame and `copies: 2` duplicates it.
`delayMs` delays delivery. `afterSequence` releases it after the selected record is consumed.
Plans leave the original capture unchanged. Supported delays range from 0 to 2147483647 milliseconds.
A delayed frame that targets a closed socket fails replay.

Replay fails on unexpected requests, mismatched frames, unconsumed records, or failed deliveries.
Completion requires all REST responses and scheduled frames to settle.
Replay waits up to 15 seconds for the next expected input or for completion.
Playwright also applies the test's overall timeout.
Recorded disconnects replay with code 1012 because the capture event does not expose the original close code.

## Redaction and capture limits

Capture redacts credentials and participant identities by field name and replaces volatile timestamps with placeholders.
Note and paragraph IDs remain unchanged across URLs, bodies, and messages.
Envelope `msgId` values receive distinct placeholders that preserve repeated references.
Replay binds these placeholders to runtime IDs and preserves equality across viewers.
Legacy fixtures with the erased `<msgId>` value require recapture.

Only `accept`, `content-type` and `location` headers survive filtering in both formats.
`location` keeps only its path without host, query or path parameters, and an unparseable value is dropped.
Cookie and authorization headers are never recorded.
JSON strings, including notebook text, are not generally scanned for secrets.
Text scanning applies to URLs, raw bodies, and non-JSON frames, and cannot detect every credential form.
Use only the isolated server and synthetic notebook content. Review captures before committing them.

Capture rejects binary frames because there is no binary redaction policy.
Version 1 replay supports deliberately authored binary fixtures, but lifecycle replay does not.
Each WebSocket record requires exactly one of `payloadText` and `payloadBase64`.

Wait for the scenario to finish before calling recorder `stop()` or `write()`.
Both wait for already observed response-body reads. Failed or unfinished requests fail capture.
A lifecycle recorder created with `{ authentication: true }` also records `/api/security/ticket`, `/api/login` and
`/api/login/logout`, records each redirect hop as its own request with its `location` and no body, names the request a
hop was redirected from in `redirectedFrom`, and records a
failed sign-in request as a `failed` record with the browser's error text. A failed notebook request still fails capture.
Lifecycle replay rejects a capture that contains these sign-in requests, a `failed` record or a `location` header.
A snapshot taken before successful stop can contain gaps and is not a complete replay fixture.

These fixtures replay complete REST bodies, not HTTP chunks, header availability, or application callback timing.
Version 1 also lacks timing faults and reconnect boundaries.
Binary rejection under native Playwright dispatch has no live-server test.

Use separate E2E tests for production notebook integration, reconnection policy, authorization, interpreter execution, performance, and accessibility.

## Where to make changes

| Directory                                                            | Responsibility                                                            |
| -------------------------------------------------------------------- | ------------------------------------------------------------------------- |
| [capture/](capture/)                                                 | Isolated server start/stop helper and its tests                           |
| [transport/](transport/)                                             | Version 1 format, redaction, transport recording/replay, and test doubles |
| [execution/](execution/)                                             | Checks for the stored execution captures                                  |
| [lifecycle/](lifecycle/)                                             | Version 2 validation, recording, replay, and browser drivers              |
| [lifecycle/core/](lifecycle/core/)                                   | Wire-to-Core mapping, test runtime, and convergence checks                |
| [port-proof/](port-proof/)                                           | Angular/React port identity and runtime import checks                     |
| [../tests/notebook/core-contract/](../tests/notebook/core-contract/) | Browser scenarios                                                         |

Lifecycle tests are grouped by responsibility in [lifecycle/tests/](lifecycle/tests/).
Their record builders and replay session helpers live in `lifecycle/tests/helpers/`.
[runner.test.mjs](runner.test.mjs) covers the shared Playwright configuration.

## Notebook route boundary proof

`npm run build:notebook-core-port-proof` builds the React consumer and Angular
route host separately. `npm run test:notebook-route-boundary` then checks the
current `/notebook/:noteId` and `/notebook/:noteId/revision/:revisionId` route
shapes in Chromium. The proof bootstraps the production `WorkspaceModule` lazy
route, follows its `NotebookModule` lazy route, and asserts that the activated
component is the production `NotebookComponent`. Its browser-only message-service
double records the production component's `getNote`, `noteRevision`, and revision
history requests. The Angular harness reads the resulting activated-route snapshot
into one host-owned test Core; the remote receives only its stable
`NotebookCorePort`, reads the selected note and revision snapshot, and observes
route-driven subscription updates. The browser assertion records the two production
paths explicitly, so a route-shape change requires an intentional proof update. It
also fails on uncaught page errors and on errors that Angular's `ErrorHandler`
logs, so a production component that throws against an incomplete double does not
pass silently.

Maven runs the proof build, this proof and the port identity proof in the
`integration-test` phase of `-Pweb-e2e`. `web.e2e.core.port.proof.disabled` gates
all three, and `frontend.yml` enables them only on the anonymous leg of
`run-playwright-e2e-tests`.

These responsibilities stay host-side: route parameters, the physical WebSocket
connect, close and reconnect lifecycle, the SDK, and Angular services. The port
exposes only `getSnapshot` and `subscribe`, and the proof asserts that route
activation and port consumption make no `bootstrap`, `connect` or `close` call.
Future Core work owns note re-subscription and state recovery. ZEPPELIN-6683
already rejects stale revision and interpreter-binding replies inside the Angular
`NotebookComponent`; this proof does not move that rule into the Core, and detailed
reconnect recovery remains outside it until the lifecycle rules have an enforceable
stale-reply mechanism. The harness does not implement those lifecycle rules, switch
the production renderer, or move production notebook state out of Angular.

## Private React read view

`#/notebook/<id>?notebookCoreRead&notebookCoreReact` mounts the React read view (`./NotebookReadSkeleton`)
on the private read route (ZEPPELIN-6727). `NotebookCoreEntryComponent` owns the route's read host and
passes the remote its `NotebookReadPort`, the `paragraph` query parameter, `onMounted` and `onError`.
The entry's `data-renderer` describes the mount, never whether the note is loaded:

| `data-renderer`    | Meaning                                                                                       |
| ------------------ | --------------------------------------------------------------------------------------------- |
| `angular`          | No `notebookCoreReact`: the Angular read view.                                                |
| `react-loading`    | The remote is loading or has not committed its first render.                                  |
| `react-mounted`    | The React view committed its first render.                                                    |
| `angular-fallback` | The remote did not load (including the loader timeout) or its first render threw. The Angular read view takes over on the same host without reading the note again. |
| `runtime-error`    | The React view failed after its first render. The failure is only reported, and the view stays empty until another note opens from a note, or another revision from a revision; it then renders again while `data-renderer` stays `runtime-error`. Moving between a note and a revision creates a new entry, which starts again at `react-loading`. |

The renderer is chosen once on entry. Dropping `notebookCoreRead` leaves the private route and loads the
editable notebook afresh. The fallback keeps `paragraph` in the URL but does not scroll to it.
`notebookCoreReactFailure=mount|after-mount` makes the React view throw for tests; the entry ignores it
without `notebookCoreReact`. `e2e/tests/notebook/core-read/notebook-core-entry.spec.ts` covers these paths.

## Private Core read view captures

[notebook-read](../fixtures/notebook-read/) holds the server replies read by the private Core read
view (ZEPPELIN-6737). They are separate from the seven lifecycle captures and their inventory.

| Fixture               | Behavior covered                                                                                   |
| --------------------- | -------------------------------------------------------------------------------------------------- |
| `read-anonymous.json` | `GET_NOTE` and `NOTE_REVISION` replies, a missing note's `ERROR_INFO`, and note permission reads.  |
| `read-denied.json`    | An authenticated read the note permissions deny: `AUTH_INFO` and a `403` permissions response.     |

Each read reply and each failure carries the msgId of its request. Both committed captures were taken
from Apache master commit `bf658867be1067a208d3b41cd07cb0a3feb4ef06`, which `metadata.source` names.

Capture with the server running and its UI served on `PLAYWRIGHT_BASE_URL`; the denied read
needs an authenticated server with two Shiro accounts:

```bash
export ZEPPELIN_READ_CAPTURE_COMMIT="$(git rev-parse HEAD)"
npm run e2e:core-contract:live -- read-fixtures
npx prettier --write e2e/fixtures/notebook-read
```

The capture fails unless `/api/version` reports that commit (as its abbreviated id), so build the server in a regular
clone with `./mvnw package -pl zeppelin-server --am -DskipTests`; a git worktree stamped the main checkout's
commit when tried. It records that id as `metadata.source.serverCommit`. It also fails when the recorded authentication
does not match the captured page's session: `read-anonymous.json` needs an anonymous session, `read-denied.json` a
signed-in one. `metadata.source.repository` is `apache/zeppelin`, so capture from an Apache master commit.

The capture replaces the account names that `AUTH_INFO` prints in its text with `<user>`.
`src/app/pages/workspace/notebook/core-read/notebook-read-fixture.spec.ts` replays both captures
through the production read transport and Core.

## Execution captures

`e2e/fixtures/notebook-execution/` stores version 1 captures of running and cancelling a paragraph with the `sh`
interpreter, with paragraph status and progress streaming enabled and disabled.
`npm run check:core-contract-fixtures` validates and replays them.
Use only the received messages as the contract. The capture writes the sent messages itself, and they differ from
what the notebook sends. A run that ends in `ERROR` and a second run of the same paragraph are not captured.

The stored captures come from Apache master commit `a0d243008016a668faf76cc606625bc8509059a9`, not the lifecycle
baseline. Check out that commit, or a newer one to update all three files.

Prepare the baseline checkout and the server helper as in [Prepare the baseline](#prepare-the-baseline), and
build the shell interpreter there with `./mvnw install -DskipTests -pl shell -am`. Use a regular clone, because the
capture fails unless `/api/version` reports the baseline commit. Capture all three files from the same commit.

Capture once with streaming enabled. This also captures cancellation:

```bash
export CAPTURE_ROOT="$(mktemp -d)"
bash "$CAPTURE_HELPER" start --root "$CAPTURE_ROOT" --port 18081 --paragraph-status-progress true

cd "$CANDIDATE_CHECKOUT/zeppelin-web-angular"
export ZEPPELIN_CAPTURE_MASTER_COMMIT="$(git -C "$BASELINE_CHECKOUT" rev-parse HEAD)"
export ZEPPELIN_CAPTURE_ENVIRONMENT="$CAPTURE_ROOT/capture-environment.json"
export ZEPPELIN_E2E_SHIRO_INI="$CAPTURE_ROOT/conf/shiro.ini"
export PLAYWRIGHT_BASE_URL=http://127.0.0.1:18081
ZEPPELIN_CAPTURE_EXPECT_STREAMING=true ZEPPELIN_WRITE_EXECUTION_FIXTURES=1 \
  npm run e2e:core-contract:live -- execution-fixtures

bash "$CAPTURE_HELPER" stop --root "$CAPTURE_ROOT"
```

Repeat with a new capture root, `--paragraph-status-progress false`, and `ZEPPELIN_CAPTURE_EXPECT_STREAMING=false`.
Set `ZEPPELIN_E2E_FIXTURE_OUTPUT_DIR` to write somewhere else for review.
Then format the files with `npx prettier --write e2e/fixtures/notebook-execution`.
The capture is skipped, not passed, when the `sh` interpreter is not installed.

## Authentication and permission captures

[notebook-auth](../fixtures/notebook-auth/) holds server behavior around note permissions, sign-in and
session expiry (ZEPPELIN-6673). Its [manifest](../fixtures/notebook-auth/manifest.json) records capture
outcomes, and `lifecycle/tests/notebook-auth-captures.test.mjs` checks the inventory. All supported captures
use Apache master commit `bf658867be1067a208d3b41cd07cb0a3feb4ef06`.

| Fixture                              | Behavior covered                                                                                      |
| ------------------------------------ | ----------------------------------------------------------------------------------------------------- |
| `acl-write.json`                     | A permission write by the note owner (`200`) and by a non-owner (`403`).                              |
| `acl-write-role-owner.json`          | The same writes when the owner is named only by a role.                                               |
| `acl-write-unauthenticated.json`     | A write without a session: `302` to `/api/login`, which answers `405`.                                |
| `acl-write-anonymous.json`           | A write on an anonymous server, which succeeds.                                                       |
| `rest-401-logout.json`               | A signed-in logout, answered with `401` and no `Location`.                                            |
| `rest-401-with-location.json` (no file) | Skipped: this server never sends a `401` with `Location`; that needs an SSO realm such as Knox.       |
| `http-session-expired.json`          | An expired HTTP session while the WebSocket still works, and the logouts that the `405`s start.       |
| `ws-global-auth-info.json`           | An `AUTH_INFO` with no msgId, after which reads on the same socket still succeed.                     |
| `ws-global-error-info.json`          | An `ERROR_INFO` with no msgId.                                                                        |
| `ws-read-correlation.json`           | Read failures that carry their request msgId next to an unrelated global `ERROR_INFO`.                |
| `ws-session-logout.json`             | After a logout, a command on the old ticket is dropped. Once the account signs in again, it is answered with `SESSION_LOGOUT`. |
| `session-expiry-server-restart.json` | The same signals after a server restart clears the tickets.                                           |

The recorder is created with `{ authentication: true }`, so sign-in requests, redirect hops and their `location`
paths are recorded. Account names in response text are replaced with `<user>`, and the environment omits server
directories.

Capture with the baseline helper from [Prepare the baseline](#prepare-the-baseline). Most rows need an authenticated
server with an owner, a non-owner and a `role2` member in its Shiro template; the anonymous write needs a second run:

```bash
export ZEPPELIN_CAPTURE_MASTER_COMMIT="$(git -C "$BASELINE_CHECKOUT" rev-parse HEAD)"
export ZEPPELIN_CAPTURE_HELPER="$CAPTURE_HELPER"
export ZEPPELIN_AUTH_FIXTURE_DIR="$(mktemp -d)"
export PLAYWRIGHT_BASE_URL=http://127.0.0.1:18080

export CAPTURE_ROOT="$(mktemp -d)"
bash "$CAPTURE_HELPER" start --root "$CAPTURE_ROOT" --port 18080 --mode auth
export ZEPPELIN_CAPTURE_ENVIRONMENT="$CAPTURE_ROOT/capture-environment.json"
export ZEPPELIN_E2E_SHIRO_INI="$CAPTURE_ROOT/conf/shiro.ini"
npm run e2e:core-contract:live -- notebook-auth-fixtures
bash "$CAPTURE_HELPER" stop --root "$CAPTURE_ROOT"

export CAPTURE_ROOT="$(mktemp -d)"
bash "$CAPTURE_HELPER" start --root "$CAPTURE_ROOT" --port 18080
export ZEPPELIN_CAPTURE_ENVIRONMENT="$CAPTURE_ROOT/capture-environment.json"
export ZEPPELIN_E2E_SHIRO_INI="$CAPTURE_ROOT/conf/shiro.ini"
npm run e2e:core-contract:live -- notebook-auth-fixtures -g 'anonymous permission write'
bash "$CAPTURE_HELPER" stop --root "$CAPTURE_ROOT"

npx prettier --write "$ZEPPELIN_AUTH_FIXTURE_DIR"
```

The server restart row restarts the server through `ZEPPELIN_CAPTURE_HELPER` and runs last. After it, signing in
through the UI in global setup failed repeatedly on the restarted server for a reason not yet found, so stop the
server and start a new one from the shell before capturing again. Review the files and copy them to
`e2e/fixtures/notebook-auth/`, then run `npm run check:core-contract-fixtures`.

### Handoff to ZEPPELIN-6727

| Fixtures                                                           | What a consumer checks                                                                                    | Behavior owner | Server                         |
| ------------------------------------------------------------------ | --------------------------------------------------------------------------------------------------------- | ------------- | ------------------------------ |
| `acl-write.json`, `acl-write-role-owner.json`                      | The write result comes from the server reply, not from a client owner check.                              | Server        | `--mode auth`                  |
| `acl-write-anonymous.json`                                         | An anonymous server accepts the write.                                                                    | Server        | anonymous                      |
| `acl-write-unauthenticated.json`, `http-session-expired.json`      | Each `405` on a request that is not the logout starts one logout; a `405` on the logout does not.         | Angular shell | `--mode auth`                  |
| `rest-401-logout.json`                                             | A `401` without `Location` leaves the page as it is. A `401` with `Location` is covered by a synthetic test. | Angular shell | `--mode auth`                  |
| `ws-global-auth-info.json`, `ws-global-error-info.json`            | A message without msgId is shown by the shell, does not change the sign-in state and is not a Core event. | Angular shell | `--mode auth`                  |
| `ws-read-correlation.json`                                         | A failure with the read's msgId ends that read; an unrelated global error does not.                       | Core          | `--mode auth`                  |
| `ws-session-logout.json`, `session-expiry-server-restart.json`     | `SESSION_LOGOUT` is recorded as an invalid-ticket signal that nothing handles yet.                        | Angular shell (session foundation) | `--mode auth`, restart helper |

Behavior owner names who handles the behavior, which is not `metadata.owner`, the package that keeps the capture.
`src/app/app-http.interceptor.spec.ts` and `src/app/app-message.interceptor.spec.ts` replay the shell rows
through the production interceptors.
