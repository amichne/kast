---
type: Module Guide
title: "Kast evidence"
description: "Stores workspace-bound mutation plans, receipts, and recovery records."
resource: "repo://evidence"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/engine/evidence/contract/build.gradle.kts
  - path: kotlin/engine/evidence/contract/src/main/kotlin/io/github/amichne/kast/evidence/contract/HostedWorkspaceStateLocation.kt
  - path: kotlin/engine/evidence/contract/src/main/kotlin/io/github/amichne/kast/evidence/contract/MutationRecoveryRecord.kt
  - path: kotlin/adapters/sqlite/evidence/build.gradle.kts
  - path: kotlin/adapters/sqlite/evidence/src/main/kotlin/io/github/amichne/kast/evidence/sqlite/SqliteHostedChangeStores.kt
  - path: kotlin/adapters/sqlite/evidence/src/main/kotlin/io/github/amichne/kast/evidence/sqlite/SqliteLiveChangePlanStore.kt
  - path: kotlin/adapters/sqlite/evidence/src/main/kotlin/io/github/amichne/kast/evidence/sqlite/SqliteMutationRecoveryJournal.kt
  - path: kotlin/adapters/sqlite/evidence/src/test/kotlin/io/github/amichne/kast/evidence/sqlite/SqliteHostedChangeStoresTest.kt
x-slopsentral-claims: |
  claim recovery-stages "`MutationRecoveryStage` distinguishes durable pre-write evidence, durable applied writes, rollback and required recovery."
    in kotlin/engine/evidence/AGENTS.md#scope
    pins symbol kotlin/engine/evidence/contract/src/main/kotlin/io/github/amichne/kast/evidence/contract/MutationRecoveryRecord.kt::MutationRecoveryStage
---

# evidence

## Scope

Change durable state here and mutation decisions in [change](../change/AGENTS.md). Exercise recovery after reopening the store.

`MutationRecoveryStage` distinguishes durable pre-write evidence, durable applied writes, rollback and required recovery.

## Purpose

Stores workspace-bound mutation plans, receipts, and recovery records.

## Key Files

- [HostedWorkspaceStateLocation.kt](contract/src/main/kotlin/io/github/amichne/kast/evidence/contract/HostedWorkspaceStateLocation.kt) - workspace-bound storage admission.
- [MutationRecoveryRecord.kt](contract/src/main/kotlin/io/github/amichne/kast/evidence/contract/MutationRecoveryRecord.kt) - durable recovery evidence.
- [SqliteHostedChangeStores.kt](../../adapters/sqlite/evidence/src/main/kotlin/io/github/amichne/kast/evidence/sqlite/SqliteHostedChangeStores.kt) - one admitted database shared by mutation stores.
- [SqliteLiveChangePlanStore.kt](../../adapters/sqlite/evidence/src/main/kotlin/io/github/amichne/kast/evidence/sqlite/SqliteLiveChangePlanStore.kt) - live plan storage and codec versions.
- [SqliteMutationRecoveryJournal.kt](../../adapters/sqlite/evidence/src/main/kotlin/io/github/amichne/kast/evidence/sqlite/SqliteMutationRecoveryJournal.kt) - mutation recovery records.

## Subdirectories

- [contract/](contract/) - storage-neutral recovery and workspace publication contracts.
- [adapters/sqlite/evidence/](../../adapters/sqlite/evidence/) - live mutation persistence and database admission.

## Entry Points

- Gradle projects: `:evidence:contract` and `:evidence:sqlite`.
- [SqliteHostedChangeStoresTest.kt](../../adapters/sqlite/evidence/src/test/kotlin/io/github/amichne/kast/evidence/sqlite/SqliteHostedChangeStoresTest.kt) - restart, schema, and path rejection cases.

## Navigation Hints

- Establish workspace identity and storage admission before examining SQL rows.
- Keep incompatible databases intact on rejection. Do not replace unknown storage with a fresh success state.
- Trace live mutation storage through `kotlin/host/intellij` and the change phase owners.
- Read the [root guide](../../../AGENTS.md) for engineering rules.
