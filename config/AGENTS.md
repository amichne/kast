---
type: Engineering Guide
title: "Verification inputs"
description: "Keep authored policies and verification inputs here. Follow CI configuration for task definitions."
resource: "repo://config"
tags: [kast, navigation]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: .github/scripts/ci/generated.py
  - path: build-logic/kotlin-rules/src/main/kotlin/conventions/VerifyDetektBaselineTask.kt
  - path: build-logic/src/main/kotlin/conventions/KotlinFileLengthBaseline.kt
  - path: build-logic/src/main/kotlin/support/architecture/SourceReadProofs.kt
  - path: config/configuration-ingress.json
  - path: config/kotlin/ambient-effects.tsv
  - path: config/kotlin/file-length-baseline.tsv
  - path: config/kotlin/source-reads.tsv
x-slopsentral-claims: |
  claim generated-inventory "The inventory reader queries Git for the generated marker and generator owner of tracked files."
    in config/AGENTS.md#scope
    pins symbol .github/scripts/ci/generated.py::read_inventory
    pins symbol .github/scripts/ci/generated.py::MARK
    pins symbol .github/scripts/ci/generated.py::OWNER
---

# Verification inputs

## Scope

Keep authored policies and verification inputs here. Follow [CI configuration](ci/AGENTS.md) for task definitions.

The inventory reader queries Git for the generated marker and generator owner of tracked files.

Use `mise run generated` to check generated artifacts. Keep copied upstream evidence byte-for-byte intact.

## Route by the change

| When you change | Read |
| --- | --- |
| A build rule program, a gate record or an eval case | [Build rule proofs](build-rules/AGENTS.md) |
| A closed-flow row | [Closed-flow policy](closed-flow/AGENTS.md) |
| An allowance for manual JSON | [JSON contract allowances](json-contracts/AGENTS.md) |
| A semantic case, a carrier or the compiler pin | [Kotlin semantic coverage](kotlin-semantic-coverage/AGENTS.md) |
| The setup, image or remote access of a Linux workspace | [Linux development sessions](cloud-session/AGENTS.md) |
| The Gradle home and index that a session restores | [Cloud seed](cloud-seed/AGENTS.md) |
| Code that nothing in production reaches | [Unused code](unused/AGENTS.md) |
| The baseline workflow for other repositories | [Workspace baseline workflow](workspace-baseline/AGENTS.md) |

## Baselines and allowances

A baseline records existing debt. Never add or raise an entry so that new code passes a check. A change that touches a recorded finding resolves it or keeps it unchanged.

- Never disable, narrow or suppress a rule because existing code breaks it. When you turn a rule on, repair the mechanical findings and record the others in the same change. Only then can a baseline grow. `detektBaseline<Compilation>` writes the current findings to `build/detekt-findings/` in the module.
- When a rule reports correct code, correct the rule or its configuration, and state the reason.
- Remove recorded findings in their own change. `mise run module <module>` names each stale entry to delete.
- Never add a `ManuallySuppressedIssues` entry. The build rejects it.
- Keep the type-resolved `detekt` task of each compilation. One aggregate analysis without types skips type-aware rules and still passes.
- In `kotlin/file-length-baseline.tsv`, lower the ceiling of a file that gets shorter. Remove its row when it has 400 lines or fewer, or 600 for a test.

## Reviewed declarations

- `kotlin/source-reads.tsv` has one row for each operation of a read contract. Before you add a row, decide which sources the completeness of the operation rests on. A reviewer confirms each `NAMED_SOURCE` and `NO_SOURCE` row.
- `kotlin/ambient-effects.tsv` permits one exact call of a clock, a random value, the environment or the default filesystem. Pass the value or its source as a parameter instead of adding a row. `:kernel` and `:evidence:read` can never have one.
- `kotlin/evidence-codecs.tsv` has one row for each use of an evidence codec. The build rejects an unlisted use, an unused row and unsorted rows.
- `configuration-ingress.json` lists the files that can read raw configuration. Add a file only with explicit owner review.
