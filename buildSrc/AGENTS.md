---
type: Engineering Guide
title: "Gradle build classpath"
description: "Limit the parent classloader to the IDEA extractor. Place other conventions in build logic."
resource: "repo://buildSrc"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: buildSrc/settings.gradle.kts
  - path: buildSrc/build.gradle.kts
x-slopsentral-claims: |
  claim extractor-dependency "`buildSrc` includes the neighboring build logic and declares `kast.build:idea-libraries` as an implementation dependency."
    in buildSrc/AGENTS.md#scope
    pins lines buildSrc/settings.gradle.kts#L1-L1
    pins lines buildSrc/build.gradle.kts#L4-L4
---

# Gradle build classpath

## Scope

Limit the parent classloader to the IDEA extractor. Place other conventions in [build logic](../build-logic/AGENTS.md).

`buildSrc` includes the neighboring build logic and declares `kast.build:idea-libraries` as an implementation dependency.

Review [the extractor project](../build-logic/idea-libraries/build.gradle.kts) alongside the dependency. Use `mise run gradle help` to check configuration before exercising a consumer.
