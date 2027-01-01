---
type: Module Guide
title: "Kast relation"
description: "Defines one-hop semantic relationships, callback evidence, and value-flow facts with compiler-backed IntelliJ adapters."
resource: "repo://relation"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/engine/relation/contract/build.gradle.kts
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CompleteCallbackCallAccount.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CompleteCallbackSourceRelation.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CompleteNamedCallbackSourceReference.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CompleteStaticCallbackGraph.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/RelationCallbackObservation.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/RelationReferenceOccurrence.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/RelationRequest.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/RepresentationModel.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/ValueFlow.kt
  - path: kotlin/adapters/intellij/relation/build.gradle.kts
  - path: kotlin/adapters/intellij/relation/src/main/kotlin/io/github/amichne/kast/relation/intellij/IntellijCallbackInvocationFlow.kt
  - path: kotlin/adapters/intellij/relation/src/main/kotlin/io/github/amichne/kast/relation/intellij/IntellijCallbackSummaryReadmission.kt
  - path: kotlin/adapters/intellij/relation/src/main/kotlin/io/github/amichne/kast/relation/intellij/IntellijK2RelationSearch.kt
  - path: kotlin/engine/relation/service/build.gradle.kts
  - path: kotlin/engine/relation/service/src/main/kotlin/io/github/amichne/kast/relation/service/RelationService.kt
  - path: kotlin/engine/relation/service/src/test/kotlin/io/github/amichne/kast/relation/service/RelationServiceTest.kt
x-slopsentral-claims: |
  claim call-directions "`RelationMeaning` represents callers and callees as separate alternatives."
    in kotlin/engine/relation/AGENTS.md#scope
    pins symbol kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/RelationRequest.kt::RelationMeaning
---

# relation

## Scope

Keep one-hop semantics here. Route multi-hop expansion and continuation decisions to [traversal](../traversal/AGENTS.md).

`RelationMeaning` represents callers and callees as separate alternatives.

## Purpose

Defines one-hop semantic relationships, callback evidence, and value-flow facts with compiler-backed IntelliJ adapters.

## Key Files

- [RelationRequest.kt](contract/src/main/kotlin/io/github/amichne/kast/relation/contract/RelationRequest.kt) - exact subjects and independent expansion domains.
- [RelationReferenceOccurrence.kt](contract/src/main/kotlin/io/github/amichne/kast/relation/contract/RelationReferenceOccurrence.kt) - target identity and declaration or file ownership.
- [RelationCallbackObservation.kt](contract/src/main/kotlin/io/github/amichne/kast/relation/contract/RelationCallbackObservation.kt) - callback observations, and the caller or callee row that a proven callback edge names.
- [CompleteStaticCallbackGraph.kt](contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CompleteStaticCallbackGraph.kt) - complete callback graph admission.
- [CompleteCallbackCallAccount.kt](contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CompleteCallbackCallAccount.kt) - the account that a caller list or a callee list needs of each callback call before it concludes an absence.
- [CompleteCallbackSourceRelation.kt](contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CompleteCallbackSourceRelation.kt) - exact source relationships with explicit callback-effect gaps.
- [CompleteNamedCallbackSourceReference.kt](contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CompleteNamedCallbackSourceReference.kt) - exact callable references independent of execution completeness.
- [ValueFlow.kt](contract/src/main/kotlin/io/github/amichne/kast/relation/contract/ValueFlow.kt) - bounded one-hop transfers and unresolved obligations.
- [RepresentationModel.kt](contract/src/main/kotlin/io/github/amichne/kast/relation/contract/RepresentationModel.kt) - reviewed representation models.
- [RelationService.kt](service/src/main/kotlin/io/github/amichne/kast/relation/service/RelationService.kt) - authority admission before and after compiler work.
- [IntellijK2RelationSearch.kt](../../adapters/intellij/relation/src/main/kotlin/io/github/amichne/kast/relation/intellij/IntellijK2RelationSearch.kt) - native relationship search.
- [IntellijCallbackInvocationFlow.kt](../../adapters/intellij/relation/src/main/kotlin/io/github/amichne/kast/relation/intellij/IntellijCallbackInvocationFlow.kt) - native callback invocation evidence.
- [IntellijCallbackSummaryReadmission.kt](../../adapters/intellij/relation/src/main/kotlin/io/github/amichne/kast/relation/intellij/IntellijCallbackSummaryReadmission.kt) - fresh endpoint admission for cached summaries.

## Subdirectories

- [contract/](contract/) - relation facts, callback graphs, model evidence, and finite failures.
- [service/](service/) - relation admission and model transformations.
- [adapters/intellij/relation/](../../adapters/intellij/relation/) - K2 search, callback supply, native value sites, and bounded inventories.

## Entry Points

- Gradle projects: `:relation:contract`, `:relation:service`, and `:relation:intellij`.
- Read the [native fixture rules](../../adapters/AGENTS.md#native-fixtures) and report native results separately from JVM tests.
- `:relation:intellij:compileDeclaredEffectFixture` owns the immutable dependency archive for relation and hosted fixtures. Each case copies that archive into its temporary directory.
- `check` and `scopedCheck` in `:relation:intellij` run `dependencyFixtureTest` for archive isolation and the `nativeFixtureShard<N>` tasks. Use `nativeFixtureTest` to select a class with `--tests`.
- Check [semantic coverage selection](../../../guidance/testing.md?x-slopsentral-claim=fixture-selection#rules) separately before reporting compiler evidence.
- [RelationServiceTest.kt](service/src/test/kotlin/io/github/amichne/kast/relation/service/RelationServiceTest.kt) - relation admission and finite outcomes.

## Navigation Hints

- Read the [callback proof and fact reuse rules](../../../guidance/queries.md#callback-proof) before you change callback evidence.
- For missing callers, trace lexical ownership, callback supply, compiler bindings, and graph qualifications.
- For reuse, trace dependency continuity in `kotlin/engine/workspace/contract` (`dependency`), the callback fact store in `service` (`callback`), and fresh endpoint admission here.
- The query engine owns multi-hop scheduling, paging, and branch conservation. Relation supplies one-hop facts.
- Read the [root guide](../../../AGENTS.md) for engineering rules.
