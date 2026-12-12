---
type: Engineering Guide
title: "Gradle dependency inputs"
description: "Keep wrapper inputs, project locations, dependency aliases and verification metadata together.

[projects.tsv](projects.tsv) maps Gradle IDs to repository directories. A `parent` groups logical projects and has no sources or build script. A `boundary` owns primitive admission for its capability. Each capability has exactly one boundary. A `member` uses that boundary. The [settings plugin](../build-logic/project-layout/) checks locations and ownership. The [architecture policy](../build-logic/src/main/kotlin/support/architecture/policy/) still decides which dependencies and effects each production project may use.

For a move, change the directory column and preserve the ID. Regenerate the [verification graph](../config/ci/verification-graph.json) with `mise run generated --write verification-graph`. Compare the consumers of the old and new roots, including test fixtures."
resource: "repo://gradle"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: gradle/libs.versions.toml
  - path: gradle/projects.tsv
x-slopsentral-claims: |
  claim stdlib-alias "The `kotlin-stdlib` library alias uses the shared `kotlin` version reference."
    in gradle/AGENTS.md#scope
    pins key gradle/libs.versions.toml#/libraries/kotlin-stdlib/version/ref
---

# Gradle dependency inputs

## Scope

Keep wrapper inputs, dependency aliases and verification metadata together.

The `kotlin-stdlib` library alias uses the shared `kotlin` version reference.

Check [catalog consumers](../build-logic/settings.gradle.kts) and [verification metadata](verification-metadata.xml) when updating dependencies.
For an IDE change, follow the [platform upgrade procedure](../docs/development.md#upgrade-the-intellij-platform). Verify the wrapper distribution checksum before running the build.
