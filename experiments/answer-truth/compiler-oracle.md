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

## Results on the 1.0.0 candidate, 23 December 2026

This run grades the 1.0.0 candidate against [the frozen probes](#the-frozen-probes-14-december-2026). No probe was
compiled again.

- Build: Kast 0.0.5825, pre-release `developer-v0.0.5825`, from main commit
  `55f4de15ad2777a82b4cbfaf2ce7fa8c0f202162`, public contract 24. Installed with `bash install.sh --commit` in an
  isolated home on Linux x86-64.
- Digests (SHA-256): build record `31737c88…`, bundle `eb226c5e…`, qualification `25289c3a…`, executable
  `b17acf68…`. The recipe is the `kast-recipe` of the installed bundle, `ef0c1f26…`, the file at the same commit.
- Cases: [`cases/compiler-http4k-core.json`](cases/compiler-http4k-core.json), digest `8aefa1c1…`. `report`
  accepted the checkout: the same revision, no tracked change, and 355 scope files with contents `710909b8…`.
- The Kast ledger has SHA-256 `12ac4e51…`.

### Both primary bars pass

| Measure | Graded cases | Exact complete | Wrong complete | Not complete | 95% upper bound on wrong |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1. Kast scoped to `core/core` | 673 | 671 | **0** | 2 | 0.445% |
| 2. Kast unscoped, inside the compiled scope | 673 | 659 | **0** | 14 | 0.454% |

- 468 of the 671 exact answers have at least one use. They hold 2,718 uses in `core/core`.
- The 659 exact unscoped answers hold 2,782 uses inside the compiled scope. 139 of these, in 50
  declarations, are in the other 13 modules of the compiled scope.
- The 3 probes that did not compile (`HmacSha256`) are not graded. For all three, Kast gives a complete answer
  with no use.

### Where Kast declines

Scoped to `core/core`, Kast declined 2 cases: the companion `invoke` of `ZipkinTraces` (COMPLETION_UNPROVEN)
and `remove` in a local class of `RequestContextsTest` (NO_DECLARATION).

Unscoped, Kast declined 14 cases: 10 COMPLETION_UNPROVEN, 3 timeouts at 600 s and 1 NO_DECLARATION.

- COMPLETION_UNPROVEN: `RequestContext.get`, the companion `invoke` of `ZipkinTraces`, three `toString`
  overrides (`Status`, `Cookie`, `lensFailure`) and five shared-name `map` functions (`body.kt`, `lensSpec.kt`
  three times, `path.kt`).
- Timeouts: `Uri.compareTo`, `extractInject.get` and the `iterator` of `lens.kt`.
- NO_DECLARATION: the same `remove`.

Text search [misses uses in 11 cases](#text-search-finds-a-different-set-on-two-cases-of-three). Kast scoped to
`core/core` is exact and complete on 10 of them, and unscoped on 8.

### Cost of each answer

| Source | Median | 95th percentile | Slowest |
| --- | ---: | ---: | ---: |
| Kast scoped to `core/core` | 0.50 s | 1.21 s | 28 s |
| Kast unscoped | 0.52 s | 4.20 s | 600 s, the timeout (3 cases) |

The times are from a cloud container with 4 processors and 16 GB of memory, with 2 queries at a time and a
running Host. The first query, which imports and indexes the workspace, took 8 minutes. It is not in the ledger.

The unscoped answers name uses in 216 modules. 5,018 of their sites, in 164 declarations, are outside the
compiled scope. This run does not grade them.

### Deviations from the plan

- The inventory was built in a new checkout of the same revision, with Temurin 21.0.13.1. Its rows give the same
  676 case IDs as the frozen probes.
- Maven Central limited requests from this container. A Gradle init script outside the checkout read the same
  artifacts from Google's mirror of Maven Central, for the build and for the Kast import.
- `ask` ran once, with 2 jobs and the 600 s timeout.

### What this shows, and what it does not

- On http4k `core/core` at `3200e873`, each complete answer of Kast 0.0.5825 was the compiler's own set of
  resolved uses, inside the scope that the compiler saw: 671 scoped and 659 unscoped.
- This is one workspace. It is not a bound for other repositories. A held-out bound is
  [#1707](https://github.com/amichne/kast/issues/1707). No workflow runs this oracle yet
  ([#1708](https://github.com/amichne/kast/issues/1708)).
- Kast and kotlinc share the K2 frontend. The bytecode oracle is the check that does not.

## The frozen probes, 14 December 2026

The probes are in [`cases/compiler-http4k-core.json`](cases/compiler-http4k-core.json), digest `8aefa1c1…`, with a
compiled scope of 355 files whose contents have SHA-256 `710909b8…`. `report` grades any later Kast ledger against
that file without compiling again. It refuses a checkout at another revision, with tracked changes, or with any
other byte in the scope's sources. The results in this section do not depend on the Kast build.

- 673 probes compiled. 3 did not compile, because `HmacSha256.hash` (twice) and `HmacSha256.hmacSHA256` already
  carry `@Deprecated`, and a second one is not allowed. They are not graded.
- 21 compiler warnings point after `::`. They are set aside, as the recipe leaves out callable references.
  kotlinc gave no warning on an import.
- With a warm Gradle daemon, a probe took 5.3 s at the median and 7.5 s at the 95th percentile.
- 2 probes failed because the kernel killed the Gradle daemon for lack of memory while the Kast Host ran. Kast was
  stopped for the rest of the probes, and these 2 probes were run again. Both compiled.

### The bytecode oracle agrees with the compiler everywhere

The corrected bytecode inventory is equal to the compiler's set in `core/core` for all 673 graded cases.
So no disagreement needed adjudication. The two oracles have different failure modes (one reads compiled
classes, one reads the frontend's resolution), so this also checks the 14 December corrections.

### Validity check

The 20 cases of seed 20261214 gave the same uses without incremental compilation, 20 of 20. Median probe time
was 12.9 s without incremental compilation and 5.3 s with it.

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
  object. No name search can find these.
