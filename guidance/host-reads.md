---
type: Engineering Guide
title: "Kast Host read limits and receipts"
description: "Read before changing a read limit, a deadline or a Host log record, and to find which limit stopped a read."
resource: "repo://guidance/host-reads.md"
tags: [kast, guidance, host]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: kotlin/adapters/headless/launch/src/main/kotlin/io/github/amichne/kast/distribution/managed/ManagedHeadlessLaunch.kt
  - path: kotlin/adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/ProjectReadEpochDiagnostics.kt
  - path: kotlin/adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadDeadline.kt
  - path: kotlin/adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReadDiagnosticEncoding.kt
  - path: kotlin/adapters/intellij/workspace-read/src/main/kotlin/io/github/amichne/kast/workspace/intellij/read/hosted/HostedReaderHold.kt
  - path: kotlin/apps/control/build.gradle.kts
  - path: kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/WorkspaceAdmissionFailure.kt
  - path: kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/ReadLimits.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedReferenceStore.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedSemanticBudgets.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/LoggingHostedEndpointObserver.kt
---

# Host reads

Read this guide before you change a read limit, a deadline or a log record of the Host. [Query execution](queries.md) owns completion and exit statuses.

## Limits

[`ReadLimits.kt`](../kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/ReadLimits.kt) owns each limit, its default, its range and the pairs that must agree. These defaults decide most stops:

| Name after `KAST_READ_` | Default | Stops |
| --- | ---: | --- |
| `SEMANTIC_MILLIS`, `SEMANTIC_WORK` | 15,000 ms, 2,000,000 | The semantic part of a bounded read |
| `HOST_QUERY_MILLIS` | 30,000 ms | A bounded read, with admission and model capture |
| `HOST_CONNECTION_MILLIS`, `CLIENT_EXCHANGE_MILLIS` | 31,000 ms, 32,000 ms | The connection and the client exchange |
| `SEMANTIC_RESULTS`, `SEMANTIC_RETURNED_BYTES` | 128, 49,152 bytes | One output page |
| `DISCOVERY_FILES`, `DISCOVERY_NAMES`, `DISCOVERY_CANDIDATES` | 100,000, 10,000, 10,000 | Declaration discovery |
| `RELATION_CANDIDATES` | 10,000 | One relation read |
| `TRAVERSAL_DEPTH`, `TRAVERSAL_FRONTIER` | 16, 128 | A walk in a bounded read |
| `DIAGNOSTIC_SCOPE_FILES`, `_WORK`, `_MILLIS` | 256, 20,000, 2,000 ms | The scope of a diagnostic check |
| `QUERY_CONTINUATION_ENTRIES`, `_BYTES`, `_TTL_MILLIS` | 64, 128 MiB, 600,000 ms | Retained query state, and the callback fact store |
| `HOST_REFERENCE_ENTRIES`, `HOST_REFERENCE_BYTES` | 16,384, 32 MiB | Compact reference handles |
| `HOST_READERS`, `HOST_CONNECTIONS` | 2, 16 | Concurrent reads and connections |
| `EXECUTION_MAX_*`, transport and process bytes | 2,147,483,646 | A requested grant or a frame |

- A public `RUN` has no implicit time, work, depth or frontier limit. An explicit `max_elapsed_ms` includes model capture. `READ_SOURCE` and diagnostic checks are bounded.
- `EXECUTION_MAX_*` caps a grant. It never sets a default.
- A bounded read keeps the smaller of 250 ms and one eighth of `HOST_QUERY_MILLIS` for completion. A retry consumes the same deadline.
- A full reference table returns a valid inline token. It never evicts a handle of the current epoch.

A managed Host starts with a cleared environment. [`ManagedHeadlessLaunch.kt`](../kotlin/adapters/headless/launch/src/main/kotlin/io/github/amichne/kast/distribution/managed/ManagedHeadlessLaunch.kt) passes each changed limit as a JVM property, such as `-Dkast.read.semantic.millis=20000`, so a new source of limits must go through it.
A running Host keeps its limits. A request with other limits gives `CONFIGURATION_CONFLICT`; run `kast stop --workspace .` first.
A JVM property wins over the environment, and Kast also validates the shadowed value. An invalid value rejects the configuration without a fallback. The rejection never repeats the raw value.
After you change a limit, run `mise run gradle :cli:generateConfigurationCatalogue`.

## Read the evidence

The Host writes these records to `idea.log`. Join read records by `readId` and epoch records by `host`. Closeness in time proves nothing.

| Record | Content |
| --- | --- |
| `kast_semantic_read` | The receipt: one for each admitted read after it ends, also when it is rejected |
| `kast_semantic_phase`, `kast_native_call`, `kast_read_action` | Progress inside a read that has not ended |
| `kast_reader_hold` | A read that holds its reader for 10 seconds, then again each time the hold doubles |
| `kast_discovery_page` | Measurements of one discovery page, at most 16 for each read |
| `kast_transport_read` | The `connectionId` and `readId` pair |
| `kast_hosted`, `kast_transport` | Endpoint stages and failures, also before a read exists |
| `kast_project_read_epoch` | Why the project moved: a `MOVED` outcome names the changed signals |

- The receipt holds the effective limits with their sources, stage durations, `semanticBudget`, counters, native calls, gauges and `terminations`. [Host work](../experiments/host-work/) prices its counts.
- `terminations` names the exact cause. `NAME_CAP` and `CANDIDATE_CAP` both appear to the caller as `WORK_LIMIT_REACHED`.
- An `outcome` of `completed` means that execution returned. It does not state that the answer is complete.
- For `READER_WAIT_EXPIRED`, take the `readId` from `detail.holders` and find its `kast_reader_hold` record.
- `EPOCH_READ_PREEMPTIONS` counts interrupted freshness checks. An interrupted check is no moved epoch. After a real move, run the original query again.
- `CALLBACK_PROOF_*` bytes are the accounted size of detached evidence. They measure neither the heap nor the response.
- Keep paths, source text, exception messages and reference text out of each record.
- A measurement that is absent from compact output is unknown. Never read it as zero work.
