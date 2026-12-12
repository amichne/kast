---
type: Engineering Guide
title: "Repository command launchers"
description: "Keep repository commands here separate from the installed Kast executable."
resource: "repo://bin"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: bin/kast-repo
x-slopsentral-claims: |
  claim navigation-launcher "`kast-repo` resolves `docs/internal/navigation.py` relative to its own file and runs it as `__main__`."
    in bin/AGENTS.md#scope
    pins lines bin/kast-repo#L20-L24
---

# Repository command launchers

## Scope

Keep repository commands here separate from the installed Kast executable.

`kast-repo` resolves `docs/internal/navigation.py` relative to its own file and runs it as `__main__`.

Use the [navigation guide](../docs/internal/AGENTS.md) for filtering and failure cases. Run `bin/kast-repo list` from the root and invoke the same executable by absolute path from another directory.
