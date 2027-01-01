---
type: Engineering Guide
title: "Product test workspaces"
description: "Keep test workspaces minimal and preserve the inputs the consuming tests exercise."
resource: "repo://fixtures"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: config/prepared-checkout/prepared-checkout
  - path: fixtures/prepared-checkout/expected.json
  - path: fixtures/semantic-fixture/settings.gradle.kts
x-slopsentral-claims: |
  claim semantic-projects "The semantic fixture includes `:core`, `:logging` and `:noise0`."
    in fixtures/AGENTS.md#scope
    pins lines fixtures/semantic-fixture/settings.gradle.kts#L2-L2
---

# Product test workspaces

## Scope

Keep test workspaces minimal and preserve the inputs the consuming tests exercise.

The semantic fixture includes `:core`, `:logging` and `:noise0`.

Find the consumer by fixture directory name before changing a source root or dependency. Run its focused selector and check [the fixture switch](../guidance/testing.md?x-slopsentral-claim=fixture-selection#rules) before reporting compiler coverage.
Keep evaluation-only tasks in [experiments](../experiments/AGENTS.md).

## Prepared checkout

`prepared-checkout/main` and `prepared-checkout/branch` are complete trees. `config/prepared-checkout/prepared-checkout materialize DESTINATION` commits them in that order, and `check` compares a caller answer with `expected.json`.
Write `expected.json` from the two trees. Never copy it from an answer of Kast.
