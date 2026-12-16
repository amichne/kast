---
type: Engineering Guide
title: "Kast thread start"
description: "Read at thread start: refresh the checkout from origin/main without losing work."
resource: "repo://guidance/thread-start.md"
tags: [kast, guidance]
timestamp: "2026-12-16T18:40:00Z"
source_revision: 07f92a9ab7b43fcd52859af6ed4f4ad06e99b7d3
---

# Thread start

Read this guide at the start of each thread, before the first edit.

## Refresh from origin/main

Unless the user requests another base, inspect the branch, upstream and working tree at thread start. Run `git fetch origin main` before edits.
Use the fetched `origin/main` even for a detached or divergent checkout. Preserve branch references and give unique detached commits a branch first.
In a clean task checkout, check out the fetched head, run `git pull --ff-only origin main` and verify HEAD matches `origin/main`.
A detached checkout is fine if another worktree holds main. Branch as needed.
If local changes prevent refresh, leave the checkout and stashes intact. Use a separate clean managed worktree from the fetched head, pull and verify there without asking. Never reset, stash, rebase, apply or overwrite existing work for refresh.
