---
type: Engineering Guide
title: "Kast guide maintenance"
description: "Read before adding, moving or changing a guide, a page claim or `knowledge.lock`."
resource: "repo://guidance/guide-maintenance.md"
tags: [kast, guidance]
timestamp: "2026-12-31T23:59:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: config/knowledge/ledger.py
  - path: config/knowledge/surfaces.py
  - path: knowledge.lock
x-slopsentral-claims: |
  claim ledger-reads-pages "The ledger reads claims from guides and from the pages of the website."
    in guidance/guide-maintenance.md#claims
    pins symbol config/knowledge/ledger.py::with_site_pages
---

# Guide maintenance

Read this guide before you add, move or change an `AGENTS.md` guide, a guide in this directory, or a claim.

## Guides

- Track each guide and the root `knowledge.lock` in Git. Never exclude agent files.
- Start each guide with front matter: type, title, description, resource, tags, timestamp, examined source revision and repository-relative `code_sources`.
- Link each guide from its nearest parent. Add one only where a different owner, rule or check changes the work.
- Preserve the [Engineering Dictum](engineering-dictum.md) and local rules when you change navigation.

## Claims

A claim is one sentence, pinned to the source that makes it true. A change of that source makes the claim stale, and CI fails until someone reads both again.
The ledger reads claims from guides and from the pages of the website.

1. Before you change a file, run `mise run ledger impact PATH`. It lists the claims that depend on the file.
2. To add a claim, write the sentence in the page or guide that owns the fact. Copy it word for word into that file's `x-slopsentral-claims: |` block, with `in PATH#SLUG` and one `pins` line.
   Prefer a `symbol` or a `key`. Use a short line range when the language has neither.
3. To cite a claim from another guide, link its owner with `?x-slopsentral-claim=ID`, as in [tracked guides](../build-logic/AGENTS.md?x-slopsentral-claim=tracked-guides#scope).
4. Run `mise run ledger check`. For a stale claim, read the source, the sentence and each citation again. Correct the text, then run `mise run ledger confirm ID`. For a changed citation alone, run `mise run ledger confirm --mention PATH ID`.
5. When a fact no longer holds, run `mise run ledger retract ID`, and delete the sentence and its citations.

Never confirm a claim only to make the check pass. Only `confirm` and `retract` write `knowledge.lock`.
The command runs the ledger of the Slopsentral plugins at one pinned commit. To move the pin, change `REVISION` and `SHA256` in `config/knowledge/ledger.py`.
