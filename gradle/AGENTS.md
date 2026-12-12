---
type: Engineering Guide
title: "Gradle dependency inputs"
description: "Keep wrapper inputs, dependency aliases and verification metadata together."
resource: "repo://gradle"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: gradle/libs.versions.toml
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
