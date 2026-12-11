---
type: Engineering Guide
title: "Public query generation"
description: "Change schema projection here and public grammar in query admission."
resource: "repo://packaging/internal/query"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: packaging/internal/query/generate-public-query.py
---

# Public query generation

## Scope

Change schema projection here and public grammar in [query admission](../../../app-server/src/main/kotlin/io/github/amichne/kast/appserver/query/AGENTS.md).

`validate_authority` rejects duplicate names across advertised tools and support tools.

Review the [common catalog](../../../app-server/src/main/kotlin/io/github/amichne/kast/appserver/query/AGENTS.claims#common-catalog) before changing variant selection.
Run `mise run generated --write query-projections`, inspect the Kotlin, schema and [agent reference](../../../agent-tools/AGENTS.md) changes, then run `mise run generated query-projections`.
