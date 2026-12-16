---
type: Engineering Guide
title: "Kast guide maintenance"
description: "Read before adding, moving or changing a guide or a claim."
resource: "repo://guidance/guide-maintenance.md"
tags: [kast, guidance]
timestamp: "2026-12-16T18:40:00Z"
source_revision: 07f92a9ab7b43fcd52859af6ed4f4ad06e99b7d3
code_sources:
  - path: knowledge.lock
---

# Guide maintenance

Read this guide before you add, move or change an `AGENTS.md` guide, a guide in this directory or a claim.

## Rules

Never exclude agent files from Git. Track each guide and the root `knowledge.lock` in Git.
Preserve the [Engineering Dictum](engineering-dictum.md) and local rules when updating navigation.
Use [OKF](https://github.com/GoogleCloudPlatform/knowledge-catalog/blob/main/okf/SPEC.md) front matter with type, title, description, resource, tags, review timestamp, examined source revision and repository-relative `code_sources`.
Treat these as authored guides. Review the source when behavior changes.

Declare each fact once in the owning guide’s `x-slopsentral-claims` YAML literal block. Keep the sentence in its host section.
Cite the claim elsewhere with a link to that guide, as in [tracked guides](../build-logic/AGENTS.md?x-slopsentral-claim=tracked-guides#scope).
Follow the [ledger workflow](../.agents/marketplaces.md) before changing evidence and when checking guides.
Link each guide from its nearest parent. Add one where a different owner, constraint or verification step changes the work.
