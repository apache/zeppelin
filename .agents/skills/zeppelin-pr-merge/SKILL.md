---
name: zeppelin-pr-merge
description: Prepare, dry-run, or verify an Apache Zeppelin pull request merge. Use for committer work involving PR readiness, dev/merge_pr.py, Jira resolution, or release-branch cherry-picks.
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

# Merge a Zeppelin pull request

## Before merging

1. Check the current PR head, title, and base branch in [apache/zeppelin](https://github.com/apache/zeppelin). Confirm that the PR is open, out of draft, and mergeable. Read the latest reviews and checks for that head. Surface outstanding review concerns or failing checks to the committer before proceeding.
2. Use [dev/merge_pr.py](../../../dev/merge_pr.py) from the repository root. Run a dry run with the intended options and inspect the effective command.

```bash
python3 dev/merge_pr.py --pr <number> --dry-run
```

## Choose the options

- Use `--resolve-jira` when the Jira issues in the title are ready to resolve. Leave the shared AI tooling issue [ZEPPELIN-6793](https://issues.apache.org/jira/browse/ZEPPELIN-6793) open. If it appears in the title, omit `--resolve-jira` because the script applies it to every Jira key in the title. Resolve any other eligible issue separately.
- Use `--fix-versions` for Jira resolution when the intended versions are known. Check the versions shown by the dry run.
- Use `--release-branches` only for branches intended to receive the backport. Review the change against each target branch and confirm the fix version before resolving Jira.
- Use `--push-remote` if the upstream remote is named something other than `apache`. Supply authentication through the configured environment and keep token values out of command output and PR comments.

## Merge and verify

Run the effective command when the committer explicitly asks to merge. Confirm the PR is merged and record the merge commit. For requested backports, verify that each target branch contains the corresponding change. For requested Jira updates, verify each issue's status and fix versions. Report any step that failed after the merge so it can be completed independently.
