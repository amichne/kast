---
type: Module Guide
title: "Kast CLI output"
description: "Admits a jq projection as one strict JSON value and proves a re-encoding kept its exact values."
resource: "repo://distribution/output"
tags: [kast, cli, serialization]
timestamp: "2026-12-07T21:00:00Z"
source_revision: b7c260246c7dd4dcfb3b79b5c247639dcec740ec
code_sources:
  - path: distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/configuration/CliOutputConfiguration.kt
  - path: distribution/output/build.gradle.kts
  - path: distribution/output/src/main/kotlin/io/github/amichne/kast/distribution/output/JsonProjectionDocument.kt
---

# CLI output

This module admits a dynamic `--jq` projection as one strict JSON value.
The existing serializers own result fields, discriminators, defaults, and nulls; every public reply is their JSON.
`distribution/contract` owns the finite `CliOutputFailure` codes.

Use `JsonProjectionDocument` to admit a dynamic user projection as one strict JSON value. Its `reencoded` method carries proof that a re-encoding preserved exact values and shape.
Compare numbers as exact decimals. Reject changed values, keys, nulls, and array shapes.

Keep this module free of environment reads, process effects, and output streams.

Run `mise run module :distribution:output` for this module.
The public CLI jq tests prove exact numeric preservation through the embedded jq engine.
