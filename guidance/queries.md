---
type: Engineering Guide
title: "Kast query execution rules"
description: "Read before changing query execution, callback proof, fact reuse, the query command or the topology impact report."
resource: "repo://guidance/queries.md"
tags: [kast, guidance, query]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: build-logic/src/main/kotlin/kast.architecture.gradle.kts
  - path: build-logic/src/main/kotlin/kast.module-facts.gradle.kts
  - path: build-logic/src/main/kotlin/support/architecture/ModuleImpact.kt
  - path: build-logic/src/main/kotlin/support/architecture/gradle/TopologyImpactTask.kt
  - path: kotlin/adapters/intellij/relation/src/main/kotlin/io/github/amichne/kast/relation/intellij/NativeCapturedLocalAssignment.kt
  - path: kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PrivateReport.kt
  - path: kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PublicAffectedRemovals.kt
  - path: kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PublicShellExit.kt
  - path: kotlin/apps/coordinator/src/main/resources/io/github/amichne/kast/coordinator/query/tools.schema.json
  - path: kotlin/engine/query/contract/src/main/kotlin/io/github/amichne/kast/query/contract/QueryRowAdmission.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CallbackDeferredDependency.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CallbackRunner.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CompleteCallbackCallAccount.kt
  - path: kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CompleteNamedRelationPartition.kt
  - path: kotlin/engine/relation/service/src/main/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackFactStore.kt
  - path: kotlin/engine/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/DeclarationKey.kt
  - path: kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QuerySubqueryDocument.kt
---

# Query execution

Read this guide before you change query execution, callback proof, fact reuse or the `kast query` command.
[Public admission](../kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/query/AGENTS.md) owns the request grammar. [Host reads](host-reads.md) owns limits and receipts.
For the meaning of a complete answer, see [the public explanation](../docs/public/answers.mdx).

## Execution

- Apply the cheap constraints first, as [search planning](search-planning.md) states.
- A resource grant never shortens the question. A walk without a depth is exhaustive over the workspace. A walk with `maximum_depth` proves only that depth, and it defaults to the seed domain.
- Keep a page, a retained result and completion apart. A preview that fits does not complete an unfinished prefix, and a historical checkpoint gives no new allowance.
- Reading a retained result or an evidence page never runs a semantic provider again.
- Set operations and joins compare canonical semantic identities. Never compare names or token strings.
- A partial or unproven right side cannot establish absence. A difference and an anti join reject it with `RIGHT_INPUT_INCOMPLETE`, for each value of `accepted_completeness`.
- A sub-query runs before its query, on the same read basis and under the same budget. It issues no result reference and nests at most 8 levels.
- [`QueryRowAdmission.kt`](../kotlin/engine/query/contract/src/main/kotlin/io/github/amichne/kast/query/contract/QueryRowAdmission.kt) owns which row kind each step accepts. Keep `rowCompatibility` in the [authored schema](../kotlin/apps/coordinator/src/main/resources/io/github/amichne/kast/coordinator/query/tools.schema.json) equal to it.
- A policy rejection keeps the proven rows as retained evidence. It stays a rejection when a caller reads those rows to the last page.

## Callback proof

- The proof is static. It never shows that a callback runs, how many times it runs or that recursion ends.
- [`CallbackRunner`](../kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CallbackRunner.kt) decides who runs a callback body. The `CALLERS` row and the `CALLEES` row both read it. Do not add a second decision for one direction.
- A complete callback graph does not complete a caller list. [`CompleteCallbackCallAccount`](../kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CompleteCallbackCallAccount.kt) needs an account of each call: a row, or proof that no declaration that the list could name runs the call.
- A callback that runs without a row rejects completion with `UNSUPPORTED_CALLBACK_SUPPLY`. A forwarding edge alone is no run.
- An overridable callee, a mutable alias, `finally` and an abrupt completion each leave a typed gap. Give a new gap its own cause.
- `lazy` counts only for a stdlib whose six class digests are in [`CallbackDeferredDependency.kt`](../kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CallbackDeferredDependency.kt). A new Kotlin stdlib needs a reviewed entry there. Without it, each `lazy` supply stays unproven.
- The proof names a caller only for a `by lazy` property delegate. Any reader can run another `lazy` value, so it names no caller.
- A callable reference such as `::f` is a separate observation. It is never a named `CALLERS` or `CALLEES` edge.
- [Value flow through a captured `var`](../kotlin/adapters/intellij/relation/src/main/kotlin/io/github/amichne/kast/relation/intellij/NativeCapturedLocalAssignment.kt) needs a direct statement in the block of the local, a lambda whose only statement is the assignment, and an `EXACTLY_ONCE` contract. Each other shape stays unresolved.

## Fact reuse

[`SemanticCallbackFactStore`](../kotlin/engine/relation/service/src/main/kotlin/io/github/amichne/kast/relation/service/callback/SemanticCallbackFactStore.kt) holds three families of facts. Each one is valid for a different set of sources:

| Fact | Depends on |
| --- | --- |
| Summary of one callback parameter | The module dependency closure of the callable |
| Inventory of the suppliers of a callback | The whole workspace, because it proves that no other supplier exists |
| First complete page of named `CALLERS` | The whole workspace |
| First complete page of named `CALLEES` | The module dependency closure of the subject |

- A page after the first one, an omission or a callback fact makes a named partition ineligible. Never filter such facts away to make it fit.
- Check a reused fact against the current sources and endpoints before publication. Never bind an old reference or continuation to a new read authority.
- Reuse is optional. A miss, a capacity limit or a rejected snapshot leads to a fresh read and never to a weaker answer.

## The query command

- `kast query --request` reads stdin only for an explicit `-`. A request document excludes the semantic flags.
- One call emits one page. A cursor means that more output exists. It does not make the page incomplete.
- A committed query file (`QUERY_FILE`) holds no issued reference, no impact seed and no file offset, because a later run cannot use them. A declaration key is the stable name.
- The text of a [declaration key](../kotlin/engine/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/DeclarationKey.kt) is a published format. Kast writes each type itself, so a compiler update must not change a key.
- A library key names a function in each copy that the build holds. The search for a key is always complete, also when the run accepts a partial answer.
- `sites`, `callers`, `affected` and `impact` in [`PrivateReport.kt`](../kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PrivateReport.kt) serve only the bundled recipe. Help, discovery and the public command do not list or accept them. The agent command, such as `kast callers`, owns the output schema.
- A listed source use without a proven caller stays apart from the callers. Never credit the function that encloses it.
- `affected` reads the Git diff. Text only selects files to check: the compiler lists the declarations of the working tree, and diagnostics find a use of a removed declaration. The base file has no compiler listing, so an unread line of it keeps a removal unproven.
- Each `impact` report names the completeness of the listing that gave its seed. A partial seed listing does not make the run partial. An unproven path set never proves that a path is absent.

## Exit statuses

[`PublicShellExit.kt`](../kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PublicShellExit.kt) owns the statuses:

| Status | Meaning |
| --- | --- |
| 0 | Complete answer, also when more output pages exist |
| 1 | Defect in Kast |
| 2 | The request is wrong and the caller can correct it |
| 3, 4, 9 | Workspace, installation or runtime, bootstrap |
| 5, 6 | Transport or output I/O, protocol or schema |
| 10 | Valid request without a complete proof. Every partial answer |
| 11 | The answer exists and its content was not delivered |
| 12 | A rule check found a violation |
| 124 | The explicit time grant of the caller ended |
| 130, 143 | SIGINT, SIGTERM |

- A new rejection states its origin: `REQUEST` gives 2 and `PROOF` gives 10. A rejection without a cause gives 6.
- An elapsed limit gives 124 only when the caller set it. Otherwise it gives 10.

## Topology impact

Run `mise run gradle topologyImpact -PkastTopologyModules=:workspace:contract,:evidence:sqlite` to list the direct and transitive consumers of a module.
Read `build/reports/topology/topology-impact.json`. The task runs only on request, and `-PkastTopologyEnabled=false` writes a `DISABLED` report.

- The report holds declared production project dependencies. [`kast.module-facts.gradle.kts`](../build-logic/src/main/kotlin/kast.module-facts.gradle.kts) leaves out each configuration whose name contains `test` or `fixture`.
- Use it to select modules for review. It does not prove source use or complete test impact, and an unlisted module can still be affected.
- An unknown, empty or duplicate selection fails the task and writes a `REJECTED` report.
