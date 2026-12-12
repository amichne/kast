---
type: Engineering Guide
title: "Agent setup and discovery"
description: "Keep checkout setup, public discovery paths and the local marketplace catalog here."
resource: "repo://.agents"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: .agents/plugins/marketplace.json
x-slopsentral-claims: |
  claim local-plugin "The local marketplace resolves the `kast` plugin from `./agent-tools`."
    in .agents/AGENTS.md#scope
    pins key .agents/plugins/marketplace.json#/plugins/0/source
    pins key .agents/plugins/marketplace.json#/plugins/0/name
---

# Agent setup and discovery

## Scope

Keep checkout setup, public discovery paths and the local marketplace catalog here.

The local marketplace resolves the `kast` plugin from `./agent-tools`.

For shipped content, follow [agent tools](../agent-tools/AGENTS.md). For external tools, see [marketplace setup and ledger checks](marketplaces.md).

Edit [repository surfaces](repository-surfaces.json) to change which paths discovery exposes. Test both default and internal listings using the [navigation cases](../docs/internal/AGENTS.md).
