---
type: Module Guide
title: "Kast runtime"
description: "Composes semantic services inside IntelliJ IDEA and owns hosted transport, query publication, diagnostics, and source changes."
resource: "repo://runtime"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: runtime/hosted/build.gradle.kts
  - path: runtime/hosted/src/headless/resources/META-INF/plugin.xml
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedCanonicalQuery.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedChangeResources.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEndpointService.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEpochStore.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryContinuations.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryPublicationSession.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedSemanticServices.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedSourceStateStore.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedTransportObservation.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/HostedApplicationAdmission.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/HostedApplicationSettlement.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/IdeLifecycleApplication.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/ManagedHeadlessHost.kt
  - path: runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/ManagedHeadlessProjectStore.kt
  - path: runtime/hosted/src/main/resources/META-INF/plugin.xml
  - path: runtime/hosted/src/test/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryPublicationProjectionTest.kt
  - path: runtime/hosted/src/test/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryRetainedPresentationTest.kt
x-slopsentral-claims: |
  claim epoch-replacement "For the same owner, `HostedEpochStore` reuses the current value for identical authority and retires it with `BASIS_MOVED` when the authority changes."
    in runtime/AGENTS.md#scope
    pins symbol runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEpochStore.kt::HostedEpochStore
---

# runtime

## Scope

Check the live owner before reusing hosted state. Trace read admission back to [workspace](../kotlin/engine/workspace/AGENTS.md).

For the same owner, `HostedEpochStore` reuses the current value for identical authority and retires it with `BASIS_MOVED` when the authority changes.

## Purpose

Composes semantic services inside IntelliJ IDEA and owns hosted transport, query publication, diagnostics, and source changes.

## Key Files

- [HostedEndpointService.kt](hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEndpointService.kt) - project endpoint ownership.
- [plugin.xml](hosted/src/main/resources/META-INF/plugin.xml) - IntelliJ service registration.
- [HostedSemanticServices.kt](hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedSemanticServices.kt) - native semantic service composition.
- [HostedCanonicalQuery.kt](hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedCanonicalQuery.kt) - canonical query dispatch and output fitting.
- [HostedEpochStore.kt](hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEpochStore.kt) - read epoch ownership and retirement.
- [HostedQueryPublicationSession.kt](hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryPublicationSession.kt) - allocation, encoded output, commit, and cancellation release.
- [HostedQueryContinuations.kt](hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryContinuations.kt) - project-owned bounded retained query state.
- [HostedSourceStateStore.kt](hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedSourceStateStore.kt) - source output and replay under one quota.
- [HostedChangeResources.kt](hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedChangeResources.kt) - shared durable mutation stores.
- [HostedTransportObservation.kt](hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedTransportObservation.kt) - bounded connection stages and read correlation.

## Subdirectories

- [hosted/](hosted/) - the single active runtime module, native fixtures, and plugin resources.
- [hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/workspace/](hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/workspace/) - explicit asynchronous workspace refresh.
- [hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/](hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/) - IDE project lifecycle coordination.

## Entry Points

- Gradle project: `:runtime:hosted`.
- Run `mise exec -- ./gradlew :runtime:hosted:headlessBootstrapPlugin` to package the bundled descriptor archive. This archive supplies no Host classes.
- Read `hosted/NATIVE_FIXTURES.md` before native qualification.
- Hosted declared-effect fixtures consume the relation-owned `compileDeclaredEffectFixture` archive. Each case keeps its own archive copy and project state.
- `check` and `scopedCheck` include `dependencyFixtureTest` for archive isolation and `nativeFixtureTest`.
- Check [semantic coverage selection](../AGENTS.md?x-slopsentral-claim=fixture-selection#testing) separately before reporting compiler evidence.
- [HostedQueryPublicationProjectionTest.kt](hosted/src/test/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryPublicationProjectionTest.kt) - publication and projection cases.
- [HostedQueryRetainedPresentationTest.kt](hosted/src/test/kotlin/io/github/amichne/kast/runtime/hosted/HostedQueryRetainedPresentationTest.kt) - retained output cases.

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
- `StopHost` acknowledges a normal IDEA exit request. The installer must separately prove that the exact process incarnation exited.
- The synchronous unload veto uses admitted settlement evidence and does no SQLite work on the Event Dispatch Thread.
- The installer needs fresh Host identity after reload. Directory exchange alone does not establish Host activation.
- Read the [candidate evidence guide](../docs/reviews/managed-installation-cli.md) for current qualification limits.

- Trace requests from the endpoint into canonical dispatch and the domain protocol owner.
- For read admission, cancellation, and freshness, continue into `kotlin/adapters/intellij/workspace-read`.
- For callback reuse, examine the callback fact store in `kotlin/engine/relation/service` and relation readmission. The runtime owns their project lifetime.
- IDEA owns project import and indexing. The isolated sidecar runtime is retired.
- Read the [root guide](../AGENTS.md) for engineering rules.
