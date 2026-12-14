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
