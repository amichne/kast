---
type: Module Guide
title: "Kast runtime"
description: "Composes semantic services inside IntelliJ IDEA and owns hosted transport, query publication, diagnostics, and source changes."
resource: "repo://runtime"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/host/intellij/build.gradle.kts
  - path: kotlin/host/intellij/src/headless/resources/META-INF/plugin.xml
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedCanonicalQuery.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedChangeResources.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEndpointService.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEpochStore.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryContinuations.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryPublicationSession.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedSemanticServices.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedSourceStateStore.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedTransportObservation.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/HostedApplicationAdmission.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/HostedApplicationSettlement.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/IdeLifecycleApplication.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/ManagedHeadlessHost.kt
  - path: kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/ManagedHeadlessProjectStore.kt
  - path: kotlin/host/intellij/src/main/resources/META-INF/plugin.xml
  - path: kotlin/host/intellij/src/test/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryPublicationProjectionTest.kt
  - path: kotlin/host/intellij/src/test/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryRetainedPresentationTest.kt
x-slopsentral-claims: |
  claim epoch-replacement "For the same owner, `HostedEpochStore` reuses the current value for identical authority and retires it with `BASIS_MOVED` when the authority changes."
    in kotlin/host/AGENTS.md#scope
    pins symbol kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEpochStore.kt::HostedEpochStore
---

# IntelliJ Host

## Scope

Check the live owner before reusing hosted state. Trace read admission back to [workspace](../engine/workspace/AGENTS.md).

For the same owner, `HostedEpochStore` reuses the current value for identical authority and retires it with `BASIS_MOVED` when the authority changes.

## Purpose

Composes semantic services inside IntelliJ IDEA and owns hosted transport, query publication, diagnostics, and source changes.

## Key Files

- [HostedEndpointService.kt](intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEndpointService.kt) - project endpoint ownership.
- [plugin.xml](intellij/src/main/resources/META-INF/plugin.xml) - IntelliJ service registration.
- [HostedSemanticServices.kt](intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedSemanticServices.kt) - native semantic service composition.
- [HostedCanonicalQuery.kt](intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedCanonicalQuery.kt) - canonical query dispatch and output fitting.
- [HostedEpochStore.kt](intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEpochStore.kt) - read epoch ownership and retirement.
- [HostedQueryPublicationSession.kt](intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryPublicationSession.kt) - allocation, encoded output, commit, and cancellation release.
- [HostedQueryContinuations.kt](intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryContinuations.kt) - project-owned bounded retained query state.
- [HostedSourceStateStore.kt](intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedSourceStateStore.kt) - source output and replay under one quota.
- [HostedChangeResources.kt](intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedChangeResources.kt) - shared durable mutation stores.
- [HostedTransportObservation.kt](intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedTransportObservation.kt) - bounded connection stages and read correlation.

## Subdirectories

- [intellij/](intellij/) - the single active runtime module, native fixtures, and plugin resources.
- [Workspace refresh](intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/workspace/) - explicit asynchronous workspace refresh.
- [Index shards](spikes/index-shards/AGENTS.md) - a [spike](../../guidance/spikes.md) that no product code uses.
- [Project lifecycle](intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/) - IDE project lifecycle coordination.

## Entry Points

- Gradle project: `:runtime:hosted`.
- Run `mise run gradle :runtime:hosted:headlessBootstrapPlugin` to package the bundled descriptor archive. This archive supplies no Host classes.
- Read the [native fixture rules](#native-fixtures) before native qualification.
- Read the [read limits and receipts](../../guidance/host-reads.md) before you change a deadline or a log record.
- Hosted declared-effect fixtures consume the relation-owned `compileDeclaredEffectFixture` archive. Each case keeps its own archive copy and project state.
- `check` and `scopedCheck` run `dependencyFixtureTest` for archive isolation and the `nativeFixtureShard<N>` tasks. Use `nativeFixtureTest` to select a class with `--tests`.
- Check [semantic coverage selection](../../guidance/testing.md?x-slopsentral-claim=fixture-selection#rules) separately before reporting compiler evidence.
- [HostedQueryPublicationProjectionTest.kt](intellij/src/test/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryPublicationProjectionTest.kt) - publication and projection cases.
- [HostedQueryRetainedPresentationTest.kt](intellij/src/test/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryRetainedPresentationTest.kt) - retained output cases.

## Native fixtures

Run `mise run gradle :runtime:hosted:nativeFixtureTest --tests '*NativePeerDisconnectTest'`. The [adapter fixture rules](../adapters/AGENTS.md#native-fixtures) for the distribution, the controls and the clock apply here.

- Extend `NativeSmartModeFixtureTest` for a wait, a write action or a peer case. It fails the test for each logged platform error, which the stock framework can report only as output. It also requires the real `DumbServiceImpl` of the pinned build.
- Hold a real write action with `withNativeWriteHeld` to block read admission. Release it in the case, join the writer, then prove that a fresh wait succeeds.
- Keep the excludes of the serialization core and Ktor JARs in the fixture classpath, as in the production one. The SDK copies replace the serialization runtime of the project otherwise.
- A dumb-mode task in these cases does no indexing. The wait cases prove neither query drainage, latency nor an installed plugin.
- Join `kast_transport_read` to a read by `connectionId` and `readId`. Each retry before semantic work has a new `readId` on the same connection.

## Navigation Hints

- `KastHeadlessStarter` admits production headless mode with private state and bundled JBR. It uses the existing Host plugin.
- The bundled bootstrap supplies descriptor entries. Its classes stay in `runtime:hosted`.
- `ManagedHeadlessProjectStore` keeps IDEA metadata under private state and preserves the repository identity. Keep project trust necessary.
- Reject test mode and a forced core classloader before the headless application endpoint starts.

- The application service captures its build identity, profile, and process incarnation at startup. Managed headless admission rejects a Host with `idea.auto.reload.plugins` enabled.
- Its existing endpoint descriptor publishes those facts without a project or Gradle import.
- Build identity, compatibility, and Host lifetime remain separate facts. Replaced plugin files do not change the loaded identity.
- `SettleHost` fences new semantic calls and preparation requests before it examines native work and durable mutation records.
- An idle client does not establish completed Host work. Unresolved mutation records keep the Host fenced.
- An idle stop that does not end the Host opens admission again, also over unresolved mutation records. Change recovery needs open admission.
- `StopHost` acknowledges a normal IDEA exit request. The installer must separately prove that the exact process incarnation exited.
- The synchronous unload veto uses admitted settlement evidence and does no SQLite work on the Event Dispatch Thread.
- The installer needs fresh Host identity after reload. Directory exchange alone does not establish Host activation.

- Trace requests from the endpoint into canonical dispatch and the domain protocol owner.
- For read admission, cancellation, and freshness, continue into `kotlin/adapters/intellij/workspace-read`.
- For callback reuse, examine the callback fact store in `kotlin/engine/relation/service` and relation readmission. The runtime owns their project lifetime.
- IDEA owns project import and indexing.
- Read the [root guide](../../AGENTS.md) for engineering rules.
