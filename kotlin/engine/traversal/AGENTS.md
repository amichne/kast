---
type: Module Guide
title: "Kast traversal"
description: "Defines graph traversal and executes it through the existing relation operation."
resource: "repo://traversal"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/engine/traversal/contract/build.gradle.kts
  - path: kotlin/engine/traversal/contract/src/main/kotlin/io/github/amichne/kast/traversal/contract/TraversalContinuation.kt
  - path: kotlin/engine/traversal/contract/src/main/kotlin/io/github/amichne/kast/traversal/contract/TraversalPartialExpansion.kt
  - path: kotlin/engine/traversal/contract/src/main/kotlin/io/github/amichne/kast/traversal/contract/TraversalPlan.kt
  - path: kotlin/engine/traversal/contract/src/main/kotlin/io/github/amichne/kast/traversal/contract/TraversalReferenceObservation.kt
  - path: kotlin/engine/traversal/service/build.gradle.kts
  - path: kotlin/engine/traversal/service/src/main/kotlin/io/github/amichne/kast/traversal/service/RelationBackedTraversal.kt
  - path: kotlin/engine/traversal/service/src/main/kotlin/io/github/amichne/kast/traversal/service/TraversalService.kt
  - path: kotlin/engine/traversal/service/src/test/kotlin/io/github/amichne/kast/traversal/service/ExhaustiveTraversalTest.kt
  - path: kotlin/engine/traversal/service/src/test/kotlin/io/github/amichne/kast/traversal/service/TraversalExpansionDomainTest.kt
x-slopsentral-claims: |
  claim traversal-bytes "`TraversalByteLimit.parse` rejects zero and negative values with `NOT_POSITIVE`."
    in kotlin/engine/traversal/AGENTS.md#scope
    pins symbol kotlin/engine/traversal/contract/src/main/kotlin/io/github/amichne/kast/traversal/contract/TraversalPlan.kt::TraversalByteLimit
---

# traversal

## Scope

Keep expansion limits and continuation state here. Test the limit boundary independently of [relation lookup](../relation/AGENTS.md).

`TraversalByteLimit.parse` rejects zero and negative values with `NOT_POSITIVE`.

## Purpose

Defines graph traversal and executes it through the existing relation operation.

## Key Files

- [TraversalPlan.kt](contract/src/main/kotlin/io/github/amichne/kast/traversal/contract/TraversalPlan.kt) - strategy, depth, budgets, and expansion domain.
- [TraversalContinuation.kt](contract/src/main/kotlin/io/github/amichne/kast/traversal/contract/TraversalContinuation.kt) - authority-bound frontier and remaining work.
- [TraversalPartialExpansion.kt](contract/src/main/kotlin/io/github/amichne/kast/traversal/contract/TraversalPartialExpansion.kt) - partly expanded subjects and remaining work.
- [TraversalReferenceObservation.kt](contract/src/main/kotlin/io/github/amichne/kast/traversal/contract/TraversalReferenceObservation.kt) - file-level occurrences without invented graph endpoints.
- [TraversalService.kt](service/src/main/kotlin/io/github/amichne/kast/traversal/service/TraversalService.kt) - traversal admission and orchestration.
- [RelationBackedTraversal.kt](service/src/main/kotlin/io/github/amichne/kast/traversal/service/RelationBackedTraversal.kt) - one-hop reads and frontier transitions.

## Subdirectories

- [contract/](contract/) - plans, frontier state, progress, continuations, and outcomes.
- [service/](service/) - relation-backed traversal and its tests.

## Entry Points

- Gradle projects: `:traversal:contract` and `:traversal:service`.
- [ExhaustiveTraversalTest.kt](service/src/test/kotlin/io/github/amichne/kast/traversal/service/ExhaustiveTraversalTest.kt) - exhaustive traversal cases.
- [TraversalExpansionDomainTest.kt](service/src/test/kotlin/io/github/amichne/kast/traversal/service/TraversalExpansionDomainTest.kt) - domain constraints.

## Navigation Hints

- For omitted nodes, examine the depth, expansion domain, coverage, and partial frontier before changing enumeration.
- For the public `WALK` stage, trace query admission and projection into this service.
- `TraversalBudget.RunnerControlled` needs a `RunnerControlledRelationBudget` for one-hop reads. Keep that proof through every page and continuation.
- `TraversalDispatch.THROUGH_SUPERS` expands each `CALLERS` node with `CALLERS` and `SUPERS`. A frontier entry and a visited key carry their meaning, so one node can be expanded once per meaning.
- Explicit depth, fan-out, and expansion scopes define the question. Output page limits do not define semantic completion.
- The public `TRACE` stage has a fixed topology in the query engine. It does not expose arbitrary traversal depth.
- Read the [root guide](../../../AGENTS.md) for engineering rules.
