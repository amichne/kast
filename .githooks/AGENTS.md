---
type: Engineering Guide
title: "Git push checks"
description: "Keep the push check aligned with the ship procedure."
resource: "repo://.githooks"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: .githooks/pre-push
x-slopsentral-claims: |
  claim main-push "For a non-deletion update to `refs/heads/main`, the pre-push hook rejects a local SHA that differs from `KAST_SHIP_COMMIT`."
    in .githooks/AGENTS.md#scope
    pins lines .githooks/pre-push#L5-L12
---

# Git push checks

## Scope

Keep the push check aligned with the [ship procedure](../.github/scripts/ci/README.md#ship-committed-work-to-main).

For a non-deletion update to `refs/heads/main`, the pre-push hook rejects a local SHA that differs from `KAST_SHIP_COMMIT`.

Test [pre-push](pre-push) with ref lines on standard input. Cover branch updates, deletions and both matching and mismatched main commits without pushing to a remote.
