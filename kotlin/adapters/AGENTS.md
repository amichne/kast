---
type: Engineering Guide
title: "IntelliJ, SQLite and headless launch adapters"
description: "Connect each implementation to its domain guide, authority and verification task."
resource: "repo://kotlin/adapters"
tags: [kast, kotlin, intellij, sqlite]
timestamp: "2026-12-12T17:41:18Z"
source_revision: cc71160286471269817810a953186868cecc202d
code_sources:
  - path: gradle/projects.tsv
  - path: kotlin/adapters/headless/launch/build.gradle.kts
  - path: kotlin/adapters/intellij/change/build.gradle.kts
  - path: kotlin/adapters/intellij/workspace-read/build.gradle.kts
  - path: kotlin/adapters/sqlite/evidence/build.gradle.kts
x-slopsentral-claims: |
  claim ide-roles "The workspace read adapter applies `kast.role.ide-read-only` and the change adapter applies `kast.role.intellij-write`."
    in kotlin/adapters/AGENTS.md#scope
    pins lines kotlin/adapters/intellij/workspace-read/build.gradle.kts#L11-L11
    pins lines kotlin/adapters/intellij/change/build.gradle.kts#L6-L6
---

# IntelliJ, SQLite and headless launch adapters

## Scope

The workspace read adapter applies `kast.role.ide-read-only` and the change adapter applies `kast.role.intellij-write`.
Keep the existing authority checks at each operation. Pass detached results to the engine and bind implementations in the [Host](../host/AGENTS.md).
Read the matching domain guide for invariants, failure cases and fixture instructions.

| Implementation | Domain guide | Project for `mise run module` |
| --- | --- | --- |
| [Read admission](intellij/workspace-read/) | [Workspace](../engine/workspace/AGENTS.md) | `:workspace:intellij-read` |
| [Discovery and resolution](intellij/symbol/) | [Symbol](../engine/symbol/AGENTS.md) | `:symbol:intellij` |
| [PSI source capture](intellij/source/) | [Source](../engine/source/AGENTS.md) | `:source:intellij` |
| [Connections and callback evidence](intellij/relation/) | [Relation](../engine/relation/AGENTS.md) | `:relation:intellij` |
| [Compiler findings](intellij/diagnostic/) | [Diagnostic](../engine/diagnostic/AGENTS.md) | `:diagnostic:intellij` |
| [Writes and rollback](intellij/change/) | [Change](../engine/change/AGENTS.md) | `:change:intellij` |
| [Durable journals and plans](sqlite/evidence/) | [Evidence](../engine/evidence/AGENTS.md) | `:evidence:sqlite` |
| [Managed launch outside IntelliJ](headless/launch/) | [Installation](../distribution/AGENTS.md) | `:headless:launch` |

The [process adapter](../platform/process/) starts the prepared command. Inside IntelliJ, both entry modes use the [Host](../host/AGENTS.md).

Read the [native fixture rules](intellij/relation/NATIVE_FIXTURES.md) before changing compiler inputs.
Check the [fixture switch](../../AGENTS.md?x-slopsentral-claim=fixture-selection#testing) and inspect actual test results before reporting coverage.
