---
type: Engineering Guide
title: "Kast repository prose"
description: "Read before writing or changing prose in this repository."
resource: "repo://guidance/documentation.md"
tags: [kast, guidance]
timestamp: "2026-12-31T23:59:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: config/knowledge/surfaces.py
---

# Repository prose

Read this guide before you write or change prose in this repository.

## Rules

- Choose the reader first. A person reads the README and [the website](../docs/AGENTS.md). An agent reads `AGENTS.md` and this directory. No other page exists.
- Write a guide only for a rule or a procedure that the code cannot show. When a test, a type or `--help` states a fact, leave the fact there.
- Keep only current prose. Delete a document when its work ends or its subject leaves the product. Git holds the history.
- Use one name for one concept, and take the name from the code or the command.
- Preserve code identifiers, commands, UI labels, generated contracts and quotations.
