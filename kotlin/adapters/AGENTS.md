---
type: Engineering Guide
title: "IntelliJ, Gradle, SQLite and headless launch adapters"
description: "Connect each implementation to its domain guide, authority and verification task."
resource: "repo://kotlin/adapters"
tags: [kast, kotlin, intellij, gradle, sqlite]
timestamp: "2026-12-12T19:03:40Z"
source_revision: 940f712b55edcda584883cb22680c0ef3efd1e7f
code_sources:
  - path: gradle/projects.tsv
  - path: kotlin/adapters/headless/launch/build.gradle.kts
  - path: kotlin/adapters/intellij/change/build.gradle.kts
  - path: kotlin/adapters/intellij/change/src/main/kotlin/io/github/amichne/kast/change/intellij/HostedMutationBindings.kt
  - path: kotlin/adapters/intellij/workspace-read/build.gradle.kts
  - path: kotlin/adapters/sqlite/evidence/build.gradle.kts
  - path: kotlin/adapters/sqlite/evidence/src/main/kotlin/io/github/amichne/kast/evidence/sqlite/SqliteHostedChangeStores.kt
x-slopsentral-claims: |
  claim ide-roles "The workspace read adapter applies `kast.role.ide-read-only` and the change adapter applies `kast.role.intellij-write`."
    in kotlin/adapters/AGENTS.md#scope
    pins lines kotlin/adapters/intellij/workspace-read/build.gradle.kts#L11-L11
    pins lines kotlin/adapters/intellij/change/build.gradle.kts#L6-L6
---

# IntelliJ, Gradle, SQLite and headless launch adapters

## Scope

The workspace read adapter applies `kast.role.ide-read-only` and the change adapter applies `kast.role.intellij-write`.
Keep the existing authority checks at each operation. Pass detached results to the engine and bind implementations in the [Host](../host/AGENTS.md).
Read the matching domain guide for invariants, failure cases and fixture instructions.

| Implementation | Domain guide | Project for `mise run module` |
| --- | --- | --- |
| [Read admission](intellij/workspace-read/) | [Workspace](../engine/workspace/AGENTS.md) | `:workspace:intellij-read` |
| [Android model from the Gradle daemon](gradle/android-model/) | [Workspace](../engine/workspace/AGENTS.md) | `:workspace:gradle-android` |
| [Discovery and resolution](intellij/symbol/) | [Symbol](../engine/symbol/AGENTS.md) | `:symbol:intellij` |
| [PSI source capture](intellij/source/) | [Source](../engine/source/AGENTS.md) | `:source:intellij` |
| [Connections and callback evidence](intellij/relation/) | [Relation](../engine/relation/AGENTS.md) | `:relation:intellij` |
| [Compiler findings](intellij/diagnostic/) | [Diagnostic](../engine/diagnostic/AGENTS.md) | `:diagnostic:intellij` |
| [Writes and rollback](intellij/change/) | [Change](../engine/change/AGENTS.md) | `:change:intellij` |
| [Durable journals and plans](sqlite/evidence/) | [Evidence](../engine/evidence/AGENTS.md) | `:evidence:sqlite` |
| [Managed launch outside IntelliJ](headless/launch/) | [Installation](../distribution/AGENTS.md) | `:headless:launch` |

The Gradle daemon of the workspace loads the Android model adapter, so `kast.role.gradle-model` compiles it for Java 8 and permits no Kast dependency. The [Host resolver](../host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/workspace/android/AndroidGradleProjectResolver.kt) makes IDEA source sets from its model.

For a live write, begin with [the IntelliJ bindings](intellij/change/src/main/kotlin/io/github/amichne/kast/change/intellij/HostedMutationBindings.kt). For a prior attempt, begin with [the SQLite bindings](sqlite/evidence/src/main/kotlin/io/github/amichne/kast/evidence/sqlite/SqliteHostedChangeStores.kt). Both consume the proof types in [the mutation contract](../engine/change/mutation/). The Host selects the implementations.

The [process adapter](../platform/process/) starts the prepared command. Inside IntelliJ, both entry modes use the [Host](../host/AGENTS.md).

Check the [fixture switch](../../guidance/testing.md?x-slopsentral-claim=fixture-selection#rules) and inspect actual test results before reporting coverage.

## Native fixtures

Run `mise run gradle :relation:intellij:nativeFixtureTest --tests '*NativeCallbackRowTest'`. `check` runs the same classes in shards. The ordinary `test` task runs none of them.

- The fixtures run headless on the exact `idea-platform-build` of the version catalog, in K2 mode, with only the Java, Kotlin and TOML plugins. Each task keeps its IDE state below `build/native-test/`.
- `-PnativeFixtureIdeaHome=PATH` selects an extracted distribution of that same build and reads it only. `admitNativeFixtureIdea` rejects another build. For an empty classpath or a build mismatch, look for an old value in `~/.gradle/gradle.properties`.
- Light fixtures extend `NewLightKotlinCodeInsightFixtureTestCase`. Module, library and scope cases extend `HeavyPlatformTestCase`. Never use `KotlinCoreEnvironment`: it has neither the indexes nor the persistent VFS.
- First prove a nonempty control at the exact file and offset. An empty result can otherwise mean that the index did not see the source.
- Cancel or expire inside a native callback, with the injected clock. Do not use a sleep, a longer deadline or a timing threshold.
- A search count covers the production scope and callback boundary. It states nothing about dependency capture, retention or transport.
- `:relation:intellij:compileDeclaredEffectFixture` owns the dependency archive that relation and Host fixtures share. Copy it for each case.
