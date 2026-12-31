---
layout: page
title: "Trouble Shooting"
description: ""
group: setup/operation
---
<!--
Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
-->
{% include JB/setup %}

# Troubleshooting 

<div id="toc"></div>

## Paragraphs stay pending after an interpreter restart

A paragraph can stay in `PENDING` while a shared interpreter starts. Other paragraphs
queued behind it may also wait. If this happens after a restart, check the Zeppelin
server log for the interpreter group ID. A new process can register under the same ID
while the previous process is still shutting down. This can happen when one note
is deleted while another starts a paragraph using the same interpreter.

If you see `Unable to register interpreter process` followed by `Ready timeout reached`,
check the registration failure before increasing
[`zeppelin.interpreter.connect.timeout`](./configuration.html). A longer timeout
also makes queued paragraphs wait longer when registration fails.

Code completion can start a new process after a restart, even if the original paragraph
still refers to the previous one. With [per-note isolation](../../usage/interpreter/interpreter_binding_mode.html#isolated-mode),
deleting the note closes its current process. In [per-note scoped mode](../../usage/interpreter/interpreter_binding_mode.html#scoped-mode),
deleting a note closes its session and leaves the process running for other sessions.

See [Interpreter Lifecycle Management](../../usage/interpreter/overview.html#interpreter-lifecycle-management).
