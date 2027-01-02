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
  - path: kotlin/engine/change/contract/src/main/kotlin/io/github/amichne/kast/change/contract/admission/AddDeclarationPlannedEdit.kt
  - path: kotlin/engine/change/contract/src/main/kotlin/io/github/amichne/kast/change/contract/admission/SourceTextMutation.kt
  - path: kotlin/adapters/intellij/change/build.gradle.kts
  - path: kotlin/engine/change/mutation/build.gradle.kts
  - path: kotlin/engine/change/mutation/src/main/kotlin/io/github/amichne/kast/change/apply/MutationAdmissionFailure.kt
  - path: kotlin/engine/change/mutation/src/main/kotlin/io/github/amichne/kast/change/apply/LiveMutationAuthority.kt
  - path: kotlin/engine/change/mutation/src/main/kotlin/io/github/amichne/kast/change/verify/LiveChangeReceiptStore.kt
  - path: kotlin/engine/change/plan/build.gradle.kts
  - path: kotlin/engine/change/plan/src/main/kotlin/io/github/amichne/kast/change/plan/PureAddDeclarationPlanningService.kt
  - path: kotlin/protocol/change/build.gradle.kts
  - path: kotlin/protocol/change/src/main/kotlin/io/github/amichne/kast/change/protocol/CanonicalChangePlanProtocol.kt
  - path: kotlin/engine/change/recovery/build.gradle.kts
  - path: kotlin/engine/change/recovery/src/main/kotlin/io/github/amichne/kast/change/recovery/AddDeclarationRecoveryService.kt
  - path: kotlin/engine/change/verify/build.gradle.kts
  - path: kotlin/engine/change/verify/src/main/kotlin/io/github/amichne/kast/change/verify/LiveAddDeclarationVerification.kt
x-slopsentral-claims: |
  claim source-mutations "`SourceTextMutation` closes the source changes that a plan can write: an insertion after a declaration, an insertion into a class body, or a body replacement."
    in kotlin/engine/change/AGENTS.md#scope
    pins symbol kotlin/engine/change/contract/src/main/kotlin/io/github/amichne/kast/change/contract/admission/SourceTextMutation.kt::SourceTextMutation
---

# change

## Scope

Start in `contract` for a new mutation. Follow the same intent through planning, application and recovery before changing an adapter.

`SourceTextMutation` closes the source changes that a plan can write: an insertion after a declaration, an insertion into a class body, or a body replacement.

## Purpose

Owns typed source mutation through explicit intent, planning, application, receipt, and recovery phases.

## Key Files

- [SourceTextMutation.kt](contract/src/main/kotlin/io/github/amichne/kast/change/contract/admission/SourceTextMutation.kt) - closed source mutations and the write set of a plan.
- [AddDeclarationPlannedEdit.kt](contract/src/main/kotlin/io/github/amichne/kast/change/contract/admission/AddDeclarationPlannedEdit.kt) - the closed planned edits of a declaration.
- [LiveAddDeclarationPlanCodec.kt](contract/src/main/kotlin/io/github/amichne/kast/change/contract/LiveAddDeclarationPlanCodec.kt) - versioned live plan encoding.
- [CanonicalChangePlanProtocol.kt](../../protocol/change/src/main/kotlin/io/github/amichne/kast/change/protocol/CanonicalChangePlanProtocol.kt) - canonical request admission and planning.
- [PureAddDeclarationPlanningService.kt](plan/src/main/kotlin/io/github/amichne/kast/change/plan/PureAddDeclarationPlanningService.kt) - pure declaration planning.
- [MutationAdmissionFailure.kt](mutation/src/main/kotlin/io/github/amichne/kast/change/apply/MutationAdmissionFailure.kt) - the closed reasons that refuse a source mutation.
- [LiveMutationAuthority.kt](mutation/src/main/kotlin/io/github/amichne/kast/change/apply/LiveMutationAuthority.kt) - current owner, permanent claim and durable preimage for one attempt.
- [LiveChangeReceiptStore.kt](mutation/src/main/kotlin/io/github/amichne/kast/change/verify/LiveChangeReceiptStore.kt) - issue a verified receipt or read historical evidence.
- [LiveAddDeclarationVerification.kt](verify/src/main/kotlin/io/github/amichne/kast/change/verify/LiveAddDeclarationVerification.kt) - replay admission and post-effect proof for an applied declaration.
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

## Navigation Hints

- Trace live changes from the public tool into hosted composition, canonical planning, exact stored plans, admitted writes, and recovery.
- For a live write, follow `:change:mutation` into the [adapter bindings](../../adapters/AGENTS.md). The Host binds verification to a fresh read and checks the receipt returned by storage.
- `change.restore` decides from the bytes of the file. The recorded stage can be old, because a process can stop between a write and its record.
- A call replacement plan needs the complete reference list, with generated source, before it divides any call. It writes nothing.
- `change.cleanup` starts only without an unfinished edit, and it checks the inspected workspace again before it writes.
- Preserve the stored plan identity through application. Keep rejection, applied state, and recovered state distinct.
- Read the [root guide](../../../AGENTS.md) for engineering rules.
