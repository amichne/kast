---
type: Engineering Guide
title: "Kotlin projects"
description: "Find the JVM owner of a request and select its Gradle checks."
resource: "repo://kotlin"
tags: [kast, kotlin, navigation]
timestamp: "2026-12-12T17:41:18Z"
source_revision: cc71160286471269817810a953186868cecc202d
code_sources:
  - path: build-logic/project-layout/src/main/kotlin/support/architecture/layout/ProjectInventory.kt
  - path: gradle/projects.tsv
  - path: settings.gradle.kts
x-slopsentral-claims: |
  claim reserved-project-segment "The inventory rejects an exact `build` segment in a logical project ID or a project directory."
    in kotlin/AGENTS.md#scope
    pins lines build-logic/project-layout/src/main/kotlin/support/architecture/layout/ProjectInventory.kt#L70-L73
---

# Kotlin projects

## Scope

Read the [repository rules](../AGENTS.md) first. Use [projects.tsv](../gradle/projects.tsv) to look up a Gradle ID, directory, role and capability together.
The inventory rejects an exact `build` segment in a logical project ID or a project directory.

| Question | Start here |
| --- | --- |
| Which JVM entry handles the request? | [Control](apps/control/AGENTS.md), [coordinator](apps/coordinator/AGENTS.md) or [management](apps/management/AGENTS.md). For the public executable see [Go Control](../control-go/AGENTS.md). |
| What does a query mean? | [Query](engine/query/AGENTS.md), then [symbol](engine/symbol/AGENTS.md), [source](engine/source/AGENTS.md), [relation](engine/relation/AGENTS.md), [traversal](engine/traversal/AGENTS.md) or [diagnostic](engine/diagnostic/AGENTS.md). |
| Which state or operation is valid? | [Kernel](engine/kernel/AGENTS.md), [workspace](engine/workspace/AGENTS.md), [change](engine/change/AGENTS.md) and [evidence](engine/evidence/AGENTS.md). |
| Where is a root spelling checked? | [Read evidence](engine/evidence/AGENTS.md) owns the checks. [Platform](platform/filesystem/syntax/) supplies native path syntax. |
| Where does a request acquire a wire shape? | [Protocol](protocol/AGENTS.md), including [query](protocol/query/) and [change](protocol/change/). |
| Where does code reach IntelliJ or SQLite? | [Adapters](adapters/AGENTS.md). Follow [Host](host/AGENTS.md) for in-IDE composition and read lifetimes. |
| Who starts or stops a managed Host? | [Launch preparation](adapters/headless/launch/) builds its specification. [Process operations](platform/process/) start it and observe exit. The [coordinator](apps/coordinator/AGENTS.md) and [Control](apps/control/AGENTS.md) choose when to stop. |
| Where is socket ownership checked? | [Unix sockets](platform/sockets/) check file type and identity. Trace private lease files in [filesystem I/O](platform/filesystem/io/). |
| Where does installation state live? | [Distribution](distribution/AGENTS.md). Keep release assembly in [the root release tree](../distribution/release/AGENTS.md). |

## Checks

Choose the smallest owning project first. For a traversal budget, run `mise run module :traversal:contract :traversal:service`.
Keep tests and test fixtures in their owner's source sets.
Before changing a project or a generated source root, follow the [inventory](../gradle/AGENTS.md) and [build conventions](../build-logic/AGENTS.md).
Check `mise run gradle verifyKastArchitecture verifyVerificationGraph` after a dependency change.
