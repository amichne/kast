---
type: Module Guide
title: "JVM coordinator"
description: "Owns the semantic coordinator, its installation-owned state, workspace preparation, and public tool admission."
resource: "repo://kotlin/apps/coordinator"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/apps/coordinator/build.gradle.kts
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/InstalledCoordinator.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/SemanticCoordinatorRetirement.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/ide/HostDocuments.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/ide/HostSocketClient.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/ide/IdeLaunchPlatform.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/ide/IdeLifecycleDeployment.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/ide/ManagedSemanticDeployment.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/query/PublicToolContract.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/runtime/DaemonUpgradeGate.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/runtime/WorkspaceDemand.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/runtime/WorkspacePreparations.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/storage/PrivateRecordFiles.kt
  - path: kotlin/apps/coordinator/src/main/resources/io/github/amichne/kast/coordinator/query/tools.schema.json
  - path: kotlin/apps/coordinator/src/test/kotlin/io/github/amichne/kast/coordinator/query/PublicToolCompletionPolicyTest.kt
  - path: kotlin/apps/coordinator/src/test/kotlin/io/github/amichne/kast/coordinator/query/PublicToolContractTest.kt
x-slopsentral-claims: |
  claim coordinator-retirement "`SemanticCoordinatorRetirement` names every outcome of retiring the installation's coordinator, including unproven ownership."
    in kotlin/apps/coordinator/AGENTS.md#scope
    pins symbol kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/SemanticCoordinatorRetirement.kt::SemanticCoordinatorRetirement
---

# JVM coordinator

## Scope

Start here for session coordination. Apply the [query rules](src/main/kotlin/io/github/amichne/kast/coordinator/query/AGENTS.md) to public syntax.

`SemanticCoordinatorRetirement` names every outcome of retiring the installation's coordinator, including unproven ownership.

## Purpose

Owns the semantic coordinator, its installation-owned state, workspace preparation, and public tool admission. The coordinator keeps its readiness record, launch job and log in `state/coordinator/` beneath the installation; no Codex home or executable selects it.

## Key Files

- [SemanticServiceLaunch.kt](src/main/kotlin/io/github/amichne/kast/coordinator/SemanticServiceLaunch.kt) - the coordinator's launch command and supervisor job.
- [SemanticCoordinatorRetirement.kt](src/main/kotlin/io/github/amichne/kast/coordinator/SemanticCoordinatorRetirement.kt) - fenced retirement, including the legacy Codex-home-keyed directory.
- [InstalledCoordinator.kt](src/main/kotlin/io/github/amichne/kast/coordinator/InstalledCoordinator.kt) - installed coordinator composition.
- [WorkspacePreparations.kt](src/main/kotlin/io/github/amichne/kast/coordinator/runtime/WorkspacePreparations.kt) - coalesced IDEA preparation and retained outcomes.
- [DaemonUpgradeGate.kt](src/main/kotlin/io/github/amichne/kast/coordinator/runtime/DaemonUpgradeGate.kt) - session and management admission during upgrades.
- [HostDocuments.kt](src/main/kotlin/io/github/amichne/kast/coordinator/ide/HostDocuments.kt) - endpoint identity and process ownership admission.
- [PublicToolContract.kt](src/main/kotlin/io/github/amichne/kast/coordinator/query/PublicToolContract.kt) - public syntax admission and schema identity.
- [tools.schema.json](src/main/resources/io/github/amichne/kast/coordinator/query/tools.schema.json) - the authored public schema and examples.
- [PrivateRecordFiles.kt](src/main/kotlin/io/github/amichne/kast/coordinator/storage/PrivateRecordFiles.kt) - private durable records, locks, and atomic writes.

## Subdirectories

- [src/main/kotlin/io/github/amichne/kast/coordinator/core/](src/main/kotlin/io/github/amichne/kast/coordinator/core/) - the canonical workspace directory.
- [Public query admission](src/main/kotlin/io/github/amichne/kast/coordinator/query/AGENTS.md) - public admission and canonical mappings with authored rules.
- [src/main/kotlin/io/github/amichne/kast/coordinator/ide/](src/main/kotlin/io/github/amichne/kast/coordinator/ide/) - Host endpoints and live compatibility.
- [src/main/kotlin/io/github/amichne/kast/coordinator/protocol/](src/main/kotlin/io/github/amichne/kast/coordinator/protocol/) - thread binding identities.
- [src/main/kotlin/io/github/amichne/kast/coordinator/runtime/](src/main/kotlin/io/github/amichne/kast/coordinator/runtime/) - registration, preparation, session, and invocation control.
- [src/main/kotlin/io/github/amichne/kast/coordinator/provider/](src/main/kotlin/io/github/amichne/kast/coordinator/provider/) - admission of the coordinator executable.

## Entry Points

- Gradle project: `:coordinator`.
- Run `mise run gradle :coordinator:verifyPublicQueryGeneration` after public schema or generator changes.
- Private service entry points live in `cli`. The public CLI and tool RPC share `KastDirectToolSession` there.
- After an admission change, run `mise run gradle verifyJsonContracts verifyKastArchitecture` and the focused `PublicToolContractTest` and `PublicToolSchemaTest`. Schema parity proves no compiler behavior.
- [PublicToolContractTest.kt](src/test/kotlin/io/github/amichne/kast/coordinator/query/PublicToolContractTest.kt) - public admission cases.
- [PublicToolCompletionPolicyTest.kt](src/test/kotlin/io/github/amichne/kast/coordinator/query/PublicToolCompletionPolicyTest.kt) - strict completion policy cases.

## Navigation Hints

- For public syntax, read the nested query guide, authored schema, and canonical mappings.
- One preparation serves each canonical root, and concurrent callers share it. It runs in the service scope, so it continues when a caller disconnects. Observation never starts or repeats an effect.
- `WorkspacePreparations` holds 256 records. Only a terminal record that a newer one replaced can go. Otherwise a new root gets `CAPACITY_EXCEEDED`.
- `WorkspaceDemand` retries only what the Host rejected before an answer: a read once after a move, and a model reader after an import. Never retry a mutation or a lost transport reply.
- Hold `DaemonUpgradeGate.transition` across the admission of work and the registration of its asynchronous part. Otherwise new work can start behind a sealed upgrade.
- macOS runs the coordinator as a `launchd` job in the `gui` domain of the user. Linux uses `systemd-run` with the user manager, or a detached process without one, as in most containers.
- `kast-service` accepts only `retire-semantic` and `disable`. With `KAST_MANAGED_HEADLESS_STATE`, `disable` stops the managed Host; otherwise it stops the coordinator. Each other argument exits with 64.
- For preparation failures, trace the exact root through `WorkspacePreparations` into the Host client.
- For managed headless selection, read `IdeLifecycleDeployment` and `ManagedSemanticDeployment`.
- Keep deployment admission on workspace preparation and exact-reference reads. Reject an invalid managed selection without desktop fallback.
- `IdeLaunchPlatform.startManaged` starts only the admitted private installation.
- Coordinator readiness alone does not establish workspace enrollment or semantic availability.
- An admitted `RUNNER_CONTROLLED` query has no semantic deadline. Queue admission and output limits keep their existing grants.
- `HostSocketClient` bounds connection and request writes. For an admitted `RUNNER_CONTROLLED` query, it waits for the semantic response until caller cancellation.
- Read the [root guide](../../../AGENTS.md) for engineering rules.
