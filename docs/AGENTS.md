---
type: Module Guide
title: "Kast docs"
description: "This directory owns the four-page Mintlify site, contributor guides, and glossary rules. Reports keep the source revision and scope of each result."
resource: "repo://docs"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: agent-tools/skills/kast/SKILL.md
  - path: docs/development.md
  - path: docs/glossary.json
  - path: docs/hosted-read-configuration.md
  - path: docs/internal/documentation-structure.md
  - path: docs/internal/tooling/check_glossary.py
  - path: docs/internal/tooling/glossary_json.py
  - path: docs/internal/tooling/skill_snippets.py
  - path: docs/public/docs.json
  - path: docs/public/callbacks.mdx
  - path: docs/public/index.mdx
  - path: docs/public/reference.mdx
  - path: docs/public/sidebar-toggle.js
  - path: docs/public/use.mdx
  - path: docs/topology-impact.md
  - path: install.sh
x-slopsentral-claims: |
  claim site-pages "The Kast navigation group lists `index`, `use`, `callbacks` and `reference` in that order."
    in docs/AGENTS.md#scope
    pins key docs/public/docs.json#/navigation/groups/0
---

# docs

## Scope

Choose a public page by reader task. Use [internal guidance](internal/AGENTS.md) for tooling and policy.

The Kast navigation group lists `index`, `use`, `callbacks` and `reference` in that order.

## Purpose

This directory owns the four-page Mintlify site, contributor guides, and glossary rules. Reports keep the source revision and scope of each result.

## Key Files

- [docs.json](public/docs.json) - site navigation and redirects from earlier routes.
- [index.mdx](public/index.mdx), [use.mdx](public/use.mdx), [callbacks.mdx](public/callbacks.mdx), [reference.mdx](public/reference.mdx) - the four public pages.
- [snippets/skill/](public/snippets/skill/) - skill sections that `callbacks.mdx` imports. `mise run generated --write skill-snippets` writes them from the skill.
- [documentation-structure.md](internal/documentation-structure.md) - page purposes, source owners, and acceptance steps.
- [glossary.json](glossary.json) - terms, their source evidence, and the pages they govern.
- [GLOSSARY.md](GLOSSARY.md) - generated view of the terms.
- [Repository map](repository-map.md) - trace a request, find the relevant guide and choose a check.
- [development.md](development.md) - commands to change code and select a focused test.
- [topology-impact.md](topology-impact.md) - rules for dependency impact, report fields, and the off switch.
- [hosted-read-configuration.md](hosted-read-configuration.md) - read grants, retention, and limits.

## Subdirectories

- [public/](public/) - site source.
- [reviews/](reviews/) - reports with the scope of each result.
- [internal/](internal/AGENTS.md) - documentation policy, the glossary tool, and repository navigation.

## Entry Points

- Run `mise run docs:all` for the parser, glossary, installer-example, and Mintlify checks.
- Keep the site at four pages. Add a section to the page whose reader action it serves before you add a page.
- Public setup starts with the remote installer, which selects the latest stable build. Use `kast upgrade` for updates.
- Use `kast agent install` to connect Claude Code, Codex, GitHub Copilot, or Pi, and `kast install skill` to export the skill for another one. `kast agent` runs the agent's own commands. Kast writes no agent configuration.
- Describe query commands with the wording and limits of the Kast skill in `agent-tools/skills/kast`. For callback facts, import the generated skill snippet. Do not copy the text.
- `sidebar-toggle.js` owns the desktop sidebar toggle for Maple.
- Run `mise run gradle verifyDocumentationGlossary` to examine terms and generated files.

## Navigation Hints

- For a public claim, trace the page into its current command, skill, or protocol owner.
- The glossary governs current docs and agent instructions within its stated scope. Historical reports keep their recorded terms.
- Review reports describe the code at their recorded revisions. Their evidence keeps its stated limits.
- Read the [root guide](../AGENTS.md) for engineering rules.
