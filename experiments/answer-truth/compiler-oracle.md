# Compiler oracle for call sites: pre-registration

Written on 2026-12-14, before the first probe ran. The commit that adds this file also adds
`compiler_oracle.py` and its tests. The sections below do not change after the first probe. Results go in a
separate section at the end.

## Question

The bytecode oracle reads compiled classes. It can be wrong where the Kotlin compiler moves, merges or
inlines code (see [the 14 December corrections](README.md#oracle-corrections)). This run asks the
compiler directly. Two questions:

1. Is each complete Kast call-site answer equal to the set of uses that the Kotlin compiler resolves to
   the declaration, in `core/core` and in the other modules that the same build compiles?
2. How often does a whole-word text search give that same set?

## Cases

- The 676 navigation declarations: the 200 frozen cases of `cases/http4k-core.json` and the 476 pinned
  other-name rows (digest `36bbc9d9…`), with the inventory corrected on 14 December 2026.
- Workspace: http4k `3200e87303028fd098792f49eca11711aa678037`. Build: JDK 21, Gradle offline, as for the
  inventory.

## Oracle

- `compiler_oracle.py probe` puts `@Deprecated("kast-compiler-oracle")` before the `fun` of one declaration,
  on the same line. The default level is WARNING, so every source set still compiles, and no line moves.
- It runs `:http4k-core:compileKotlin`, `compileTestFixturesKotlin`, `compileTestKotlin` and `compileTestJava`
  with Kotlin incremental compilation and no build cache. The init script `compiler-oracle-javac-lint.gradle` adds `-Xlint:deprecation` to javac.
- The compiled scope is the 16 source roots that these tasks compile, from `./gradlew --dry-run`: the `main`,
  `test` and `testFixtures` roots of `core/core`, and the `main` root of api/cloudevents, client/apache4,
  client/websocket, format/core, format/jackson, format/jackson-yaml, realtime-core, security/core,
  server/apache, template/core, testing/approval, testing/hamkrest and web/datastar.
- An expected site is the line of each marked warning. Warnings on imports and after `::` are set aside,
  because the call-site recipe leaves out imports and callable references.
- After each probe, the file must have its original bytes, and the checkout must have no tracked change.

## Measures and bars

- **Primary 1.** Kast scoped to `core/core` (`--relation-in core/core`), against the compiler's sites in
  `core/core`. Bar: 0 wrong complete answers. Report the one-sided 95% upper bound on the wrong-complete rate.
- **Primary 2.** Kast with no relation scope, against the compiler's sites in the compiled scope. Kast sites
  outside the compiled scope are not graded. Bar: 0 wrong complete answers.
- **Descriptive.** Exact cases for text search, by stratum, in `core/core` and in the compiled scope. Agreement
  of the bytecode inventory with the compiler in `core/core`. Probe and Kast latency.
- **Validity check.** 20 cases drawn with seed 20261214 are probed again without incremental compilation.
  Their sites must be equal to the incremental sites. If one differs, all probes run again without
  incremental compilation, and only that run counts.

## Adjudication

Each case where Kast, the bytecode inventory or the compiler disagree is read in the source. It is assigned
to one cause: a Kast error, a limit of the compiler oracle (a use the deprecation check does not report), a
bytecode-oracle error, or a recipe exclusion rule. The raw counts are reported first, then the adjudicated
counts. No case is removed.

## Known limits

- Kast reads the same Kotlin frontend (K2) as kotlinc. Agreement shows that Kast's search and completion
  proof find every resolved use. It does not show that the frontend resolves correctly. The bytecode oracle is
  the check that does not share the frontend.
- The compiler sees only the compiled scope. A use in another module of the workspace is not graded here.
- A COMPILE_FAILED or NOT_ANNOTATABLE probe has no expected set. It is reported, not graded.

## Results, 14 December 2026

Kast 0.0.5419 (`ed66eda527`), recipe `kast-recipe` SHA-256 `fac59f31…`, the same file as in this commit.
The frozen probes are in [`cases/compiler-http4k-core.json`](cases/compiler-http4k-core.json), digest
`8aefa1c1…`, compiled scope of 355 files whose contents have SHA-256 `710909b8…`. `report` grades any
later Kast ledger against that file without compiling again. It refuses a checkout at another revision,
with tracked changes, or with any other byte in the scope's sources.

### Both primary bars pass

| Measure | Graded cases | Exact complete | Wrong complete | Not complete | 95% upper bound on wrong |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1. Kast scoped to `core/core` | 673 | 659 | **0** | 14 | 0.454% |
| 2. Kast unscoped, inside the compiled scope | 673 | 651 | **0** | 22 | 0.459% |

- 461 of the 659 exact answers have at least one use. They hold 2,685 uses in `core/core`.
- The 651 exact unscoped answers hold 2,765 uses. 139 of these, in 50 declarations, are in the other 13
  modules of the compiled scope. A search scoped to `core/core` cannot see them.
- 673 probes compiled. 3 did not compile, because `HmacSha256.hash` (twice) and `HmacSha256.hmacSHA256` already
  carry `@Deprecated`, and a second one is not allowed. They are not graded. For all three, Kast and the
  bytecode inventory both give no use.
- 21 compiler warnings point after `::`. They are set aside, as the recipe leaves out callable references.
  kotlinc gave no warning on an import.

### The bytecode oracle agrees with the compiler everywhere

The corrected bytecode inventory is equal to the compiler's set in `core/core` for all 673 graded cases.
So no disagreement needed adjudication. The two oracles have different failure modes (one reads compiled
classes, one reads the frontend's resolution), so this also checks the 14 December corrections.

### Validity check

The 20 cases of seed 20261214 gave the same uses without incremental compilation, 20 of 20. Median probe time
was 12.9 s without incremental compilation and 5.3 s with it.

### Where Kast declines

Kast did not claim completion for 14 cases in `core/core` (13 COMPLETION_UNPROVEN, 1 NO_DECLARATION for a
local class) and for 22 unscoped (19 COMPLETION_UNPROVEN, 2 timeouts at 600 s, 1 NO_DECLARATION). Every one
is an operator convention (`get`, `set`, `plus`, `minus`, a companion `invoke`, `iterator`, `compareTo`),
a universal override (`toString`, `equals`), or, unscoped only, a shared-name `map` with uses in many
modules. These answers carry no site list, so they cannot be wrong, but they give the agent nothing to use.

### Text search finds a different set on two cases of three

Whole-word search over the 355 files, less imports and the declaration line, against the compiler's uses in
the compiled scope:

| Stratum | Cases | Exact | Compiler uses | Extra lines | Missed uses |
| --- | ---: | ---: | ---: | ---: | ---: |
| zero | 116 | 63 | 7 | 1,871 | 0 |
| few | 263 | 143 | 498 | 3,763 | 9 |
| many | 56 | 20 | 907 | 1,213 | 0 |
| shared | 238 | 1 | 1,456 | 21,568 | 37 |
| **All** | 673 | **227** | 2,868 | 28,415 | 46 |

- Extra lines are not uses of the declaration: other declarations with the same name, comments, strings and
  KDoc. They are 91% of what the search returns.
- The 46 missed uses are in 11 cases. The source line does not contain the name: `store[target]` calls
  `get`, `it + ("name" to …)` calls `plus`, `ZipkinTraces(updated, it)` calls the `invoke` of a companion
  object. No name search can find these. Kast is exact and complete on the 4 cases where an `object` is
  called like a function (`ApiKeyAuth { … }`). On the other 7, operator conventions and the companion
  `invoke` of `ZipkinTraces`, Kast declines (above).

### Cost of each answer

| Source | Median | 95th percentile | Needs an edit | Reach |
| --- | ---: | ---: | --- | --- |
| Compiler probe, warm Gradle daemon | 5.3 s | 7.5 s | yes, and a compile | 16 source roots, 14 modules |
| Kast scoped to `core/core` | 0.57 s | 1.25 s | no | `core/core` |
| Kast unscoped | 0.60 s | 4.73 s | no | the workspace |

The unscoped Kast answers name uses in 216 modules. 5,013 of their sites, in 163 declarations, are outside
the compiled scope. This run does not grade them. To grade them, the probe must compile every module that
depends on `core/core`.

### Deviations from the plan

- 2 probes failed because the kernel killed the Gradle daemon for lack of memory, while the Kast Host was
  still running. Their ledger rows said "Gradle build daemon disappeared". Kast was stopped for the rest
  of the probes, and these 2 probes were run again; both compiled.
- The Kast ledger was made before the probes, on the unchanged checkout. Its first 342 rows came from a
  scratch runner that called `kast recipe call-sites` with the same arguments and the same recipe file;
  `compiler_oracle.py ask` made the other 334. The first runner hung on `extractInject.get`, because a
  timeout killed the shell and not the `kast` child. `ask` now kills the whole process group and records
  `harness:TIMEOUT`.
- `freeze`, and `report --frozen`, were added after the probes. They change no rule or measure.
- After review, the case file moved from schema v1 to v2. v1 hashed only the paths of the scope's sources,
  so a changed line in an existing file was not detected. v2 hashes each source's contents, and `report`
  also checks the revision and refuses tracked changes. The ledgers and the case file are now decoded into
  typed records that refuse unknown or missing fields. The probes, their digest and every report row are
  byte-identical to the v1 run.

### What this shows, and what it does not

- Each of the 659 complete `core/core` answers and the 651 complete unscoped answers was the compiler's own
  set of resolved uses, inside the scope that the compiler saw. Kast gave these answers without an edit or a
  build, about 9 times faster than a warm incremental compile.
- Where Kast cannot prove a complete answer, it declines. These are the same constructs where a text search
  misses uses.
- One workspace and one Kast build. Kast and kotlinc share the K2 frontend; the bytecode oracle is the check
  that does not. Uses in modules outside the compiled scope are not graded.
