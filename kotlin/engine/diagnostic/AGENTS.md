---
type: Module Guide
title: "Kast diagnostic"
description: "Defines compiler diagnostics and bounded scans, with service admission and IntelliJ collection adapters."
resource: "repo://diagnostic"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/engine/diagnostic/contract/build.gradle.kts
  - path: kotlin/engine/diagnostic/contract/src/main/kotlin/io/github/amichne/kast/diagnostic/contract/DiagnosticOutcome.kt
  - path: kotlin/engine/diagnostic/contract/src/main/kotlin/io/github/amichne/kast/diagnostic/contract/DiagnosticScan.kt
  - path: kotlin/engine/diagnostic/contract/src/main/kotlin/io/github/amichne/kast/diagnostic/contract/DiagnosticScopeQuery.kt
  - path: kotlin/adapters/intellij/diagnostic/build.gradle.kts
  - path: kotlin/adapters/intellij/diagnostic/src/main/kotlin/io/github/amichne/kast/diagnostic/intellij/IntellijDiagnosticCompilerAdapter.kt
  - path: kotlin/engine/diagnostic/service/build.gradle.kts
  - path: kotlin/engine/diagnostic/service/src/main/kotlin/io/github/amichne/kast/diagnostic/service/DiagnosticScanService.kt
  - path: kotlin/engine/diagnostic/service/src/main/kotlin/io/github/amichne/kast/diagnostic/service/DiagnosticService.kt
  - path: kotlin/engine/diagnostic/service/src/test/kotlin/io/github/amichne/kast/diagnostic/service/DiagnosticScanServiceTest.kt
x-slopsentral-claims: |
  claim diagnostic-scope "`DiagnosticBatch.create` rejects a fact unless its scope is the same instance as the requested scope."
    in kotlin/engine/diagnostic/AGENTS.md#scope
    pins symbol kotlin/engine/diagnostic/contract/src/main/kotlin/io/github/amichne/kast/diagnostic/contract/DiagnosticOutcome.kt::DiagnosticBatch
---

# diagnostic

## Scope

Check batch admission before debugging compiler collection. Test a mismatched scope alongside a successful batch.

`DiagnosticBatch.create` rejects a fact unless its scope is the same instance as the requested scope.

## Purpose

Defines compiler diagnostics and bounded scans, with service admission and IntelliJ collection adapters.

## Key Files

- [DiagnosticScopeQuery.kt](contract/src/main/kotlin/io/github/amichne/kast/diagnostic/contract/DiagnosticScopeQuery.kt) - diagnostic scope and authority.
- [DiagnosticOutcome.kt](contract/src/main/kotlin/io/github/amichne/kast/diagnostic/contract/DiagnosticOutcome.kt) - typed diagnostic outcomes.
- [DiagnosticScan.kt](contract/src/main/kotlin/io/github/amichne/kast/diagnostic/contract/DiagnosticScan.kt) - enumeration, analysis, and output progress.
- [DiagnosticService.kt](service/src/main/kotlin/io/github/amichne/kast/diagnostic/service/DiagnosticService.kt) - diagnostic admission and collection.
- [DiagnosticScanService.kt](service/src/main/kotlin/io/github/amichne/kast/diagnostic/service/DiagnosticScanService.kt) - bounded scan chunks and complete-file suffixes.
- [IntellijDiagnosticCompilerAdapter.kt](../../adapters/intellij/diagnostic/src/main/kotlin/io/github/amichne/kast/diagnostic/intellij/IntellijDiagnosticCompilerAdapter.kt) - the native compiler adapter.

## Subdirectories

- [contract/](contract/) - diagnostic facts, scopes, scan state, and outcomes.
- [service/](service/) - collection and scan orchestration.
- [adapters/intellij/diagnostic/](../../adapters/intellij/diagnostic/) - project-bound enumeration and compiler-backed collection.

## Entry Points

- Gradle projects: `:diagnostic:contract`, `:diagnostic:service`, and `:diagnostic:intellij`.
- [DiagnosticScanServiceTest.kt](service/src/test/kotlin/io/github/amichne/kast/diagnostic/service/DiagnosticScanServiceTest.kt) - scan progress, authority, and grants.

## Navigation Hints

- For missing diagnostics, examine scope and scan coverage before the native collector.
- For timeout or output fitting, trace hosted diagnostic completion and retained suffixes in `kotlin/host/intellij`.
- Read the [root guide](../../../AGENTS.md) for engineering rules.
