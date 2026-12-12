---
type: Module Guide
title: "Kast workspace"
description: "Defines workspace identity and read authority, then admits bounded semantic reads from projects open in IntelliJ IDEA."
resource: "repo://workspace"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: kotlin/engine/workspace/contract/build.gradle.kts
  - path: kotlin/engine/workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/CanonicalSemanticProjectRoot.kt
  - path: kotlin/engine/workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/SemanticReadAuthority.kt
  - path: workspace/intellij-read/build.gradle.kts
  - path: workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/DetachedModelCapture.kt
  - path: workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/IntellijLocalCompilerOwner.kt
  - path: workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/IntellijReadObservation.kt
  - path: workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedQueryExecutor.kt
  - path: workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadPublicationAdmission.kt
  - path: workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadPublicationEffect.kt
  - path: workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadTransaction.kt
  - path: workspace/intellij-read/src/test/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedQueryExecutorTest.kt
  - path: workspace/intellij-read/src/test/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadTransactionTest.kt
x-slopsentral-claims: |
  claim published-read "`SemanticReadAuthority.requirePublished` accepts a published lease and rejects live authority with `LIVE_AUTHORITY`."
    in kotlin/engine/workspace/AGENTS.md#scope
    pins symbol kotlin/engine/workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/SemanticReadAuthority.kt::SemanticReadAuthority
---

# workspace

## Scope

Use this tree to decide which read authority a caller holds. Check lifetime and publication before handing results to [runtime](../../../runtime/AGENTS.md).

`SemanticReadAuthority.requirePublished` accepts a published lease and rejects live authority with `LIVE_AUTHORITY`.

## Purpose

Defines workspace identity and read authority, then admits bounded semantic reads from projects open in IntelliJ IDEA.

## Key Files

- [CanonicalSemanticProjectRoot.kt](contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/CanonicalSemanticProjectRoot.kt) - canonical root identity.
- [SemanticReadAuthority.kt](contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/SemanticReadAuthority.kt) - published and live read authority.
- [HostedQueryExecutor.kt](../../../workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedQueryExecutor.kt) - admission, cancellation, deadlines, and final publication.
- [HostedReadTransaction.kt](../../../workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadTransaction.kt) - freshness admission and revalidation.
- [HostedReadPublicationAdmission.kt](../../../workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadPublicationAdmission.kt) - response capacity admission before provider work.
- [HostedReadPublicationEffect.kt](../../../workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadPublicationEffect.kt) - the admitted publication effect and rejection evidence.
- [DetachedModelCapture.kt](../../../workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/DetachedModelCapture.kt) - capture of the existing imported project model.
- [IntellijLocalCompilerOwner.kt](../../../workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/IntellijLocalCompilerOwner.kt) - shared K2 selection of named owners for local declarations.
- [IntellijReadObservation.kt](../../../workspace/intellij-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/IntellijReadObservation.kt) - bounded read stages and counters.

## Subdirectories

- [contract/](contract/) - roots, model identities, epochs, and read evidence.
- [intellij-read/](../../../workspace/intellij-read/) - IDE model capture, freshness listeners, read admission, and diagnostics.

## Entry Points

- Gradle projects: `:workspace:contract` and `:workspace:intellij-read`.
- [HostedReadTransactionTest.kt](../../../workspace/intellij-read/src/test/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadTransactionTest.kt) - freshness transitions.
- [HostedQueryExecutorTest.kt](../../../workspace/intellij-read/src/test/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedQueryExecutorTest.kt) - execution and cancellation outcomes.

## Navigation Hints

- For stale reads, start with `HostedReadTransaction` and the reported execution stage.
- For cancellation or output capacity, start with `HostedQueryExecutor` and the publication owners.
- IDEA owns project import, indexing, and project lifetime. Explicit refresh orchestration lives in `runtime/hosted`.
- Read the [root guide](../../../AGENTS.md) for engineering rules.
