---
type: Engineering Guide
title: "Kast repository engineering guide"
description: "Defines repository rules, source owners, development entry points, and the contract for scoped OKF guides."
resource: "repo://kast"
tags: [kast, navigation]
timestamp: "2026-11-04T15:48:12Z"
source_revision: e76c008f45cca6193a474aac08684b1f5206a7b3
code_sources:
  - path: build.gradle.kts
  - path: .github/scripts/ci/fast_checks.py
  - path: .vale.ini
  - path: docs/glossary.json
  - path: config/vale/styles/Kast/Terminology.yml
  - path: cli/src/main/kotlin/io/github/amichne/kast/cli/direct/KastDirectToolSession.kt
  - path: cli/src/main/kotlin/io/github/amichne/kast/cli/mcp/KastMcpMain.kt
  - path: cli/src/main/kotlin/io/github/amichne/kast/cli/publicshell/KastPublicCliMain.kt
  - path: distribution/cli/src/main/kotlin/io/github/amichne/kast/distribution/cli/KastManagementMain.kt
  - path: install.sh
  - path: mise.toml
  - path: protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt
  - path: runtime/hosted/build.gradle.kts
  - path: settings.gradle.kts
---

# Kast

## Purpose

Kast gives coding agents compiler-grounded Kotlin queries, diagnostics, and controlled source changes for one exact repository.
This guide owns repository rules and routes source investigation.

## Key Files

- `AGENTS.md` - durable engineering rules for every change.
- `README.md` - product value, one installation path, and links to task guides.
- [Glossary](docs/GLOSSARY.md) - canonical terms for documentation and agent instructions, with source evidence in `docs/glossary.json`.
- `.vale.ini` - repository Vale configuration with checked-in rules in `config/vale/`.
- `settings.gradle.kts` - authoritative included-build and module inventory.
- `build.gradle.kts` - root build configuration and shared task wiring.
- `gradle/libs.versions.toml` - dependency and plugin versions.
- `install.sh` - public local and persistent installation entry point.
- `.gitattributes` - the only record of generated files. `linguist-generated generator=<artifact>` marks each one; edit its source and run `mise run generated --write <artifact>`.

## Subdirectories

Each top-level directory declares one toolchain in `.github/scripts/ci/directory_toolchains.py`, and a check enforces it.
Go is only in `manager/`. A new top-level directory needs a declaration.

- [`openwiki/`](openwiki/quickstart.md) - source-bound architecture, flows, contracts and glossary; use search/read for a concrete question or quickstart when retrieval is unavailable.
- [`kernel/`](kernel/AGENTS.md) - shared outcomes, evidence, validation, budgets, identity, and refinement types.
- [`protocol/`](protocol/AGENTS.md) - canonical operations, registry definitions, and wire projections.
- [`workspace/`](workspace/AGENTS.md) - live workspace admission, existing imported-model capture, and read epochs.
- [`symbol/`](symbol/AGENTS.md), [`source/`](source/AGENTS.md), [`relation/`](relation/AGENTS.md), [`traversal/`](traversal/AGENTS.md), [`query/`](query/AGENTS.md) - semantic read domains.
- [`evidence/`](evidence/AGENTS.md) - durable live change plans, receipts, and mutation recovery.
- [`topology/`](topology/AGENTS.md) - live dependency proofs, callback fact reuse, and separate historical graph operations.
- [Persistent snapshot evidence](docs/reviews/persistent-topology-snapshots.md) - historical contracts, offline SQLite reports, and explicit native capture limits.
- [`diagnostic/`](diagnostic/AGENTS.md) and [`change/`](change/AGENTS.md) - compiler diagnostics and proof-carrying mutation workflows.
- [`runtime/`](runtime/AGENTS.md) - existing-IDE plugin composition, operation dispatch, and bounded diagnostics.
- [`app-server/`](app-server/AGENTS.md) - persistent coordinator, host adapters, workspace lanes, and Codex protocol integration.
- [`cli/`](cli/AGENTS.md) - the public semantic CLI, private JVM entry points, direct tools, installation workflows, and typed output projections.
- [`manager/`](manager/AGENTS.md) - the Go module: the Control executable, its staging, and acceptance.
- [`distribution/`](distribution/AGENTS.md) and [`packaging/`](packaging/AGENTS.md) - installation contracts, managed artifacts, release assembly, and acceptance harnesses.
- [`agent-tools/`](agent-tools/AGENTS.md) - shared context, generated query references, MCP plugins, and marketplace source.
- [`build-logic/`](build-logic/AGENTS.md) - Gradle conventions and architecture enforcement.
- [`docs/`](docs/AGENTS.md) - public Mintlify documentation and visual evidence helpers.
- `fixtures/` - Kotlin and Gradle workspaces that product tests, native fixtures, and installed-product probes compile or open. Experiments may read them; they do not own them.
- `config/python/` - the locked uv project for the Python test gate; `preparePythonTestEnvironment` syncs it into `build/python-tests/env`.

## Entry Points

- Checks: `mise tasks` lists every supported task. CI, commit hooks, and local runs share them; see `.github/scripts/ci/README.md#run-a-ci-check-locally`. A CI failure names its task, which is the local reproduction command.
- Scoped edit loop: `mise run module :distribution:cli`. Select each module with its fully qualified path.
- Cheap local checks: `mise run fast`. This task accepts an uncommitted tree.
- Local CI: `mise run ci:pr` runs the pull-request checks with the exact commands CI uses.
- Scoped prose: `mise run prose docs/development.md`.
- Affected source gate: `mise run affected`. It compares with `origin/main`; unknown ownership keeps full source validation.
- Land on `main`: `mise run ship` is the merge path for committed work. It replays the commits on `origin/main`, runs the `Source feedback` checks in a clean worktree, and pushes. It refuses while `main` is red, except with `--repair` for the fix. The [ship guide](.github/scripts/ci/README.md#ship-committed-work-to-main) explains what it leaves to `main` CI. Use a pull request with the `queue` label when a change must qualify the product before landing.
- Complete source gate: `mise run ci:source`. It needs a clean committed tree and uses stable version `0.0.0`.
- Build and tests: `mise run build`.
- Declare each workflow once in the task files included by `mise.toml`. Use its mise task name in guides, hooks, and CI.
- Consumer graph: run `mise run gradle generateVerificationGraph` after dependency changes. Copy its report to `config/ci/verification-graph.json` and examine the diff.
- The opt-in CI rollout compares frozen changes before affected selection becomes the default. Read `.github/scripts/ci/README.md` for its evidence limits.
- Cross-platform CI handoff: `.github/scripts/ci/release_handoff.py` binds the assembled release to source identity and digest. Linux assembles it; the Mac product job exercises that exact Control product.
- For agent evaluations, use the [natural-task evaluation](experiments/natural-tasks/README.md).
- Try committed work as an installed product now. Do not wait for `main` CI, a developer release, or `kast upgrade`. On macOS ARM64, `mise run local-product install --root ~/.local/share/kast-local/<name> --source <clean checkout>` installs an isolated product beside the user's own. To replace the user's installation, run `mise run local-product build --source <clean checkout> --output <dir>`, then `install.sh --local-artifact <dir>`. See [Install a checkout as an isolated managed product](docs/development.md#install-a-checkout-as-an-isolated-managed-product). A local product is not release qualification.
- Candidate qualification: `mise run product`. Source success grants no publication authority.
- Release assembly: `mise run gradle assembleRelease`.
- Product installation: use the [managed installer](docs/public/reference/installation.mdx). Desktop IDEA, user Python, and uv are not product prerequisites.
- Contributor assembly and native acceptance use their own toolchains. Do not present source checks as native qualification or publication.
- Control executable: `manager/cmd/kast/main.go`; its single JVM entry is `cli/src/main/kotlin/io/github/amichne/kast/cli/KastControlMain.kt`.
- Management commands: `distribution/cli/src/main/kotlin/io/github/amichne/kast/distribution/cli/KastManagementMain.kt`.
- Public semantic entry: `cli/src/main/kotlin/io/github/amichne/kast/cli/publicshell/KastPublicCliMain.kt`.
- Control composition: `mise run launcher`. The root Gradle task runs the staged Control product against a local peer.
- Private installer version entry: `cli/src/main/kotlin/io/github/amichne/kast/cli/bootstrap/KastCliMain.kt`.
- Semantic host: `runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEndpointService.kt`.
- Codex/App Server main: `app-server/src/main/kotlin/io/github/amichne/kast/appserver/KastCodexMain.kt`.
- Codex MCP main: `cli/src/main/kotlin/io/github/amichne/kast/cli/mcp/KastMcpMain.kt`.

## New Thread Remote Refresh

- At the start of every new thread, default to the latest `origin/main` unless the user explicitly requests another base. Inspect the current branch, working tree, and configured upstream, then run `git fetch origin main` before changing repository files.
- In a clean task checkout, check out the fetched `origin/main`, run `git pull --ff-only origin main`, and verify `HEAD` matches `origin/main`. A detached checkout is valid when `main` is already checked out in another worktree. Create an implementation branch from the refreshed head when needed.
- A detached checkout, missing upstream, or divergent branch does not require a base decision: use the latest `origin/main`. Preserve existing branch references; retain any unique detached commits under a branch before switching bases.
- If local changes prevent refreshing the task checkout, preserve that checkout and its stashes, and use a separate clean managed worktree from the fetched `origin/main`. Pull and verify that worktree as above, then continue there without asking the user to choose a base. Do not reset, overwrite, stash, rebase, or apply existing work merely to refresh the base.

## Local IntelliJ Restarts

- Restart IntelliJ IDEA whenever Kast development, diagnosis, tests, or recovery need a restart.
- The user grants standing authorization for these restarts. Do not ask for separate approval.
- Preserve user work through the normal IDE restart action.

## Repository discovery

Use `bin/kast-repo list` and `bin/kast-repo read <path>` for default repository retrieval.
The manifest `.agents/repository-surfaces.json` declares the public entrypoints.
Use explicit `--internal` expansion for implementation diagnosis.
Private paths remain available to unrestricted filesystem tools.
Keep `install.sh` as the public installer and `bin/kast-knowledge-refresh` as the maintenance entrypoint.
The packaging inventory owns delivered member names independently of private source paths.
OpenWiki keeps its native root and lifecycle. Do not move its store through a rename or symlink.

## Navigation Hints

- For architecture uncertainty, use optional OpenWiki retrieval. If retrieval tools are unavailable, read `openwiki/quickstart.md` and its source citations.
- For domain behavior, start in the matching `*/contract`, then read `*/service`, and open `*/intellij` only for platform effects.
- For public syntax, start with the authored schema and admission in the [public query guide](app-server/src/main/kotlin/io/github/amichne/kast/appserver/query/AGENTS.md).
- For semantic execution, trace the public CLI or direct MCP through the existing-IDE client into `runtime/hosted` and the domain protocol owner.
- For wire contracts, trace `protocol/contract` -> `protocol/registry` -> `protocol/wire`.
- For startup or connectivity, start with `docs/public/start.mdx` and `docs/public/reference/installation.mdx`, then examine `cli`, `app-server`, and `runtime/hosted`.
- For installation failures, start with `install.sh`, `distribution`, and `packaging`; use `app-server/docs/compatibility.md` for known Codex integration gates.
- For architecture violations, start with `build-logic/src/main/kotlin/kast.architecture.gradle.kts` and `build-logic/src/main/kotlin/support/architecture`.
- For implementation details, read the cited source and its focused tests.
- Public queries use `COMPLETE_ONLY` under `COMPILER_RESOLVED_STATIC_V1`. Presentation pages do not prove semantic completion.

## Generation Contract

- Keep root and nested `AGENTS.md` files in Git. Keep only runtime caches local.
- Never add agent-file exclusions.
- Use [Open Knowledge Format](https://github.com/GoogleCloudPlatform/knowledge-catalog/blob/main/okf/SPEC.md) metadata at the start of each guide.
- Include `type`, `title`, `description`, `resource`, `tags`, and `timestamp`. Keep repository-relative source paths in `code_sources`.
- `source_revision` records the examined source revision. A timestamp records a reviewed update, without a claim of automatic freshness.
- Preserve authored rules and the Engineering Dictum. Generated maps carry the explicit generated-navigation marker after their metadata.
- Refresh generated maps only when they carry that marker.
- Keep generated maps focused on purpose, key files, subdirectories, entry points, and task-specific source routes.
- Hash input uses sorted immediate child names and regular-file sizes. Exclude directory sizes, mtimes, caches, and guide files.
- Exclude VCS metadata, build outputs, virtual environments, IDE metadata, staleness markers, and binary caches.
- Keep source modules named `build` when they contain `build.gradle.kts`. A matching shallow hash does not prove unchanged nested content.
- Refresh a guide when a change to its source makes the guide wrong; no hook queues refreshes. A matching hash does not prove semantic accuracy.
- During refresh, preserve OKF metadata and authored rules. Do not replace reviewed maps with filename-only summaries.
- Read [.agents/marketplaces.md](.agents/marketplaces.md) for marketplace setup context. Examine current source paths before reuse of its setup commands.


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

- Semantic fixture suites are off by default in local builds and CI. For compiler behavior evidence, set `KAST_SEMANTIC_FIXTURES=true`. Read [the switch guide](.github/scripts/ci/README.md#temporary-semantic-fixture-switch) for scope and skipped evidence.
- Start with one named behavior and the smallest execution boundary that can prove it. Virtualize only its external dependencies; run the real production rule with existing domain types, fixtures and test runners. This is the default across the repository.
- Declare the case's minimum starting facts, permitted effects and independent expected result. Keep pure parsing, resolution and policy checks in the owning contract/service tests with explicit values and no filesystem, process, socket or clock dependency. Build and runner provisioning are separate from this behavior budget.
- Enlarge the boundary only for an assertion that needs it: a private filesystem for path/lock/identity facts, a real child for process-adapter binding, compiler/platform fixtures for semantic authority, and explicitly authorized disposable native composition for OS/IDE integration. Scripted observations do not establish native behavior.
- Inject external observations at the narrowest effect boundary. Production code must own decisions, provenance, finite failure mapping and effect order. Doubles must not manufacture domain success, replace ownership proof or silently delegate to real services. Require scripted executors explicitly and reject unexpected or excess calls and unconsumed expectations; fixture violations must remain failures even if the product catches their exceptions.
- Keep mutable state case-owned. Pass environment/configuration explicitly, allocate only necessary files under an owned temporary root, and clean up only owned resources. Trigger adverse transitions through existing callbacks or controlled observations; use clocks/schedulers only when the behavior consumes time, never sleeps or races to synthesize a timeout result.
- Assert preserved identities, qualifications, typed failures and protected state on rejection. Allow legitimate observation/transition records. Derive expected results independently of the implementation under test and distinguish expected product rejection from fixture failure.
- Retain tests that already meet their dependency budget. Split coupled scenarios and move outcome-only assertions downward when touching them; retain distinct adapter/composition coverage. Prefer local helpers over shared fixtures until actual consumers need the same ownership rule. Do not introduce product test flags or a laboratory framework to exercise a dependency seam.
- Run the focused selector first, then affected files/consumers and required contract, architecture and documentation guards. Routine behavior checks must not depend on product assembly or native acceptance unless their assertion requires that boundary. Report exact commands, evidence level, skips and unverified claims; record unrelated findings without expanding the change.
- Use the [development testing guide](docs/development.md#test-one-behavior-at-a-time) for boundary selection and examples. Nested guidance may add domain-specific requirements while preserving this default and existing unique coverage.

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
- Edit the JSON source. Regenerate its reader view and Vale terminology rules through [the documentation policy](docs/internal/documentation-structure.md#glossary-ownership).
- Keep the README focused on reader value and one default installation path. Put options, lifecycle behavior, and runtime detail in reference documentation.
- Use Vale `3.24.0` from `mise.toml` with `.vale.ini`. Rules and licenses reside in `config/vale/` and need no runtime package download.
- Run `mise run vale` with each changed prose path. Keep the report.
- Run the pinned Repository Knowledge assessment for changed prose. Keep unresolved findings with their rule, location, and reason.
- Report `ASSESSED` separately from a clean report. Prose metrics and lexical rules do not prove source truth or reader comprehension.

## Repository Knowledge

- Use OpenWiki only when requested or when a concrete architecture or dependency uncertainty needs context; stop once grounded. Use `openwiki/quickstart.md` when retrieval tools are unavailable.
- Treat OpenWiki pages as source-bound routing and explanation. Claims retain source versions; `code_sources` preserve exact declaration citations and impact. Source, schemas, generated contracts, tests and verified Gradle architecture remain stronger evidence.
- After a change to cited source, run `mise run knowledge`. Update authored explanations when behavior changes. Report review demand through the existing assessment. Use `bin/kast-knowledge-refresh` for native reconciliation. Ordinary source work must not rewrite unrelated Claim metadata. A publication candidate needs complete current assessment. Review age alone requests maintenance and does not establish falsehood or fresh proof.

<!-- OPENWIKI:START -->

## OpenWiki

This repository has a generated `openwiki/` evidence index. It is optional just-in-time context, not required startup reading.

- Do not enumerate, preload, or search wikis at task start. Use retrieval when the user asks for it, when unfamiliar architecture or dependency behavior materially affects the task, or when source inspection leaves an important uncertainty. Stop once the question is grounded.
- When those conditions apply and OpenWiki retrieval tools are available, use `openwiki_search` for just-in-time context and `openwiki_read` for the relevant complete sections. If search returns `workspace_required`, ask which listed workspace to use and retry with its ID.
- Use `openwiki_list_workspaces` or `openwiki_list_wikis` when workspace membership itself needs to be discovered.
- If the retrieval tools are unavailable, read `openwiki/quickstart.md` and follow its links to the relevant pages.
- Treat source code and tests as authoritative. A brief's unknowns and review items are verification gaps, not automatic requirements.
- Prefer the narrowest quiet validation that proves the changed behavior. Preserve complete failure output.

Use the repository's documented maintenance process to refresh generated pages after source changes. Check its configuration and completed runs before relying on automatic updates. Do not hand-edit generated OpenWiki pages unless explicitly asked; prefer updating source code/docs and letting OpenWiki regenerate.

<!-- OPENWIKI:END -->
