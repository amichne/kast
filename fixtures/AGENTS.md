---
type: Engineering Guide
title: "Product test workspaces"
description: "Keep test workspaces minimal and preserve the inputs the consuming tests exercise."
resource: "repo://fixtures"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: fixtures/semantic-fixture/settings.gradle.kts
---

# Product test workspaces

## Scope

Keep test workspaces minimal and preserve the inputs the consuming tests exercise.

The semantic fixture includes `:core`, `:logging` and `:noise0`.

Find the consumer by fixture directory name before changing a source root or dependency. Run its focused selector and check [the fixture switch](../AGENTS.claims#fixture-selection) before reporting compiler coverage.
Keep evaluation-only tasks in [experiments](../experiments/AGENTS.md).
