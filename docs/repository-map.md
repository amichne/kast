# Find your way around Kast

If a query misses a caller, start with [one relationship](../kotlin/engine/relation/AGENTS.md#entry-points).
If the caller appears in the result but disappears from a page, start with [query presentation](../kotlin/engine/query/AGENTS.md#key-files).
This map helps you choose which part of Kast to investigate and where to test a change.

## Scope

Read the [repository guide](../AGENTS.md#always) first. Then follow the directory path to the file you plan to edit.
For example, a change to public query syntax goes through the [coordinator guide](../kotlin/apps/coordinator/AGENTS.md#scope)
and the [public query guide](../kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/query/AGENTS.md#scope).
The [coordinator guide](../kotlin/apps/coordinator/AGENTS.md#scope) also applies when you change how the coordinator connects to an IDE.

To find a project by Gradle ID, read [the inventory](../gradle/projects.tsv) with `bin/kast-repo read gradle/projects.tsv`.
Use its directory column to open sources and its ID to run checks.
For example, `mise run module :traversal:service` checks [the traversal service](../kotlin/engine/traversal/service/).
To change a PSI implementation, start with [the adapter table](../kotlin/adapters/AGENTS.md#scope).

The guide names below link to the same headings you will find in the checkout. Short guides put the essential instructions under **Scope**.

## Purpose

Follow a request from the command you ran to the evidence behind the answer.

1. **Choose a command.** [Control](../control-go/AGENTS.md#purpose) receives the arguments. Check [dispatch](../control-go/internal/frontend/AGENTS.md#scope) to see which process handles them.
2. **Interpret the request.** The [CLI](../kotlin/apps/control/AGENTS.md#purpose) and [coordinator](../kotlin/apps/coordinator/AGENTS.md#purpose) expose operations defined in the [protocol](../kotlin/protocol/AGENTS.md#purpose).
3. **Read the project.** Check [workspace](../kotlin/engine/workspace/AGENTS.md#purpose) for which project state Kast can read and [runtime](../kotlin/host/AGENTS.md#purpose) for how it connects to IntelliJ.
4. **Explain the answer.** Follow the [query plan](../kotlin/engine/query/AGENTS.md#purpose) and check the [shared outcome types](../kotlin/engine/evidence/AGENTS.md#key-files) to understand what the result establishes.

## Key Files

| Question | Start here | What to look for |
| --- | --- | --- |
| Which projects does Gradle build? | [settings.gradle.kts](../settings.gradle.kts) | Included builds and project names |
| Which checks run together? | [build.gradle.kts](../build.gradle.kts) | Task definitions and dependencies |
| Where does a local command come from? | [mise.toml](../mise.toml) | Tool versions and task files |
| Which query stages can run? | [QueryPlan.kt](../kotlin/engine/query/contract/src/main/kotlin/io/github/amichne/kast/query/contract/QueryPlan.kt) | Sources, selected fields and stage order |
| Where does the query run? | [QueryService.kt](../kotlin/engine/query/service/src/main/kotlin/io/github/amichne/kast/query/service/QueryService.kt) | How the interpreter executes each stage |
| What does a term mean? | [Glossary](GLOSSARY.md) | Definitions and distinctions used throughout the guides |

## Subdirectories

### Read or change Kotlin

Choose a [Kotlin responsibility](../kotlin/AGENTS.md#scope) first. A domain guide also leads to the adapters and protocol code for that domain.

| Task | Guides to follow |
| --- | --- |
| Locate a declaration and read its text | [Symbol discovery](../kotlin/engine/symbol/AGENTS.md#key-files) and [source coordinates](../kotlin/engine/source/AGENTS.md#key-files) |
| Trace callers through several functions | [One relationship](../kotlin/engine/relation/AGENTS.md#key-files), then [traversal](../kotlin/engine/traversal/AGENTS.md#key-files) |
| Explain a compiler finding | [Diagnostics](../kotlin/engine/diagnostic/AGENTS.md#key-files) and [workspace checks](../kotlin/engine/workspace/AGENTS.md#entry-points) |
| Investigate a partial edit | [Change planning and application](../kotlin/engine/change/AGENTS.md#key-files) and [durable evidence](../kotlin/engine/evidence/AGENTS.md#key-files) |

### Install or distribute Kast

| Task | Guides to follow |
| --- | --- |
| Trace an installation command | [Distribution](../kotlin/distribution/AGENTS.md#scope), [management CLI](../kotlin/apps/management/AGENTS.md#scope) and [output checks](../kotlin/distribution/output/AGENTS.md#scope) |
| Inspect a release | [Release assembly](../distribution/release/AGENTS.md#scope), [archive assembly](../packaging/AGENTS.md#scope) and the [release checklist](release-checklist.md) |
| Change a tool exposed to agents | [Agent tools](../agent-tools/AGENTS.md#scope), [query generation](../packaging/internal/query/AGENTS.md#scope) and [input validation](../kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/query/AGENTS.md#admission) |

### Work on the repository

| Task | Guides to follow |
| --- | --- |
| Change a build convention | [Build logic](../build-logic/AGENTS.md#scope), [build classpath](../buildSrc/AGENTS.md#scope) and [Gradle dependencies](../gradle/AGENTS.md#scope) |
| Reproduce a failing check | [Workflows](../.github/AGENTS.md#scope), [CI tasks](../config/ci/AGENTS.md#scope), [verification inputs](../config/AGENTS.md#scope) and [Git hooks](../.githooks/AGENTS.md#scope) |
| Choose a test workspace or measure agent performance | [Product fixtures](../fixtures/AGENTS.md#scope) and [agent evaluations](../experiments/AGENTS.md#scope) |
| Measure the speed of a query | [Host work](../experiments/host-work/README.md) |
| Measure the time from a fresh checkout to the first answer | [First answer](../experiments/first-answer/README.md) |
| Change what a contributor can discover | [Checkout setup](../.agents/AGENTS.md#scope), [repository commands](../bin/AGENTS.md#scope) and [navigation](internal/AGENTS.md#repository-navigation) |
| Update a guide or the public site | [Documentation](AGENTS.md#entry-points) and [documentation policy](internal/documentation-structure.md) |

## Entry Points

After [preparing the toolchain](development.md#prepare-the-toolchain), choose the smallest check that exercises the behavior you changed.

| If you changed | Run from the repository root |
| --- | --- |
| Query execution in the service module | `mise run module :query:service` |
| Go command dispatch | `mise run frontend` |
| Guide wording or glossary terms | `mise run prose` |
| Several areas and need a first pass | `mise run fast` |

For a failing test, use the [scoped edit loop](development.md#use-the-scoped-edit-loop).
For code that depends on compiler behavior, check [which tests are enabled](../guidance/testing.md#rules) before drawing a conclusion.

## Navigation Hints

**A caller is missing.** Pick one expected caller and its callee. First check the pair in
[RelationServiceTest](../kotlin/engine/relation/service/src/test/kotlin/io/github/amichne/kast/relation/service/RelationServiceTest.kt).
If that edge exists, examine the expansion limits in the [traversal tests](../kotlin/engine/traversal/AGENTS.md#entry-points).
If the traversal found it, compare the original result with the [retained page](../kotlin/engine/query/AGENTS.md#key-files).

**A guide looks out of date.** Open the guide at the linked heading. The sentence is in the body.
The `x-slopsentral-claims` block above it gives the claim ID, section and evidence to inspect.
For example, follow the [fixture switch](../guidance/testing.md#rules) and find `fixture-selection` in the root guide.
Use the [ledger workflow](../.agents/marketplaces.md#ledger-workflow) to run `ledger why fixture-selection`.
Read the cited source before confirming a change. A matching digest only tells you that the reviewed evidence is unchanged.
