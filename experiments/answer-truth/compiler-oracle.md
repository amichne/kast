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

## Results on preview build 0.0.6035, 27 December 2026

Kast answers every graded case. This is the first build that has
[the answer for members of local classes](https://github.com/amichne/kast/pull/1941), from main commit
`e29d48ca2156c9572ec903cf80ea8fdd27d879ef`. The build record has SHA-256 `3aa8415d…`.

| Measure | Graded cases | Exact complete | Wrong complete | Not complete | 95% upper bound on wrong |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1. Kast scoped to `core/core` | 673 | 673 | **0** | 0 | 0.444% |
| 2. Kast unscoped, inside the compiled scope | 673 | 673 | **0** | 0 | 0.444% |

- The new exact answer is `remove` in the local class of `RequestContextsTest`: a complete list with no use. The other 672 answers have
  the same grade as with 1.0.0.
- The cases are the same: digest `8aefa1c1…`, 355 scope files with contents `710909b8…`, and the generated source is present.
- GitHub Actions ran [the check](https://github.com/amichne/kast/actions/runs/52064393161) on `ubuntu-24.04`, so the
  [times of 1.0.0](#cost-of-each-answer) do not apply to it.

## Results on Kast 1.0.0, 26 December 2026

This run grades Kast 1.0.0 against [the frozen probes](#the-frozen-probes-14-december-2026).
[Closure oracle](closure-oracle.md) grades the other lists of the same build.

- Build: Kast 1.0.0, which reports 0.0.5999, from main commit `c939fd01b466ec56b8270b27616f7245efcaf605`, public
  contract 24. Installed with `bash install.sh --version 1.0.0` on Linux x86-64.
- Digests (SHA-256): build record `20d2b0a0…`, bundle `142da832…`, runtime `515b7115…`, qualification `27e92fbb…`.
  The recipe is the `kast-recipe` of the installed bundle.
- Cases: [`cases/compiler-http4k-core.json`](cases/compiler-http4k-core.json), digest `8aefa1c1…`. `report`
  accepted the checkout: the same revision, no tracked change, and 355 scope files with contents `710909b8…`.
- The Kast ledger has SHA-256 `cee3675a…`.

### Both primary bars pass

| Measure | Graded cases | Exact complete | Wrong complete | Not complete | 95% upper bound on wrong |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1. Kast scoped to `core/core` | 673 | 672 | **0** | 1 | 0.445% |
| 2. Kast unscoped, inside the compiled scope | 673 | 672 | **0** | 1 | 0.445% |

- 469 of the 672 exact answers have at least one use. They hold 2,726 uses in `core/core`.
- The 672 exact unscoped answers hold 2,868 uses inside the compiled scope. 142 of these, in 52
  declarations, are in the other 13 modules of the compiled scope.
- The 3 probes that did not compile (`HmacSha256`) are not graded. For all three, Kast gives a complete answer
  with no use.

### Where Kast declines

With and without a scope, Kast declined 1 case: `remove` in a local class of `RequestContextsTest` (NO_DECLARATION).
No query reached the timeout of 600 s.

**Generated source decides 21 of the unscoped answers.** The `connect` and `ai` modules of http4k call functions that its
build generates with KSP. In a checkout without that source, those calls do not resolve. A call that does not resolve can be a use, so
Kast then leaves 21 more answers open (COMPLETION_UNPROVEN) and names the lines: 651 exact, 0 wrong and 22 not complete. The
checkout of this run holds the generated source, as a checkout that someone has built does.

Text search [misses uses in 11 cases](#text-search-finds-a-different-set-on-two-cases-of-three). Kast scoped to
`core/core` is exact and complete on all 11, and so is Kast without a scope.

### Cost of each answer

| Source | Median | 95th percentile | Slowest |
| --- | ---: | ---: | ---: |
| Kast scoped to `core/core` | 0.45 s | 1.07 s | 5.0 s |
| Kast unscoped | 0.46 s | 9.43 s | 64 s |

The times are from a cloud container with 4 processors and 16 GB of memory, with 2 queries at a time and a
running Host. The first query, which imports and indexes the workspace, took 4 minutes 10 seconds with a warm Gradle
cache. It is not in the ledger.

### Deviations from the plan

- The inventory was built in a new checkout of the same revision, with Temurin 21.0.13.1. Its rows give the same
  676 case IDs as the frozen probes.
- Maven Central limited requests from this container. A Gradle init script outside the checkout read the same
  artifacts from Google's mirror of Maven Central, for the build and for the Kast import.
- `ask` ran twice, with 2 jobs and the 600 s timeout, and gave each case the same grade both times. The ledger and the times are from
  the second run, on a machine with no other work.

### What this shows

On http4k `core/core` at `3200e873`, each complete answer of Kast 1.0.0 was the compiler's own set of resolved
uses, inside the scope that the compiler saw: 672 scoped and 672 unscoped. Kast and kotlinc share the K2 frontend. The
bytecode oracle does not, and it gives the same sets.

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
- In `core/core` alone, the search is exact for 234 of the 673 declarations. It returns 24,456 extra lines, 90% of its
  27,136 lines, and it misses the same 46 uses.
- The 46 missed uses are in 11 cases. The source line does not contain the name: `store[target]` calls
  `get`, `it + ("name" to …)` calls `plus`, `ZipkinTraces(updated, it)` calls the `invoke` of a companion
  object. No name search can find these.
