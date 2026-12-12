---
type: Module Guide
title: "Kast CLI output"
description: "Admits a jq projection as one strict JSON value and proves a re-encoding kept its exact values."
resource: "repo://distribution/output"
tags: [kast, cli, serialization]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/configuration/CliOutputFailure.kt
  - path: kotlin/distribution/output/build.gradle.kts
  - path: kotlin/distribution/output/src/main/kotlin/io/github/amichne/kast/distribution/output/JsonProjectionDocument.kt
x-slopsentral-claims: |
  claim projection-loss "When a re-encoding parses but fails the value comparison, `JsonProjectionDocument.reencoded` rejects it with `OUTPUT_VALUE_LOSS`."
    in kotlin/distribution/output/AGENTS.md#scope
    pins symbol kotlin/distribution/output/src/main/kotlin/io/github/amichne/kast/distribution/output/JsonProjectionDocument.kt::JsonProjectionDocument
---

# CLI output

## Scope

Keep JSON value checks here. Route process limits and delivery failures to the [CLI](../../apps/control/AGENTS.md).

When a re-encoding parses but fails the value comparison, `JsonProjectionDocument.reencoded` rejects it with `OUTPUT_VALUE_LOSS`.

This module admits a dynamic `--jq` projection as one strict JSON value.
The existing serializers own result fields, discriminators, defaults, and nulls; every public reply is their JSON.
`kotlin/distribution/contract` owns the finite `CliOutputFailure` codes.

Use `JsonProjectionDocument` to admit a dynamic user projection as one strict JSON value. Its `reencoded` method carries proof that a re-encoding preserved exact values and shape.
Compare numbers as exact decimals. Reject changed values, keys, nulls, and array shapes.

Keep this module free of environment reads, process effects, and output streams.

Run `mise run module :distribution:output` for this module.
The public CLI jq tests prove exact numeric preservation through the embedded jq engine.
