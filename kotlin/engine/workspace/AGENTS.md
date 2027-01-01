---
type: Module Guide
title: "Kast workspace"
description: "Defines workspace identity and read authority, then admits bounded semantic reads from projects open in IntelliJ IDEA."
resource: "repo://workspace"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/engine/workspace/contract/build.gradle.kts
  - path: kotlin/engine/workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/SemanticReadLease.kt
  - path: kotlin/engine/workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/SemanticReadAuthority.kt
  - path: kotlin/adapters/intellij/workspace-read/build.gradle.kts
  - path: kotlin/adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/LiveDetachedModelCapture.kt
  - path: kotlin/adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/IntellijLocalCompilerOwner.kt
  - path: kotlin/adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/IntellijReadObservation.kt
  - path: kotlin/adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedQueryExecutor.kt
  - path: kotlin/adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadPublicationAdmission.kt
  - path: kotlin/adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadPublicationEffect.kt
  - path: kotlin/adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadTransaction.kt
  - path: kotlin/adapters/intellij/workspace-read/src/test/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedQueryExecutorTest.kt
  - path: kotlin/adapters/intellij/workspace-read/src/test/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadTransactionTest.kt
x-slopsentral-claims: |
  claim published-read "`SemanticReadAuthority` has two owners: a published `SemanticReadLease` and a `LiveSemanticReadAuthority`."
    in kotlin/engine/workspace/AGENTS.md#scope
    pins symbol kotlin/engine/workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/SemanticReadAuthority.kt::SemanticReadAuthority
---

# workspace

## Scope

Use this tree to decide which read authority a caller holds. Check lifetime and publication before handing results to [runtime](../../host/AGENTS.md).

`SemanticReadAuthority` has two owners: a published `SemanticReadLease` and a `LiveSemanticReadAuthority`.

## Purpose

Defines workspace identity and read authority, then admits bounded semantic reads from projects open in IntelliJ IDEA.

## Key Files

- [SemanticReadLease.kt](contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/SemanticReadLease.kt) - canonical root identity, and the lease on one published generation.
- [SemanticReadAuthority.kt](contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/SemanticReadAuthority.kt) - published and live read authority.
- [ImportedSourceRoots.kt](contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/ImportedSourceRoots.kt) - the proof that the evidence sources of one read were imported.
- [HostedQueryExecutor.kt](../../adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedQueryExecutor.kt) - admission, cancellation, deadlines, and final publication.
- [HostedReadTransaction.kt](../../adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadTransaction.kt) - freshness admission and revalidation.
- [HostedReadPublicationAdmission.kt](../../adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadPublicationAdmission.kt) - response capacity admission before provider work.
- [HostedReadPublicationEffect.kt](../../adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadPublicationEffect.kt) - the admitted publication effect and rejection evidence.
- [LiveDetachedModelCapture.kt](../../adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/LiveDetachedModelCapture.kt) - capture of the existing imported project model.
- [IntellijLocalCompilerOwner.kt](../../adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/IntellijLocalCompilerOwner.kt) - shared K2 selection of named owners for local declarations.
- [IntellijReadObservation.kt](../../adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/IntellijReadObservation.kt) - bounded read stages and counters.

## Subdirectories

- [contract/](contract/) - roots, model identities, epochs, and read evidence.
- [adapters/gradle/android-model/](../../adapters/gradle/android-model/) - variant, source and dependency facts of Android projects, read in the Gradle daemon.
- [adapters/intellij/workspace-read/](../../adapters/intellij/workspace-read/) - IDE model capture, freshness listeners, read admission, and diagnostics.

## Entry Points

- Gradle projects: `:workspace:contract`, `:workspace:gradle-android` and `:workspace:intellij-read`.
- [HostedReadTransactionTest.kt](../../adapters/intellij/workspace-read/src/test/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadTransactionTest.kt) - freshness transitions.
- [HostedQueryExecutorTest.kt](../../adapters/intellij/workspace-read/src/test/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedQueryExecutorTest.kt) - execution and cancellation outcomes.

## Navigation Hints

- For stale reads, start with `HostedReadTransaction` and the reported execution stage.
- For cancellation or output capacity, start with `HostedQueryExecutor` and the publication owners.
- IDEA owns project import, indexing, and project lifetime. Explicit refresh orchestration lives in `kotlin/host/intellij`.
- Read the [root guide](../../../AGENTS.md) for engineering rules.
