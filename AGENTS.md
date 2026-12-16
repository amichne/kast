---
type: Engineering Guide
title: "Kast repository engineering guide"
description: "Defines repository rules, source owners, development entry points, and the contract for scoped OKF guides."
resource: "repo://kast"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: .agents/repository-surfaces.json
  - path: .github/scripts/ci/directory_toolchains.py
  - path: build.gradle.kts
  - path: config/ci/semantic-fixture-tasks.txt
  - path: docs/glossary.json
  - path: gradle/projects.tsv
  - path: mise.toml
  - path: settings.gradle.kts
x-slopsentral-claims: |
  claim directory-policy "The directory policy permits Go source files only under `control-go/`."
    in AGENTS.md#subdirectories
    pins symbol .github/scripts/ci/directory_toolchains.py::DIRECTORIES
    pins symbol .github/scripts/ci/directory_toolchains.py::observed
    pins symbol .github/scripts/ci/directory_toolchains.py::admitted
    pins symbol .github/scripts/ci/directory_toolchains.py::violations

  claim fixture-selection "Gradle excludes the tasks listed in `config/ci/semantic-fixture-tasks.txt` unless `KAST_SEMANTIC_FIXTURES=true`."
    in AGENTS.md#testing
    pins lines settings.gradle.kts#L43-L58
    requires file config/ci/semantic-fixture-tasks.txt
---

# Kast

Kast gives coding agents compiler-grounded Kotlin queries, diagnostics and controlled source changes for one exact repository.

## Scope

Apply this guide everywhere. For each changed file, read the guides on its directory path from root to leaf. More specific rules apply only within their subtree.
For example, public query admission needs both [the coordinator](kotlin/apps/coordinator/AGENTS.md) and its [query package](kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/query/AGENTS.md).
The [module projection](build-logic/AGENTS.md?x-slopsentral-claim=module-scope#scope) records governing and descendant guides separately.

## Repository discovery

Start with `bin/kast-repo list` and `bin/kast-repo read docs/repository-map.md`. Run `bin/kast-repo read gradle/projects.tsv` to map a Gradle ID to its source directory. Use `--internal` for implementation diagnosis.
`.agents/repository-surfaces.json` governs this command. Private paths remain available to filesystem tools.
Packaging owns delivered names independently of source paths.

## Subdirectories

The directory policy permits Go source files only under `control-go/`.
Declare a new top-level directory in `.github/scripts/ci/directory_toolchains.py`.

- For JVM work, read the [Kotlin guide](kotlin/AGENTS.md) and follow its responsibility and domain links. For a release, start in [release assembly](distribution/release/AGENTS.md).
- Start a semantic read in [workspace](kotlin/engine/workspace/AGENTS.md) for authority and [evidence](kotlin/engine/evidence/AGENTS.md) for result provenance. Check [kernel](kotlin/engine/kernel/AGENTS.md) for budgets. Trace [query](kotlin/engine/query/AGENTS.md) into [symbol](kotlin/engine/symbol/AGENTS.md), [source](kotlin/engine/source/AGENTS.md), [relation](kotlin/engine/relation/AGENTS.md) or [traversal](kotlin/engine/traversal/AGENTS.md).
- For diagnostics and edits see [diagnostic](kotlin/engine/diagnostic/AGENTS.md), [change](kotlin/engine/change/AGENTS.md) and durable [evidence](kotlin/engine/evidence/AGENTS.md).
- Follow [Go Control](control-go/AGENTS.md) into the [JVM CLI](kotlin/apps/control/AGENTS.md), [coordinator](kotlin/apps/coordinator/AGENTS.md) and [hosted runtime](kotlin/host/AGENTS.md). Trace [protocol](kotlin/protocol/AGENTS.md) from contract to registry to wire.
- For installation and releases see [distribution](kotlin/distribution/AGENTS.md) and [packaging](packaging/AGENTS.md). Keep `install.sh` as the public installer.
- For build changes see [build logic](build-logic/AGENTS.md), [buildSrc](buildSrc/AGENTS.md), [Gradle](gradle/AGENTS.md), [configuration](config/AGENTS.md), [CI](.github/AGENTS.md) and [hooks](.githooks/AGENTS.md).
- Separate [product fixtures](fixtures/AGENTS.md) from [evaluations](experiments/AGENTS.md).
- For guidance see [docs](docs/AGENTS.md), [shipped agent tools](agent-tools/AGENTS.md), [checkout setup](.agents/AGENTS.md) and [repository commands](bin/AGENTS.md).

Start with the domain contract, then its service. Open IntelliJ adapters for platform effects. Verify behavior in source and focused tests.
Preserve the [completion model and applied packs](kotlin/protocol/AGENTS.md?x-slopsentral-claim=completion-packs#scope) through query delivery. A page alone cannot prove completion.

## Entry Points

Use `settings.gradle.kts` for module membership and `build.gradle.kts` for shared tasks. Define workflows once through `mise.toml` and use their task names in guides, hooks and CI.

- Run `mise tasks` to list commands. Start with `mise run fast`, `mise run module :distribution:cli` (substitute the owning module) or `mise run prose`.
- Edit sources of files marked `linguist-generated generator=<artifact>` in `.gitattributes`. Run `mise run generated --write <artifact>` and inspect the diff. Refresh `verification-graph` after dependency or source-root changes.
- Run `mise run build` for the build and tests. Use `mise run affected` against `origin/main`, `mise run ci:pr` for PR checks or `mise run ci:source` for full source checks on a clean commit.
- When authorized to land, [ship committed work](.github/scripts/ci/README.md#ship-committed-work-to-main) with `mise run ship`. It checks and pushes to main. In a cloud session, use `mise run ship --pull-request`. For review, [open a pull request](.github/scripts/ci/README.md#land-a-pull-request). Check product qualification on main.
- Test committed work with an [isolated installation](docs/development.md#install-a-checkout-as-an-isolated-managed-product). Use `mise run launcher` for Control composition and `mise run product` for candidate qualification. Source checks establish neither native behavior nor publication.
- Follow the [platform upgrade procedure](docs/development.md#upgrade-the-intellij-platform) for IntelliJ changes.

## New Thread Remote Refresh

Unless the user requests another base, inspect the branch, upstream and working tree at thread start. Run `git fetch origin main` before edits.
Use the fetched `origin/main` even for a detached or divergent checkout. Preserve branch references and give unique detached commits a branch first.
In a clean task checkout, check out the fetched head, run `git pull --ff-only origin main` and verify HEAD matches `origin/main`.
A detached checkout is fine if another worktree holds main. Branch as needed.
If local changes prevent refresh, leave the checkout and stashes intact. Use a separate clean managed worktree from the fetched head, pull and verify there without asking. Never reset, stash, rebase, apply or overwrite existing work for refresh.

## Local IntelliJ Restarts

Restart IntelliJ IDEA as needed for Kast development, diagnosis, tests or recovery. The user authorizes these restarts without further approval. Use the normal IDE restart action to preserve work.

## Guide maintenance

Never exclude agent files from Git. Track each guide and the root `knowledge.lock` in Git.
Preserve the Engineering Dictum and local rules when updating navigation.
Use [OKF](https://github.com/GoogleCloudPlatform/knowledge-catalog/blob/main/okf/SPEC.md) front matter with type, title, description, resource, tags, review timestamp, examined source revision and repository-relative `code_sources`.
Treat these as authored guides. Review the source when behavior changes.

Declare each fact once in the owning guide’s `x-slopsentral-claims` YAML literal block. Keep the sentence in its host section.
Cite the claim elsewhere with a link to that guide, as in [tracked guides](build-logic/AGENTS.md?x-slopsentral-claim=tracked-guides#scope).
Follow the [ledger workflow](.agents/marketplaces.md) before changing evidence and when checking guides.
Link each guide from its nearest parent. Add one where a different owner, constraint or verification step changes the work.

# Engineering Dictum

1. Refine; never erase.
   Information must move monotonically from weaker representation to stronger representation. Once a property is proven, preserve that proof in the representation.
2. Domain meaning requires a type.
   Primitives belong at boundaries. Inside the system, every value with domain meaning must have a representation that encodes its identity and invariants.
3. Make invalid states unrepresentable.
   States, transitions, operations, and combinations that are not valid must be excluded by construction whenever the language can express that exclusion.
4. Failure is finite data.
   Expected failure must be represented by a closed, typed, exhaustive set of conditions. Do not use exceptions, nulls, sentinels, booleans, strings, or arbitrary primitives as failure protocols.
5. Keep the core pure; make effects explicit.
   Domain logic must be deterministic and side-effect-free. Mutation, I/O, time, randomness, and external state must exist only through explicit boundaries and capabilities.
6. Fail closed.
   Unknown, ambiguous, unsupported, incomplete, or unproven states are failures. Never guess, silently recover, weaken an invariant, or manufacture success.
7. Use the strongest available authority.
   Prefer compiler proof over schema proof, schema proof over structured semantic evidence, semantic evidence over runtime observation, runtime observation over text, and text over heuristic inference. Never present weaker evidence as stronger evidence.
8. Reduce the space in which error can exist.
   Prefer fewer states, fewer transitions, fewer representations, fewer execution paths, and fewer abstractions. Completion requires mechanical evidence that the intended invariant holds.
9. Instrument as you investigate.
   When diagnosing an opaque failure requires source-level investigation, progressively make that boundary observable in the same change. Add bounded, structured, typed stage and outcome evidence at the narrowest effect boundary, and test both success and failure signals. Temporary probes may guide diagnosis, but completion replaces them with durable instrumentation. Never record secrets, source payloads, or unbounded data.

## Testing

- Gradle excludes the tasks listed in `config/ci/semantic-fixture-tasks.txt` unless `KAST_SEMANTIC_FIXTURES=true`. Enable them when you need semantic coverage evidence. Read [the switch guide](.github/scripts/ci/README.md#temporary-semantic-fixture-switch) for scope and skipped evidence.
- Test one behavior at the [smallest sufficient boundary](docs/development.md#test-one-behavior-at-a-time). Specify starting facts, allowed effects and an independent expected result. Use real production rules, domain types and existing runners. Keep pure contract and service cases independent of files, processes, sockets and clocks.
- Expand only for assertions requiring a private filesystem, real child binding, compiler fixture or explicitly authorized disposable OS/IDE composition. Scripted observations cannot prove native behavior.
- Inject observations at the narrowest effect boundary. Production owns decisions, provenance, failure mapping and effect order. Doubles must never supply domain success, substitute for ownership proof or fall through to real services. Require explicit scripted executors. Fail unexpected, excess or unconsumed expectations even if production catches the exception.
- Own mutable state per case. Pass configuration and environment explicitly. Create and clean up only owned temporary files. Use callbacks for adverse transitions and controlled time when required. Never synthesize timeouts with sleeps or races.
- Verify identities, qualifications, typed failures and protected state on rejection. Allow legitimate observation records. Distinguish product rejection from fixture failure.
- Retain focused tests and unique adapter coverage. Split coupled scenarios when touched. Move outcome assertions down. Prefer local helpers until consumers share an ownership rule. Avoid product test flags and new frameworks for dependency seams.
- Run focused selectors before affected consumers and required contract, architecture and documentation checks. Require assembly or native acceptance only where needed. Report commands, evidence, skips and unverified claims. Record unrelated findings separately.

## Search Planning

- Apply known, cheap constraints that materially reduce the search space before enumeration, candidate collection, capacity accounting, or compiler refinement. This ordering is a correctness and resource-use requirement.
- Select the smallest authoritative index and declaration families from exact names, file/directory scope, source ownership, source-set names, and retained kind constraints. Preserve those constraints through downstream operations.
- Delay constraints requiring stronger evidence only until that evidence is available. Keep package PSI outside native index callbacks; keep compiler refinement after cheap eligibility checks. An excluded container may still contain eligible descendants.
- Prove the ordering with excluded-input tests: unrelated files, names, or kinds must not exhaust the eligible result capacity. A bounded partial result must retain its qualifications.

## JSON Contracts

- Serialize types; never hand-assemble fixed contracts. Model fixed JSON requests, responses, notifications, diagnostics, persisted records, qualification witnesses, and valid test fixtures with typed DTOs and the serialization library. In Kotlin, use `@Serializable` data classes, sealed variants, and enums. Do not construct these shapes with JSON builders, maps, string interpolation, or `Any`.
- Decode at the boundary, then refine into domain types. Preserve admitted identities, outcome variants, qualifications, and finite failure codes through every projection. A known failure must never become a generic `UNKNOWN`, `UNCLASSIFIED`, missing field, or success-shaped result.
- Encode required discriminators and fixed fields explicitly, including default-valued fields. Treat absent, null, empty, and default values as distinct wherever the external contract distinguishes them.
- Keep `JsonElement` only for a contract-defined dynamic or opaque field. Document that boundary and validate the surrounding DTO. Deliberately malformed or incompatible JSON is allowed in negative tests that specifically prove its rejection.
- Verify actual encoded output against an independent expected shape or authoritative schema. Cover each closed outcome variant, required defaults/discriminators, and rejection of unknown values. A round trip through the same serializer alone is not contract proof.
- When changing an existing manual JSON boundary, migrate the affected shape and its callers in the same change. Do not extend manual construction or erase a typed failure to make a test pass.
- Run `mise run json`; the Gradle `check` and `productBuildGate` require it. Its [syntax guard and exact baseline](config/json-contracts/README.md) reject new, changed, duplicated, and stale manual JSON expressions. Do not expand legacy allowances to pass a check. This guard supplements the encoded-shape and schema tests above; it does not replace them.

## Documentation and terminology

- Use the [glossary](docs/GLOSSARY.md) as the canonical vocabulary for repository prose. `docs/glossary.json` owns definitions, distinctions, source evidence, and rejected forms.
- Use each term for its defined concept. Add a source-backed definition before a new domain term becomes shared vocabulary.
- Preserve code identifiers, commands, UI labels, generated contracts, and attributed quotations. Do not rename a distinct concept because its wording resembles another term.
- Keep historical reports tied to their recorded revision. Apply terminology changes to current prose within the glossary's declared scope.
- Edit the JSON source. Regenerate its reader view through [the documentation policy](docs/internal/documentation-structure.md#glossary-ownership).
- Keep the README focused on reader value and one default installation path. Put options, lifecycle behavior, and runtime detail in reference documentation.
