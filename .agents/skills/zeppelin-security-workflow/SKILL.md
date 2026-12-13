---
name: zeppelin-security-workflow
description: Help authorized Apache Zeppelin maintainers triage private security reports, update their restricted cwiki records, assess fix PR readiness, and track releases and disclosure.
---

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

# Zeppelin security report workflow

## Find the existing report

1. Read [SECURITY.md](../../../SECURITY.md), [THREAT_MODEL.md](../../../THREAT_MODEL.md), and the [ASF guidance for committers](https://www.apache.org/security/committers.html). Handle undisclosed reports only in authorized private channels and tools.
2. Open the restricted **Security Issues** page in the Zeppelin cwiki space. Use it as the shared record for the report's status, owner, and next action. If access is unavailable, flag that the shared record could not be checked and keep working from authorized evidence where possible.
3. Check the original report and any existing restricted issue before adding a new record. Link duplicate reports to the existing issue when they share the same underlying problem and remediation. Continue from the existing patch or review when one exists. Keep personal worktree paths, session identifiers, and unpublished report material out of public artifacts.

## Triage and reply

Assess the reported behavior against Zeppelin's threat model. Record the security boundary involved, affected versions and configurations, evidence, open questions, and next action in the restricted issue. Mark a rejection as pending while the reply is still a draft.

Prepare an unsent reply by default. Verify the original reporter's address and check the draft's actual To and Cc for the reporter, `security@zeppelin.apache.org`, and `security@apache.org`. Check any Bcc as well. Send only with explicit authorization.

## Review and track the fix

- Keep fix review private until the maintainers handling the report confirm that the proposed public change complies with the ASF disclosure process. Keep embargoed details out of public PRs, commits, and comments.
- Track the fix and each required backport against their target branches. Record the commit verified, relevant regression tests, review findings, and CI result.
- A PR is ready for review when its current head accurately covers the stated scope, has appropriate validation, and has no unresolved author-side blocker. An actionable review finding blocks readiness until addressed and revalidated. Threads awaiting reviewer confirmation and pending formal approvals belong to the review and merge status.
- Track a verified fix, its inclusion in a released version, and any required CVE, advisory, and reporter notification as distinct milestones. Update the existing restricted issue after verifying the evidence for each transition.
