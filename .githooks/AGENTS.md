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
  claim main-push "The pre-push hook rejects every update to `refs/heads/main` except a deletion, because the ruleset on `main` accepts no direct push."
    in .githooks/AGENTS.md#scope
    pins lines .githooks/pre-push#L6-L11
---

# Git push checks

## Scope

Keep the push check aligned with the [ship procedure](../.github/scripts/ci/AGENTS.md#ship-committed-work-to-main).

The pre-push hook rejects every update to `refs/heads/main` except a deletion, because the ruleset on `main` accepts no direct push.

Test [pre-push](pre-push) with ref lines on standard input. Cover branch updates, deletions and main updates without pushing to a remote. `mise run ci:decisions` runs its tests.

No command installs this hook. `mise run hooks` installs the hooks of `.pre-commit-config.yaml` instead.
