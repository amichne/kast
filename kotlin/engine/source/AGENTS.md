---
type: Module Guide
title: "Kast source"
description: "Defines exact source anchors, UTF-16 coordinates, snapshots, and bounded source reads through IntelliJ IDEA."
resource: "repo://source"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/engine/source/contract/build.gradle.kts
  - path: kotlin/engine/source/contract/src/main/kotlin/io/github/amichne/kast/source/contract/SourceReadCursor.kt
  - path: kotlin/engine/source/contract/src/main/kotlin/io/github/amichne/kast/source/contract/SourceSelector.kt
  - path: kotlin/engine/source/contract/src/main/kotlin/io/github/amichne/kast/source/contract/Utf16Coordinate.kt
  - path: kotlin/adapters/intellij/source/build.gradle.kts
  - path: kotlin/adapters/intellij/source/src/main/kotlin/io/github/amichne/kast/source/intellij/IntellijSourceEntityPageCollector.kt
  - path: kotlin/adapters/intellij/source/src/main/kotlin/io/github/amichne/kast/source/intellij/IntellijSourceReadPort.kt
  - path: kotlin/adapters/intellij/source/src/main/kotlin/io/github/amichne/kast/source/intellij/IntellijSourceTraversal.kt
  - path: kotlin/engine/source/service/build.gradle.kts
  - path: kotlin/engine/source/service/src/main/kotlin/io/github/amichne/kast/source/service/SourceReadService.kt
x-slopsentral-claims: |
  claim source-regions "`SourceRegionKind` distinguishes anchors, declarations, callable bodies, class bodies, files and windows."
    in kotlin/engine/source/AGENTS.md#scope
    pins symbol kotlin/engine/source/contract/src/main/kotlin/io/github/amichne/kast/source/contract/SourceSelector.kt::SourceRegionKind
---

# source

## Scope

Handle source coordinates, snapshots and selectors here. Check declaration identity in [symbol](../symbol/AGENTS.md).

`SourceRegionKind` distinguishes anchors, declarations, callable bodies, class bodies, files and windows.

## Purpose

Defines exact source anchors, UTF-16 coordinates, snapshots, and bounded source reads through IntelliJ IDEA.

## Key Files

- [SourceSelector.kt](contract/src/main/kotlin/io/github/amichne/kast/source/contract/SourceSelector.kt) - source selection and snapshot identity.
- [SourceReadCursor.kt](contract/src/main/kotlin/io/github/amichne/kast/source/contract/SourceReadCursor.kt) - request-bound structural progress.
- [Utf16Coordinate.kt](contract/src/main/kotlin/io/github/amichne/kast/source/contract/Utf16Coordinate.kt) - source coordinate invariants.
- [SourceReadService.kt](service/src/main/kotlin/io/github/amichne/kast/source/service/SourceReadService.kt) - source admission and final content revalidation.
- [IntellijSourceReadPort.kt](../../adapters/intellij/source/src/main/kotlin/io/github/amichne/kast/source/intellij/IntellijSourceReadPort.kt) - the native source read adapter.
- [IntellijSourceEntityPageCollector.kt](../../adapters/intellij/source/src/main/kotlin/io/github/amichne/kast/source/intellij/IntellijSourceEntityPageCollector.kt) - kind admission before projection and page capacity.
- [IntellijSourceTraversal.kt](../../adapters/intellij/source/src/main/kotlin/io/github/amichne/kast/source/intellij/IntellijSourceTraversal.kt) - structural continuation without prefix replay.

## Subdirectories

- [contract/](contract/) - anchors, selectors, ranges, snapshots, ports, and outcomes.
- [service/](service/) - source admission and orchestration.
- [adapters/intellij/source/](../../adapters/intellij/source/) - PSI reads, entity collection, and local declaration addresses.

## Entry Points

- Gradle projects: `:source:contract`, `:source:service`, and `:source:intellij`.

## Navigation Hints

- For offset errors, establish UTF-16 and snapshot semantics before the native read.
- Keep candidate, symbol, and source-selector failures distinct through protocol projection.
- For pagination, trace `SourceReadCursor` into the structural traversal and hosted source store.
- Read the [root guide](../../../AGENTS.md) for engineering rules.
