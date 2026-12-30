---
type: Module Guide
title: "Kast docs"
description: "Routes public questions to Mintlify guides and identifies the owners of contributor documentation and glossary rules."
resource: "repo://docs"
tags: [kast, navigation]
timestamp: "2026-12-24T14:55:48Z"
source_revision: b3a23c377b3f959a413bffcfc4037e0eb3675409
code_sources:
  - path: .github/scripts/ci/test_verify_documentation.py
  - path: .github/scripts/ci/validation_scope.py
  - path: agent-tools/skills/kast/SKILL.md
  - path: agent-tools/skills/kast/recipes.md
  - path: agent-tools/skills/kast/public-cli.md
  - path: docs/development.md
  - path: docs/release-checklist.md
  - path: docs/glossary.json
  - path: docs/hosted-read-configuration.md
  - path: docs/internal/documentation-structure.md
  - path: docs/internal/tooling/check_glossary.py
  - path: docs/internal/tooling/glossary_json.py
  - path: docs/public/docs.json
  - path: docs/public/callbacks.mdx
  - path: docs/public/index.mdx
  - path: docs/public/lambda-callers.mdx
  - path: docs/public/reference.mdx
  - path: docs/public/sidebar-toggle.js
  - path: docs/public/use.mdx
  - path: docs/topology-impact.md
  - path: install.sh
x-slopsentral-claims: |
  claim site-pages "The public sidebar has four topics that expand in place under `Guides`, between `Get started` and `Reference and help`."
    in docs/AGENTS.md#scope
    pins key docs/public/docs.json#/navigation/groups
    pins key docs/public/docs.json#/interaction/drilldown
---

# docs

## Scope

Choose a public page by reader task. Use [internal guidance](internal/AGENTS.md) for tooling and policy.

The public sidebar has four topics that expand in place under `Guides`, between `Get started` and `Reference and help`.

## Purpose

This directory owns the public Mintlify site, contributor guides and glossary rules. Reports keep the source revision and scope of each result.

## Key Files

- [docs.json](public/docs.json) - site navigation and redirects from earlier routes.
- [Overview and setup](public/index.mdx) - see what a connected agent can look up during everyday work, set up Kast and verify the first answer.
- [How Kast works](public/how-it-works.mdx) - explain declarations, relationships, completeness and the Host.
- [Tasks for your agent](public/use.mdx) and [CLI reference](public/reference.mdx) - find the same guides by task or command.
- [Lambda callers](public/lambda-callers.mdx) and [declared effect sets](public/callbacks.mdx) - interpret caller evidence and check a rule.
- [documentation-structure.md](internal/documentation-structure.md) - page purposes, source owners, and acceptance steps.
- [results.json](results.json) - experiment figures that public pages show, by key. Follow [the procedure for a new result](internal/documentation-structure.md#show-an-experiment-result).
- [glossary.json](glossary.json) - terms, their source evidence, and the pages they govern.
- [GLOSSARY.md](GLOSSARY.md) - generated view of the terms.
- [Repository map](repository-map.md) - trace a request, find the relevant guide and choose a check.
- [development.md](development.md) - commands to change code and select a focused test.
- [release-checklist.md](release-checklist.md) - gates before a stable promotion, and why the installer and schema URLs name `main`.
- [topology-impact.md](topology-impact.md) - rules for dependency impact, report fields, and the off switch.
- [public-cli.md](public-cli.md) - contributor contract for `kast query`, its private reports and exit statuses.
- [static-query-execution.md](static-query-execution.md) - rules for query execution, callback proof and fact reuse.
- [hosted-read-configuration.md](hosted-read-configuration.md) - read limits, their defaults and the Host log records.

## Subdirectories

- [public/](public/) - site source.
- [internal/](internal/AGENTS.md) - documentation policy, the glossary tool, and repository navigation.

## Entry Points

- Run `mise run docs:all` for the parser, glossary, installer-example, and Mintlify checks.
- Give each major reader question its own page. Link it from the relevant group in `docs.json` and the appropriate question or command entry point. Keep variants of the same task together.
- Follow the [documentation policy](internal/documentation-structure.md) to preserve published links and review CI coverage when adding pages.
- Public setup starts with the remote installer, which selects the latest stable build. Use `kast upgrade` for updates.
- Use `kast agent install` to connect Claude Code, Codex, GitHub Copilot, or Pi, and `kast install skill` to export the skill for another one. `kast agent` runs the agent's own commands. Kast writes no agent configuration.
- Describe query commands with the wording and limits of the Kast skill in `agent-tools/skills/kast`.
- `sidebar-toggle.js` owns the desktop sidebar toggle for Maple.
- Run `mise run gradle verifyDocumentationGlossary` to examine terms and generated files.

## Navigation Hints

- For a public claim, trace the page into its current command, skill, or protocol owner.
- The glossary governs current docs and agent instructions within its stated scope.
- Keep only current documents. Delete a plan, review or evidence record when its work ends. Git history is the record.
- Read the [root guide](../AGENTS.md) for engineering rules.
