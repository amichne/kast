---
type: Engineering Guide
title: "Agent setup and discovery"
description: "Keep checkout setup, public discovery paths and the local marketplace catalog here."
resource: "repo://.agents"
tags: [kast, navigation]
timestamp: "2026-12-14T17:40:00Z"
source_revision: 42e24b97ec9182e4a5f78b40ea5428a2b5ae44d4
code_sources:
  - path: .agents/plugins/marketplace.json
  - path: .github/scripts/ci/checkout_skill.py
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

`.agents/skills/kast` holds a generated copy of the shipped skill, so agents that read `.agents/skills` load it from this checkout without a plugin.
Edit `agent-tools/skills/kast` and run `mise run generated --write checkout-skill`. Never edit the copy.
`mise run generated`, which `mise run ship` runs before it pushes to main, rejects a copy that differs from its source.

For shipped content, follow [agent tools](../agent-tools/AGENTS.md). For external tools, see [marketplace setup and ledger checks](marketplaces.md).

Edit [repository surfaces](repository-surfaces.json) to change which paths discovery exposes. Test both default and internal listings using the [navigation cases](../docs/internal/AGENTS.md).
