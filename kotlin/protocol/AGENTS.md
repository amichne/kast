---
type: Module Guide
title: "Kast protocol"
description: "Defines canonical operations, public tool identities, compatibility evidence, and serialized wire documents."
resource: "repo://protocol"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/protocol/contract/build.gradle.kts
  - path: kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/CanonicalOperation.kt
  - path: kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/CanonicalQueryOperationModels.kt
  - path: kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/HostedContract.kt
  - path: kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/HostedEndpointFailure.kt
  - path: kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt
  - path: kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryFromDocument.kt
  - path: kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryResultDocuments.kt
  - path: kotlin/protocol/contract/src/test/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionContractTest.kt
  - path: kotlin/protocol/registry/build.gradle.kts
  - path: kotlin/protocol/registry/src/main/kotlin/io/github/amichne/kast/protocol/registry/CanonicalOperationDefinitions.kt
  - path: kotlin/protocol/registry/src/main/kotlin/io/github/amichne/kast/protocol/registry/PublicToolIdentity.kt
  - path: kotlin/protocol/wire/build.gradle.kts
  - path: kotlin/protocol/wire/src/main/kotlin/io/github/amichne/kast/protocol/wire/OperationWireTable.kt
  - path: kotlin/protocol/wire/src/main/kotlin/io/github/amichne/kast/protocol/wire/presentation/CanonicalQueryCliDocuments.kt
  - path: kotlin/protocol/wire/src/main/kotlin/io/github/amichne/kast/protocol/wire/presentation/ReadOutcomeClassificationFacts.kt
x-slopsentral-claims: |
  claim change-operations "`CanonicalOperation` distinguishes `change.run`, `change.plan`, `change.apply`, `change.recover`, `change.restore` and `change.cleanup`."
    in kotlin/protocol/AGENTS.md#scope
    pins symbol kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/CanonicalOperation.kt::CanonicalOperation

  claim completion-effect-sets "`QueryProofModelDocument` requires a nonempty declared effect set list exactly when its `id` is `COMPILER_RESOLVED_DECLARED_EFFECTS_V1`."
    in kotlin/protocol/AGENTS.md#scope
    pins symbol kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt::QueryProofModelDocument
---

# protocol

## Scope

Change permanent operation identities in the contract before updating registry bindings or wire formats.

`CanonicalOperation` distinguishes `change.run`, `change.plan`, `change.apply`, `change.recover`, `change.restore` and `change.cleanup`.

`QueryProofModelDocument` requires a nonempty declared effect set list exactly when its `id` is `COMPILER_RESOLVED_DECLARED_EFFECTS_V1`.

## Purpose

Defines canonical operations, public tool identities, compatibility evidence, and serialized wire documents.

## Key Files

- [HostedEndpointFailure.kt](contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/HostedEndpointFailure.kt) - authoritative hosted transport failures shared by the producer and process adapters.
- [ReadOutcomeClassificationFacts.kt](wire/src/main/kotlin/io/github/amichne/kast/protocol/wire/presentation/ReadOutcomeClassificationFacts.kt) - typed facts from schema-admitted query and source-read outcomes.
- [CanonicalOperation.kt](contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/CanonicalOperation.kt) - the canonical operation domain.
- [CanonicalQueryOperationModels.kt](contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/CanonicalQueryOperationModels.kt) - query requests and outputs.
- [QueryFromDocument.kt](contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryFromDocument.kt) - the sources of a query.
- [QueryCompletionDocument.kt](contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt) - the `proof_model` of an admitted question, the compiler-static model, and finite completion failures.
- [QueryResultDocuments.kt](contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryResultDocuments.kt) - query rows, omissions, and item failures.
- [HostedContract.kt](contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/HostedContract.kt) - hosted contract identities and compatibility policy.
- [CanonicalOperationDefinitions.kt](registry/src/main/kotlin/io/github/amichne/kast/protocol/registry/CanonicalOperationDefinitions.kt) - the authoritative operation catalog and grants.
- [PublicToolIdentity.kt](registry/src/main/kotlin/io/github/amichne/kast/protocol/registry/PublicToolIdentity.kt) - the closed public tool names, generated from the public tool schema.
- [OperationWireTable.kt](wire/src/main/kotlin/io/github/amichne/kast/protocol/wire/OperationWireTable.kt) - operation-to-wire mappings.
- [CanonicalQueryCliDocuments.kt](wire/src/main/kotlin/io/github/amichne/kast/protocol/wire/presentation/CanonicalQueryCliDocuments.kt) - serializers for CLI query envelopes.

## Subdirectories

- [contract/](contract/) - operation types, serialized documents, and schema assets.
- [registry/](registry/) - operation definitions, tool projections, and budgets.
- [wire/](wire/) - serializers, schema generation, and canonical mappings.

## Entry Points

- Gradle projects: `:protocol:contract`, `:protocol:registry`, and `:protocol:wire`.
- [QueryCompletionContractTest.kt](contract/src/test/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionContractTest.kt) - encoded completion fields and rejection cases.

## Navigation Hints

- Use `HostedEndpointFailure` from `kotlin/protocol/contract` for hosted transport failures.
- Wire projections preserve classification facts. The CLI owns public shell exit decisions.
- For an operation, read its contract, registry definition, and wire mapping in that order.
- For public query syntax, read the authored schema through the coordinator query guide.
- Keep complete coverage distinct from semantic completion and from output presentation.
- Admit hosted compatibility through exact contract equality and platform admission. Component versions record provenance.
- Read the [root guide](../../AGENTS.md) for engineering rules.
