---
type: Engineering Guide
title: "Release assembly"
description: "Assemble one matching Control and Host release and qualify it locally."
resource: "repo://distribution/release"
tags: [kast, navigation]
timestamp: "2026-12-22T22:08:22Z"
source_revision: b3f272fb0be3a08c811ac3de7794b2580d9e47b3
code_sources:
  - path: distribution/release/plugin-release.gradle.kts
  - path: distribution/release/run_product_gate.py
  - path: distribution/release/generate_sbom.py
x-slopsentral-claims: |
  claim local-product-gate "The local product gate records version `0.0.0` and role `LOCAL_VALIDATION`, so its result cannot authorize a release."
    in distribution/release/AGENTS.md#scope
    pins symbol distribution/release/run_product_gate.py::Record
    pins symbol distribution/release/run_product_gate.py::VERSION
---

# Release assembly

## Scope

Assemble one matching Control and Host release and qualify it locally.

The local product gate records version `0.0.0` and role `LOCAL_VALIDATION`, so its result cannot authorize a release.

For assembly, inspect [the Gradle release task](plugin-release.gradle.kts). For dependency inventory, inspect [the SBOM generator](generate_sbom.py).
Run `mise run gradle assembleRelease` for a matching pair. Keep publication and installed-product evidence separate.
[CI candidates and developer publication](../../docs/development.md#ci-candidates-and-developer-publication) describes the one release path.
