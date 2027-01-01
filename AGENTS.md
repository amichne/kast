---
type: Engineering Guide
title: "Kast repository engineering guide"
description: "States the rules for every change, routes each kind of change to its guide, and lists the checks before handoff."
resource: "repo://kast"
tags: [kast, navigation]
timestamp: "2026-12-16T18:40:00Z"
source_revision: 07f92a9ab7b43fcd52859af6ed4f4ad06e99b7d3
code_sources:
  - path: .agents/repository-surfaces.json
  - path: .github/scripts/ci/directory_toolchains.py
  - path: build.gradle.kts
  - path: config/ci/semantic-fixture-tasks.txt
  - path: gradle/projects.tsv
  - path: mise.toml
  - path: settings.gradle.kts
x-slopsentral-claims: |
  claim directory-policy "The directory policy permits Go source files only under `control-go/`."
    in AGENTS.md#always
    pins symbol .github/scripts/ci/directory_toolchains.py::DIRECTORIES
    pins symbol .github/scripts/ci/directory_toolchains.py::observed
    pins symbol .github/scripts/ci/directory_toolchains.py::admitted
    pins symbol .github/scripts/ci/directory_toolchains.py::violations
---

# Kast

Kast gives coding agents compiler-grounded Kotlin queries, diagnostics and controlled source changes for one exact repository.

## Always

- Apply the [Engineering Dictum](guidance/engineering-dictum.md) to every change.
- For each changed file, read the guides on its directory path from root to leaf. More specific rules apply only within their subtree.
  For example, public query admission needs both [the coordinator](kotlin/apps/coordinator/AGENTS.md) and its [query package](kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/query/AGENTS.md).
  The [module projection](build-logic/AGENTS.md?x-slopsentral-claim=module-scope#scope) records governing and descendant guides separately.
- At thread start, [refresh from `origin/main`](guidance/thread-start.md) before the first edit.
- Start with `bin/kast-repo list`. Run `bin/kast-repo read gradle/projects.tsv` to map a Gradle ID to its source directory. Use `--internal` for implementation diagnosis.
  `.agents/repository-surfaces.json` governs this command. Private paths remain available to filesystem tools.
  Packaging owns delivered names independently of source paths.
- The directory policy permits Go source files only under `control-go/`.
  Declare a new top-level directory in `.github/scripts/ci/directory_toolchains.py`.
- Start with the domain contract, then its service. Open IntelliJ adapters for platform effects. Verify behavior in source and focused tests.
- Preserve the [proof model and applied declared effect sets](kotlin/protocol/AGENTS.md?x-slopsentral-claim=completion-effect-sets#scope) through query delivery. A page alone cannot prove completion.
- Use `settings.gradle.kts` for module membership and `build.gradle.kts` for shared tasks. Define workflows once through `mise.toml` and use their task names in guides, hooks and CI.
- Edit sources of files marked `linguist-generated generator=<artifact>` in `.gitattributes`. Run `mise run generated --write <artifact>` and inspect the diff. Refresh `verification-graph` after dependency or source-root changes.
- Keep Homebrew as the public installer on a Mac, and `install.sh` on Linux.
- Restart IntelliJ IDEA as needed for Kast development, diagnosis, tests or recovery. The user authorizes these restarts without further approval. Use the normal IDE restart action to preserve work.

## Route by the change

Read only the rows that match the work, before acting. Reconsider when the work moves to another row.
The Slopsentral plugins supply the general procedures, such as TDD, Git delivery and Kotlin design; select one by its trigger.

| When the change affects | Read |
| --- | --- |
| JVM sources, their responsibilities and domains | [Kotlin guide](kotlin/AGENTS.md) |
| Workspace authority, result provenance or budgets | [Workspace](kotlin/engine/workspace/AGENTS.md), [evidence](kotlin/engine/evidence/AGENTS.md) and [kernel](kotlin/engine/kernel/AGENTS.md) |
| A semantic query | [Query](kotlin/engine/query/AGENTS.md), then [symbol](kotlin/engine/symbol/AGENTS.md), [source](kotlin/engine/source/AGENTS.md), [relation](kotlin/engine/relation/AGENTS.md) or [traversal](kotlin/engine/traversal/AGENTS.md) |
| Diagnostics, edits or durable evidence | [Diagnostic](kotlin/engine/diagnostic/AGENTS.md), [change](kotlin/engine/change/AGENTS.md) and [evidence](kotlin/engine/evidence/AGENTS.md) |
| Control, the coordinator, the hosted runtime or the protocol | [Go Control](control-go/AGENTS.md), [JVM CLI](kotlin/apps/control/AGENTS.md), [coordinator](kotlin/apps/coordinator/AGENTS.md), [hosted runtime](kotlin/host/AGENTS.md) and [protocol](kotlin/protocol/AGENTS.md), from contract to registry to wire |
| Installation, packaging or a release | [Distribution](kotlin/distribution/AGENTS.md), [packaging](packaging/AGENTS.md), [release assembly](distribution/release/AGENTS.md) and the [release procedure](guidance/release.md) |
| The build, Gradle, configuration, CI or Git hooks | [Build logic](build-logic/AGENTS.md), [buildSrc](buildSrc/AGENTS.md), [Gradle](gradle/AGENTS.md), [configuration](config/AGENTS.md), [CI](.github/AGENTS.md) and [hooks](.githooks/AGENTS.md) |
| The IntelliJ platform version | [Platform upgrade procedure](guidance/development.md#upgrade-the-intellij-platform) |
| Product fixtures or agent evaluations | [Product fixtures](fixtures/AGENTS.md) and [experiments](experiments/AGENTS.md) |
| Speculative work on a feature, or `.spikes.toml` | [Spikes](guidance/spikes.md) |
| A term for a measurement, a claim or speculative work | [Glossary](guidance/glossary.md) |
| A local toolchain or a focused check | [Development](guidance/development.md) |
| Tests | [Testing](guidance/testing.md) |
| The speed of a query, or any performance claim | [Host work](experiments/host-work/AGENTS.md) |
| Query execution, callback proof, fact reuse or exit statuses | [Queries](guidance/queries.md) |
| A read limit, a deadline or a Host log record | [Host reads](guidance/host-reads.md) |
| Enumeration, candidate collection or compiler refinement | [Search planning](guidance/search-planning.md) |
| A fixed JSON request, response, record or fixture | [JSON contracts](guidance/json-contracts.md) |
| Repository prose | [Repository prose](guidance/documentation.md) |
| The [README](README.md), the website or a published number | [Documentation website](docs/AGENTS.md) and [experiments](experiments/AGENTS.md) |
| A guide, a claim or `knowledge.lock` | [Guide maintenance](guidance/guide-maintenance.md) |
| Shipped agent tools, checkout setup or repository commands | [Shipped agent tools](agent-tools/AGENTS.md), [checkout setup](.agents/AGENTS.md) and [repository commands](bin/AGENTS.md) |

## Before handoff

- Run `mise tasks` to list commands. Start with `mise run fast`, `mise run module :distribution:cli` (substitute the owning module) or `mise run knowledge`.
- Run `mise run build` for the build and tests. Use `mise run affected` against `origin/main`, `mise run ci:pr` for [most PR checks](.github/scripts/ci/AGENTS.md#run-a-check) or `mise run ci:source` for full source checks on a clean commit.
- Test committed work with an [isolated installation](guidance/development.md#install-a-checkout-as-an-isolated-managed-product). Use `mise run launcher` for Control composition and `mise run product` for candidate qualification. Source checks establish neither native behavior nor publication.
- When authorized to land, [ship committed work](.github/scripts/ci/AGENTS.md#ship-committed-work-to-main) with `mise run ship`. It checks the commits, waits for `Pull request checks` and merges the pull request of the current branch. For review, [open a pull request](.github/scripts/ci/AGENTS.md#land-a-pull-request). Check product qualification on main.
- Report each check as passed, failed, skipped, or not run.
