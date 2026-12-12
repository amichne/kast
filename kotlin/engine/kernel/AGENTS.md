---
type: Module Guide
title: "Kast kernel"
description: "Defines shared outcomes, evidence, refinement, identity, budgets, and observability for the semantic domains."
resource: "repo://kernel"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/engine/kernel/build.gradle.kts
  - path: kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/EvidenceEnvelope.kt
  - path: kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/ExecutionBudget.kt
  - path: kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/KastObservability.kt
  - path: kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/OperationOutcome.kt
  - path: kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/ReadLimits.kt
  - path: kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/Refinement.kt
  - path: kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/ResourceBudget.kt
  - path: kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/ResultAllowance.kt
  - path: kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/WorkAllowance.kt
  - path: kotlin/engine/kernel/src/test/kotlin/io/github/amichne/kast/kernel/ExecutionBudgetTest.kt
  - path: kotlin/engine/kernel/src/test/kotlin/io/github/amichne/kast/kernel/ReadLimitsTest.kt
x-slopsentral-claims: |
  claim outcome-evidence "Complete and qualified outcomes carry an `EvidenceEnvelope`, while `OperationOutcome.Rejected` carries only the rejection reason."
    in kotlin/engine/kernel/AGENTS.md#scope
    pins symbol kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/OperationOutcome.kt::OperationOutcome
---

# kernel

## Scope

Keep shared result types independent of transport. Check how each domain projects all outcome variants.

Complete and qualified outcomes carry an `EvidenceEnvelope`, while `OperationOutcome.Rejected` carries only the rejection reason.

## Purpose

Defines shared outcomes, evidence, refinement, identity, budgets, and observability for the semantic domains.

## Key Files

- [OperationOutcome.kt](src/main/kotlin/io/github/amichne/kast/kernel/OperationOutcome.kt) - complete, qualified, and rejected outcomes.
- [EvidenceEnvelope.kt](src/main/kotlin/io/github/amichne/kast/kernel/EvidenceEnvelope.kt) - payload evidence and its authority.
- [Refinement.kt](src/main/kotlin/io/github/amichne/kast/kernel/Refinement.kt) - typed admission and finite failure.
- [ExecutionBudget.kt](src/main/kotlin/io/github/amichne/kast/kernel/ExecutionBudget.kt) - caller grants, default grants, ceilings, and clamp evidence.
- [ResourceBudget.kt](src/main/kotlin/io/github/amichne/kast/kernel/ResourceBudget.kt) - finite grants and the explicit `RunnerControlled` variant.
- [WorkAllowance.kt](src/main/kotlin/io/github/amichne/kast/kernel/WorkAllowance.kt) and [ResultAllowance.kt](src/main/kotlin/io/github/amichne/kast/kernel/ResultAllowance.kt) - finite or unlimited semantic allowances.
- [ReadLimits.kt](src/main/kotlin/io/github/amichne/kast/kernel/ReadLimits.kt) - read, retention, and concurrency limits.
- [KastObservability.kt](src/main/kotlin/io/github/amichne/kast/kernel/KastObservability.kt) - the domain observability port.

## Subdirectories

- [src/main/](src/main/) - shared contracts.
- [src/test/](src/test/) - invariant and serialization tests.

## Entry Points

- Gradle project: `:kernel`.
- [ExecutionBudgetTest.kt](src/test/kotlin/io/github/amichne/kast/kernel/ExecutionBudgetTest.kt) - grant and ceiling cases.
- [ReadLimitsTest.kt](src/test/kotlin/io/github/amichne/kast/kernel/ReadLimitsTest.kt) - limit admission cases.

## Navigation Hints

- For a shared proof or failure, start with `OperationOutcome` and `Refinement`.
- Keep domain-specific meaning in the domain contract.
- Carry the budget variant through consumers. Keep finite output pages separate from unlimited semantic allowances. Do not encode unlimited grants with numeric sentinels.
- Read the [root guide](../../../AGENTS.md) for engineering rules.
