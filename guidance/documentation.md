---
type: Engineering Guide
title: "Kast documentation and terminology"
description: "Read before writing or changing repository prose."
resource: "repo://guidance/documentation.md"
tags: [kast, guidance]
timestamp: "2026-12-16T18:40:00Z"
source_revision: 07f92a9ab7b43fcd52859af6ed4f4ad06e99b7d3
code_sources:
  - path: docs/glossary.json
---

# Documentation and terminology

Read this guide before you write or change repository prose.

## Rules

- Use the [glossary](../docs/GLOSSARY.md) as the canonical vocabulary for repository prose. `docs/glossary.json` owns definitions, distinctions, source evidence, and rejected forms.
- Use each term for its defined concept. Add a source-backed definition before a new domain term becomes shared vocabulary.
- Preserve code identifiers, commands, UI labels, generated contracts, and attributed quotations. Do not rename a distinct concept because its wording resembles another term.
- Keep only current prose. Delete a document when its work ends or its subject leaves the product. Do not archive it.
- Apply terminology changes within the glossary's declared scope.
- Edit the JSON source. Regenerate its reader view through [the documentation policy](../docs/internal/documentation-structure.md#glossary-ownership).
- Keep the README focused on reader value and one default installation path. Put options, lifecycle behavior, and runtime detail in reference documentation.
