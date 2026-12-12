---
type: Engineering Guide
title: "Public query generation"
description: "Change schema projection here and public grammar in query admission."
resource: "repo://packaging/internal/query"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: packaging/internal/query/generate-public-query.py
x-slopsentral-claims: |
  claim tool-names "`validate_authority` rejects duplicate names across advertised tools and support tools."
    in packaging/internal/query/AGENTS.md#scope
    pins symbol packaging/internal/query/generate-public-query.py::validate_authority
---

# Public query generation

## Scope

Change schema projection here and public grammar in [query admission](../../../kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/query/AGENTS.md).

`validate_authority` rejects duplicate names across advertised tools and support tools.

Review the [common catalog](../../../kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/query/AGENTS.md?x-slopsentral-claim=common-catalog#scope) before changing variant selection.
Run `mise run generated --write query-projections`, inspect the Kotlin, schema and [agent reference](../../../agent-tools/AGENTS.md) changes, then run `mise run generated query-projections`.
