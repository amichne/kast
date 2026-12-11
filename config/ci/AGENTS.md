---
type: Engineering Guide
title: "CI task selection"
description: "Keep shared task definitions in `tasks/` and include new task files from the root configuration."
resource: "repo://config/ci"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: config/ci/tasks/dev.toml
---

# CI task selection

## Scope

Keep shared task definitions in `tasks/` and include new task files from the [root configuration](../../mise.toml).

The module task expands colon-prefixed arguments to `scopedCheck` tasks and requests `:verifyVerificationGraph` in the same Gradle invocation.

Check `mise tasks` and the [workflow contract](../../.github/scripts/ci/workflow_contract.py) after editing task names.
Review [the fixture switch](../../AGENTS.claims#fixture-selection) before changing the exclusion list. After changing module dependencies or source roots, run `mise run generated --write verification-graph` and inspect the graph diff.
