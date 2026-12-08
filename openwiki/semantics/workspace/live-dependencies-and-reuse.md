---
type: System Explanation
title: Live dependency proofs and fact reuse
description: Explains current-owner dependency capture, complete input inventories,
  guarded callback fact reuse, capacity, and retirement.
tags:
- kast
- workspace
- relation
code_sources:
- path: workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/dependency/SemanticDependencySnapshot.kt
- path: relation/intellij/src/main/kotlin/io/github/amichne/kast/relation/intellij/dependency/IntellijSemanticDependencyCapture.kt
- path: relation/service/src/main/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackFactStore.kt
- path: runtime/hosted/build.gradle.kts
- path: relation/service/src/main/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackFactRead.kt
- path: relation/service/src/test/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackFactStoreTest.kt
- path: relation/service/src/test/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackStoreRetirementTest.kt
- path: relation/service/src/test/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackSupplierStoreTest.kt
sources:
  - id: openwiki-source-2b473a9b651ab29d71308ad0
    resource: repo://relation/intellij/src/main/kotlin/io/github/amichne/kast/relation/intellij/dependency/IntellijSemanticDependencyCapture.kt
  - id: openwiki-source-aec1bfec6881ddc3728566b2
    resource: repo://relation/service/src/main/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackFactStore.kt
  - id: openwiki-source-7fa48d17b46dccf82f4b3238
    resource: repo://runtime/hosted/build.gradle.kts
  - id: openwiki-source-e620d7484b72a53c7fa812cd
    resource: repo://settings.gradle.kts
  - id: openwiki-source-813c71be95f4777a236afa95
    resource: repo://workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/dependency/SemanticDependencySnapshot.kt
generated: { by: "codex", at: "2026-12-08T14:16:47.468Z" }
verified:
  - by: openwiki/0.9.0
    at: 2026-12-08T14:16:47.468Z
---

# Live dependency proofs and fact reuse

## Live dependency evidence supports the hosted semantic path

Three owners serve the hosted runtime.
`workspace/contract` holds the dependency snapshot contracts in its `dependency` package.
`relation/intellij` captures them from the IDE in its `dependency` package.
`relation/service` keeps the project-lifetime callback fact store in its `callback` package.
Together they capture dependency evidence and reuse detached callback facts under current live authority.
No topology, graph-service or historical SQLite module remains.

`IntellijSemanticDependencyCapture` opens a native read scope with the original authority and imported workspace model.
It captures the dependency closure, complete source inventory, and resolution inputs within that scope.
The scope releases native carriers before the detached result escapes.
Capture cost remains charged when reuse eligibility fails.
A rejected capture preserves the ordinary fresh semantic path.

## Reuse needs complete content identities

`SemanticDependencySnapshot.fromCompiler` admits one workspace and one shared dependency domain for source and resolution inventories.
Resolution inputs include SDK, compiler configuration, and classpath content identities.
URLs, SDK names, and modification counters do not establish those identities.

`reuseFrom` first admits the current original owner and environment continuity.
It then compares resolution inputs, dependency domains, and source content.
Each mismatch produces its own finite rejection.
A reuse proof admits unchanged detached facts against the current snapshot.
It never revives an old lease or continuation.

## The fact store owns bounded lifetime

`SemanticCallbackFactStore` stores complete callback summaries, complete supplier inventories, and complete named relation partitions.
Keys preserve formal identity or subject, scope, discovery constraints, and relation domain as needed.
Publication and lookup pass through current-owner admission before synchronized store decisions.
Entry count and retained bytes share explicit limits.

The store starts empty, becomes owned by one authority, and can retire permanently.
A different owner cannot adopt old entries because its detached values happen to match.
The store also checks that supplied facts belong to the snapshot basis.
A capacity rejection cannot invent a successful cache result.

These proofs establish eligibility for reuse.
The callback completion owner still discharges semantic obligations before public completion.
Measure installed latency separately from cache counts or reduced source work.

## Focused tests

- [SemanticCallbackFactStoreTest.kt](../../../relation/service/src/test/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackFactStoreTest.kt)
- [SemanticCallbackStoreRetirementTest.kt](../../../relation/service/src/test/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackStoreRetirementTest.kt)
- [SemanticCallbackSupplierStoreTest.kt](../../../relation/service/src/test/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackSupplierStoreTest.kt)

## Source owners

- [SemanticDependencySnapshot.kt](../../../workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/dependency/SemanticDependencySnapshot.kt)
- [IntellijSemanticDependencyCapture.kt](../../../relation/intellij/src/main/kotlin/io/github/amichne/kast/relation/intellij/dependency/IntellijSemanticDependencyCapture.kt)
- [SemanticCallbackFactStore.kt](../../../relation/service/src/main/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackFactStore.kt)
- [`build.gradle.kts`](../../../runtime/hosted/build.gradle.kts)
- [SemanticCallbackFactRead.kt](../../../relation/service/src/main/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackFactRead.kt)

## Read next

- [Callback reuse](../relation/callback-reuse-and-completion.md)
- [Hosted composition](../../runtime/hosted-composition-and-publication.md)
