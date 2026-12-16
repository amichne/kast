---
type: Engineering Guide
title: "Kast search planning"
description: "Read before changing enumeration, candidate collection or compiler refinement."
resource: "repo://guidance/search-planning.md"
tags: [kast, guidance]
timestamp: "2026-12-16T18:40:00Z"
source_revision: 07f92a9ab7b43fcd52859af6ed4f4ad06e99b7d3
---

# Search planning

Read this guide before you change enumeration, candidate collection, capacity accounting or compiler refinement.

## Rules

- Apply known, cheap constraints that materially reduce the search space before enumeration, candidate collection, capacity accounting, or compiler refinement. This ordering is a correctness and resource-use requirement.
- Select the smallest authoritative index and declaration families from exact names, file/directory scope, source ownership, source-set names, and retained kind constraints. Preserve those constraints through downstream operations.
- Delay constraints requiring stronger evidence only until that evidence is available. Keep package PSI outside native index callbacks; keep compiler refinement after cheap eligibility checks. An excluded container may still contain eligible descendants.
- Prove the ordering with excluded-input tests: unrelated files, names, or kinds must not exhaust the eligible result capacity. A bounded partial result must retain its qualifications.
