---
type: Engineering Guide
title: "Verification inputs"
description: "Keep authored policies and verification inputs here. Follow CI configuration for task definitions."
resource: "repo://config"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: .github/scripts/ci/generated.py
x-slopsentral-claims: |
  claim generated-inventory "The inventory reader queries Git for the generated marker and generator owner of tracked files."
    in config/AGENTS.md#scope
    pins symbol .github/scripts/ci/generated.py::read_inventory
    pins symbol .github/scripts/ci/generated.py::MARK
    pins symbol .github/scripts/ci/generated.py::OWNER
---

# Verification inputs

## Scope

Keep authored policies and verification inputs here. Follow [CI configuration](ci/AGENTS.md) for task definitions.

The inventory reader queries Git for the generated marker and generator owner of tracked files.

Read the [JSON policy](json-contracts/README.md) before changing an allowance, the [closed-flow policy](closed-flow/README.md) before changing a row, and the [semantic inventory](kotlin-semantic-coverage/README.md) before updating compiler evidence.
Use `mise run generated` to check generated artifacts. Keep copied upstream evidence byte-for-byte intact.
