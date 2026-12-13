---
name: zeppelin-contributions
description: Use when preparing, opening, or reviewing an Apache Zeppelin pull request for code or documentation. Covers finding the Jira issue, using the fork-and-pull workflow, validating the change, and completing the PR template.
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

# Contributing to Apache Zeppelin

1. Read the repository's [AGENTS.md](../../../AGENTS.md) and any instructions for the affected directories. Work from a feature branch in your fork and target the appropriate upstream branch in `apache/zeppelin`.
2. Search [Zeppelin Jira](https://issues.apache.org/jira/browse/ZEPPELIN) for an existing issue before opening one. For small contributor AI tooling changes, see [ai-tooling-contributions](../ai-tooling-contributions/SKILL.md) for when to use the shared key. Put the applicable Jira key in the PR title and link the issue in the body.
3. Run the relevant checks using the instructions in the target checkout. Include regression coverage for behavior changes as required by the repository guidelines. For documentation or website changes, build or preview the affected pages when applicable.
4. Use the [current PR template](../../../.github/PULL_REQUEST_TEMPLATE). Explain the change and its purpose, choose the PR type, record the tests you ran and any remaining checks, and include screenshots when they help reviewers. Address documentation, compatibility, and license updates when relevant.
5. Check GitHub CI and respond to review feedback. Consult the contribution guidelines for the review process.

## References

- [Contribution guidelines](https://zeppelin.apache.org/contribution/contributions.html) for the fork-and-pull and review process. Use the target checkout's instructions for build commands, tool versions, and CI.
- [Contributing code](../../../docs/development/contribution/how_to_contribute_code.md) for development setup and [contributing to the website](../../../docs/development/contribution/how_to_contribute_website.md) for documentation setup.
