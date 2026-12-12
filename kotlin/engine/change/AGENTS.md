---
type: Module Guide
title: "Kast change"
description: "Owns typed source mutation through explicit intent, planning, application, receipt, and recovery phases."
resource: "repo://change"
tags: [kast, navigation]
timestamp: "2026-12-12T19:03:40Z"
source_revision: 940f712b55edcda584883cb22680c0ef3efd1e7f
code_sources:
  - path: kotlin/engine/change/apply/build.gradle.kts
  - path: kotlin/engine/change/contract/build.gradle.kts
  - path: kotlin/engine/change/contract/src/main/kotlin/io/github/amichne/kast/change/contract/LiveAddDeclarationPlanCodec.kt
  - path: kotlin/engine/change/contract/src/main/kotlin/io/github/amichne/kast/change/contract/admission/AddDeclarationChangePlan.kt
  - path: kotlin/engine/change/contract/src/main/kotlin/io/github/amichne/kast/change/contract/admission/ChangeIntent.kt
  - path: kotlin/adapters/intellij/change/build.gradle.kts
  - path: kotlin/engine/change/mutation/build.gradle.kts
  - path: kotlin/engine/change/mutation/src/main/kotlin/io/github/amichne/kast/change/apply/MutationAdmission.kt
  - path: kotlin/engine/change/mutation/src/main/kotlin/io/github/amichne/kast/change/apply/LiveMutationAuthority.kt
  - path: kotlin/engine/change/mutation/src/main/kotlin/io/github/amichne/kast/change/verify/LiveChangeReceiptStore.kt
  - path: kotlin/engine/change/plan/build.gradle.kts
  - path: kotlin/engine/change/plan/src/main/kotlin/io/github/amichne/kast/change/plan/PureAddDeclarationPlanningService.kt
  - path: kotlin/protocol/change/build.gradle.kts
  - path: kotlin/protocol/change/src/main/kotlin/io/github/amichne/kast/change/protocol/CanonicalChangePlanProtocol.kt
  - path: kotlin/protocol/change/src/test/kotlin/io/github/amichne/kast/change/protocol/CanonicalChangePlanProtocolTest.kt
  - path: kotlin/engine/change/recovery/build.gradle.kts
  - path: kotlin/engine/change/recovery/src/main/kotlin/io/github/amichne/kast/change/recovery/AddDeclarationRecoveryService.kt
  - path: kotlin/engine/change/verify/build.gradle.kts
  - path: kotlin/engine/change/verify/src/main/kotlin/io/github/amichne/kast/change/verify/VerifiedMutationService.kt
x-slopsentral-claims: |
  claim declaration-intent "`ChangeIntent.AddDeclaration` carries the editable target, declaration text and expected delta."
    in kotlin/engine/change/AGENTS.md#scope
    pins symbol kotlin/engine/change/contract/src/main/kotlin/io/github/amichne/kast/change/contract/admission/ChangeIntent.kt::ChangeIntent
---

# change

## Scope

Start in `contract` for a new mutation. Follow the same intent through planning, application and recovery before changing an adapter.

`ChangeIntent.AddDeclaration` carries the editable target, declaration text and expected delta.

## Purpose

Owns typed source mutation through explicit intent, planning, application, receipt, and recovery phases.

## Key Files

- [ChangeIntent.kt](contract/src/main/kotlin/io/github/amichne/kast/change/contract/admission/ChangeIntent.kt) - closed mutation intents.
- [AddDeclarationChangePlan.kt](contract/src/main/kotlin/io/github/amichne/kast/change/contract/admission/AddDeclarationChangePlan.kt) - an admitted declaration plan.
- [LiveAddDeclarationPlanCodec.kt](contract/src/main/kotlin/io/github/amichne/kast/change/contract/LiveAddDeclarationPlanCodec.kt) - versioned live plan encoding.
- [CanonicalChangePlanProtocol.kt](../../protocol/change/src/main/kotlin/io/github/amichne/kast/change/protocol/CanonicalChangePlanProtocol.kt) - canonical request admission and planning.
- [PureAddDeclarationPlanningService.kt](plan/src/main/kotlin/io/github/amichne/kast/change/plan/PureAddDeclarationPlanningService.kt) - pure declaration planning.
- [MutationAdmission.kt](mutation/src/main/kotlin/io/github/amichne/kast/change/apply/MutationAdmission.kt) - exact source, preimage, write set, and mutation admission.
- [LiveMutationAuthority.kt](mutation/src/main/kotlin/io/github/amichne/kast/change/apply/LiveMutationAuthority.kt) - current owner, permanent claim and durable preimage for one attempt.
- [LiveChangeReceiptStore.kt](mutation/src/main/kotlin/io/github/amichne/kast/change/verify/LiveChangeReceiptStore.kt) - issue a verified receipt or read historical evidence.
- [VerifiedMutationService.kt](verify/src/main/kotlin/io/github/amichne/kast/change/verify/VerifiedMutationService.kt) - plan and applied-state admission for published mutations.
- [AddDeclarationRecoveryService.kt](recovery/src/main/kotlin/io/github/amichne/kast/change/recovery/AddDeclarationRecoveryService.kt) - recovery preparation and effects.

## Subdirectories

- [contract/](contract/) - intents, proof, plans, codecs, and finite outcomes.
- [plan/](plan/) - pure planners and live orchestration.
- [protocol/change/](../../protocol/change/) - canonical planning admission and bounded previews.
- [mutation/](mutation/) - write authority, proof transitions, storage ports and receipt codecs shared by workflows and adapters.
- [apply/](apply/) - admitted mutation effects.
- [verify/](verify/) - replay and post-effect verification.
- [recovery/](recovery/) - durable recovery preparation and execution.
- [adapters/intellij/change/](../../adapters/intellij/change/) - document, write, and rollback adapters.

## Entry Points

- The Gradle projects are `:change:contract`, `:change:plan`, `:change:protocol`, `:change:mutation`, `:change:apply`, `:change:verify`, `:change:recovery`, and `:change:intellij`.
- [CanonicalChangePlanProtocolTest.kt](../../protocol/change/src/test/kotlin/io/github/amichne/kast/change/protocol/CanonicalChangePlanProtocolTest.kt) - canonical planning cases.

## Navigation Hints

- Trace live changes from the public tool into hosted composition, canonical planning, exact stored plans, admitted writes, and recovery.
- For a live write, follow `:change:mutation` into the [adapter bindings](../../adapters/AGENTS.md). The Host binds verification to a fresh read and checks the receipt returned by storage. Published-workspace verification has a separate path.
- Preserve the stored plan identity through application. Keep rejection, applied state, and recovered state distinct.
- Read the [root guide](../../../AGENTS.md) for engineering rules.
