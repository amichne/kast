---
type: Module Guide
title: "Documentation implementation and repository navigation"
description: "Routes documentation tooling, policy, and read-only repository discovery."
resource: "repo://docs/internal"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: .agents/repository-surfaces.json
  - path: bin/kast-repo
  - path: docs/internal/navigation.py
  - path: docs/internal/tests/test_navigation.py
  - path: docs/internal/tooling/check_glossary.py
  - path: docs/internal/tooling/figures/render.mjs
x-slopsentral-claims: |
  claim discovery-defaults "The argument parser defaults to a list limit of 100 and a read limit of 65,536 bytes."
    in docs/internal/AGENTS.md#scope
    pins symbol docs/internal/navigation.py::parser
---

# Documentation implementation

## Scope

Change repository discovery behavior in `navigation.py`. Keep the [launcher](../../bin/AGENTS.md) thin.

The argument parser defaults to a list limit of 100 and a read limit of 65,536 bytes.

- [The documentation policy](documentation-structure.md) defines source owners and qualification.
- [The tooling guide](tooling/README.md) routes the Markdown parser and glossary checks.
- [The figure renderer](tooling/figures/README.md) generates the figures of the overview page.
- [Native inventory evidence](reviews/native-library-classification.md) records the pinned Linux payload and its limits.

## Repository navigation

- Run `mise exec -- bin/kast-repo list` for declared public paths. `discover` is an alias for `list`.
- Run `mise exec -- bin/kast-repo read README.md` for a UTF-8 file. Paths are canonical and repository-relative, even from another working directory.
- Add `--internal` to include declared private surfaces. Narrow with `--scope packaging` or `--scope documentation`. These scopes require `--internal`; `--scope public` does not.
- `.agents/repository-surfaces.json` owns surface selection. It is not a claim or distribution inventory. Keep entries disjoint and preserve each declared file or tree.
- The default selects public entries before filesystem traversal. Every scope excludes hidden paths, Git-ignored input, cache directories, and credential-shaped names. Symlinks reject rather than expand access. This policy governs this command, not other filesystem tools; it does not detect secrets embedded in otherwise eligible source text.
- The command requires Python 3.12 or 3.13 and Git. Ignore-check failure rejects access. It uses no network, package installation, maintenance, or repository writes.
- Each operation emits one JSON object: `listed`, `read`, or `rejected`. Success exits zero; rejection exits one with a finite `reason`. `--help` emits ordinary help text.
- `--limit` accepts 1–1000. `truncated: true` means more eligible files exist. Narrow the path prefix or scope; a bounded list does not establish complete discovery.
- `--max-bytes` accepts 1–1048576. Overflow rejects without returning partial content. Binary and invalid UTF-8 input reject.
- Run focused tests with `PYTHONDONTWRITEBYTECODE=1 PYTHONPATH=docs/internal mise exec -- uv run --locked --project packaging pytest docs/internal/tests/test_navigation.py -q` for isolated discovery cases.
