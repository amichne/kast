---
type: Engineering Guide
title: "Component releases"
description: "Check component records independently of archive assembly and publication."
resource: "repo://distribution/release"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: distribution/release/component_release.py
x-slopsentral-claims: |
  claim release-owner "Component admission checks `controlVersion` for Control and `hostedPluginVersion` for Host against the requested version."
    in distribution/release/AGENTS.md#scope
    pins symbol distribution/release/component_release.py::admit
---

# Component releases

## Scope

Check component records independently of archive assembly and publication.

Component admission checks `controlVersion` for Control and `hostedPluginVersion` for Host against the requested version.

Trace an identity failure through [component admission](component_release.py) and [the release schema](component-release.schema.json). For assembly, inspect [the Gradle release tasks](plugin-release.gradle.kts).
Run `mise run gradle assembleRelease` for a fresh pair. Keep publication and installed-product evidence separate.
