# Answer-truth suite

[Agent productivity and cost](agent-productivity.md) compares time to a complete CI plan,
model spend for the same verified work and the effect of accepting small errors.

This suite asks Kast fixed questions and compares each answer with expected values that never came from Kast.
The retrieval checks run without a model. [Cases](#cases) describes gates A, B and D.

Start with [the evaluation corpus](corpus.md). It states what each instrument can show, how to admit a task, and which
agent studies were removed because source search was sufficient.
[Wide change sets](corpus.md#wide-change-sets) ask for every caller of every function in one file. Haiku 5.5 and Sonnet 5.6 have run them.
[Name frequency](name-frequency.md) is the headline test: it compares the cost of a complete caller list when the names are rare or common.
[Name frequency on Konsist](name-frequency-konsist.md) repeats it in a repository that Kast development did not use. Kast cost less there for both models.

[Cost per verified batch](productivity.md) charges every attempt to the work the agent got right.
It also compares spending when both agents delivered every requested list.

[KotlinPoet CI plans](ci-routes-results.md) compare exact test lists with a shortest call path for every test.
In the first pass, 17 pairs had two submissions. Agents with Kast delivered 14 exact plans against five with source
and took 59% less time, including the queries and one startup. The report also counts the missing submission.
In the [reverse order](ci-routes-results.md#did-the-gain-repeat), all 18 pairs submitted. Kast delivered
16 exact plans against four with 63.5% less time.

[Package reviews](package-review.md) ask an agent to inventory ten changes at a time.
Promptfoo checks the submitted files against the compiler, including implicit calls and overloads.

[Java overload migrations](overloads.md) and [Kotlin builder migrations](builders.md) require
compiled consumer patches. [Test selection](test-impact.md) asks which tests reach each change.
[CI call paths](ci-routes.md) require the exact call sites that justify running each test.
The same task has separate checks on [Gson and Commons Lang](java-routes.md)
and [http4k core](core-routes.md).

[The output comparison](output-comparison.md) measures the lines a name search misses or adds across six JVM workspaces.
It also checks overload selection, shared callers, walks, value paths, diff reviews and rules.

[The tool suites](tool-suites.md) use Promptfoo to compare agents with and without Kast on what its newest commands answer.

[Closure cases](#closure-cases) check each claim that a list is complete, on small projects that you can read in one sitting.

[Paired navigation](navigation.md) uses Promptfoo to compare source search and Kast on the same declarations.
It also stages a separate, opt-in comparison of agent answers given each shortlist.
An optional third arm asks a language server, such as JetBrains' Kotlin LSP, for references on the same declarations.

The expected values come from [`callsite_oracle.py`](../natural-tasks/callsite_oracle.py), which reads `javap` output of one build.
The case lists come from the same bytecode, with seed `20261207`, and are frozen with a SHA-256 digest.

## Workspace

http4k at `3200e87303028fd098792f49eca11711aa678037`, module `core/core` (`http4k-core`).
Build it once with `./gradlew :http4k-core:testClasses :http4k-core:compileTestJava`.
The main, test and test-fixture source sets and the Java test classes all count.

## Commands

```sh
python3 answer_truth.py inventory --checkout CHECKOUT --module-dir core/core --kotlin-module http4k-core \
    --source-set main --source-set test --source-set testFixtures \
    --repository https://github.com/http4k/http4k --revision REVISION --out INVENTORY.json
python3 answer_truth.py sample --inventory INVENTORY.json --seed 20261207 --per-stratum 50 --out cases/http4k-core.json
python3 answer_truth.py run --cases cases/http4k-core.json --checkout CHECKOUT --out LEDGER.jsonl   # gate A
python3 answer_truth.py report --ledger LEDGER.jsonl
python3 answer_truth.py affected --cases cases/http4k-core.json --checkout CHECKOUT --out LEDGER.jsonl   # gate B
python3 answer_truth.py affected-report --ledger LEDGER.jsonl
python3 review_placement.py build --inventory INVENTORY.json --checkout CHECKOUT --out cases/review-http4k-core.json
python3 review_placement.py run --cases cases/review-http4k-core.json --checkout CHECKOUT --model MODEL \
    --episodes EPISODES --out LEDGER.jsonl   # gate D
python3 review_placement.py report --ledger LEDGER.jsonl --cases cases/review-http4k-core.json
```

The stored review cases predate the completeness object of `kast affected`, and their digests are preregistered.
`run` refuses them with `CASES_OLD_SHAPE`: run them at the revision that built them, or build the cases again.

[The closure oracle](closure-oracle.md#commands) has its own commands.

[The compiler oracle](compiler-oracle.md) grades the same call-site answers by the Kotlin compiler's own warnings:

```sh
T=:http4k-core:compile; S="--task ${T}Kotlin --task ${T}TestFixturesKotlin --task ${T}TestKotlin --task ${T}TestJava"
python3 compiler_oracle.py ask --inventory INVENTORY.json --checkout CHECKOUT --out KAST.jsonl
python3 compiler_oracle.py probe --inventory INVENTORY.json --checkout CHECKOUT $S \
    --init-script compiler-oracle-javac-lint.gradle --out COMPILER.jsonl
python3 compiler_oracle.py freeze --inventory INVENTORY.json --checkout CHECKOUT --compiler COMPILER.jsonl $S \
    --scope core/core/src/main/ ... --out cases/compiler-http4k-core.json
python3 compiler_oracle.py report --inventory INVENTORY.json --checkout CHECKOUT \
    --frozen cases/compiler-http4k-core.json --kast KAST.jsonl --out ROWS.json
```

`KAST_RECIPE_KAST` selects the `kast` executable the recipe calls; the default is `kast` on `PATH`.
The `affected` and `build` commands edit the checkout and restore it with `git checkout`. They refuse a dirty checkout.

## Closure cases

[`fixtures/closure`](../../fixtures/closure) holds three Gradle projects: Kotlin and Java modules; a build with compiler plugins,
Kotlin Multiplatform, Lombok, Groovy and Scala source and an included build; and an Android build with flavors, tests and a
multiplatform module. A comment such as `//#charge-first` names its line.
[`closure-cases.json`](closure-cases.json) holds one Kast command for each case and the lines that the answer must hold.
A person reads the expected lines from the source. A claim has a positive case and, where one can exist, an empty case
and a case that Kast must refuse.

```sh
python3 closure_fixture.py prepare --out WORKSPACES    # copy the projects and compile them; needs a JDK and ANDROID_HOME
python3 closure_fixture.py run --workspaces WORKSPACES --kast KAST --out REPORT.json
```

`run` prints the Kast build and the counts for each claim. It exits 1 when one answer differs from its case.
`WRONG_COMPLETE` and `NOT_REFUSED` are the severe verdicts: Kast said that a list is complete when it is not.
With `--fail-on wrong-answer`, an answer that is only not complete does not fail the run.

## Checks in CI

[`answer-truth.yml`](../../.github/workflows/answer-truth.yml) tests published preview builds. It fails when a complete answer is
wrong, and the log and the job summary name each case or declaration.

| Check | Starts | Fails on | Reports |
| --- | --- | --- | --- |
| [Closure cases](#closure-cases) | After each developer release | `WRONG_COMPLETE`, `NOT_REFUSED`, `WRONG_ROWS`, `NO_ANSWER` | `NOT_COMPLETE` |
| [Compiler oracle](compiler-oracle.md) on http4k | Each day | `WRONG_COMPLETE`, `NO_ANSWER` | `NOT_COMPLETE`, against the known list |

- `NO_ANSWER` is a timeout, a Host that did not start, or an output that the program cannot read. It fails, because such a run proves nothing.
- The cases come from the commit of the build. A manual run uses the cases of its own ref:
  `gh workflow run answer-truth.yml -f build=developer-v0.0.N`.
- [`compiler-http4k-core-not-complete.json`](cases/compiler-http4k-core-not-complete.json) lists the declarations that Kast does not
  answer completely. The report names each difference from it. Update the list when a change is intended.
- Each run keeps an artifact for 30 days: the Kast build, the digest of the frozen cases, the counts and each answer that differs.
  A failed run also keeps the Host logs.
- `ghcr.io/amichne/kast-answer-truth-http4k` holds the http4k checkout with its generated sources, its Gradle home and an index of
  its libraries. Kast does not run code generators, so without the generated sources 21 answers stay open. A run makes the image
  again when the preparation, the frozen cases, the JDK or the IDE in Kast changes. Each build imports the project itself.

## Cases

- **Gate A.** 200 functions in four strata of 50: no call sites, one to five, six or more, and names that three or more declarations share.
  The inventory leaves out what the bytecode cannot attribute to one source declaration. `Exclusion` in `answer_truth.py` lists each reason.
- **Gate B.** Each diff inserts one comment line into the body of one case function, which leaves the bytecode unchanged.
  Thirty single diffs, plus one diff of 20 functions for the timing bar.
- **Gate D.** Each case adds `strict: Boolean = error("strict is required")` to a function and passes `strict = true` at
  every call site but one in another file. Every call compiles; the omitted one throws when it runs.
  The plan proposed swapping two parameters of the same type. In http4k core only 2 functions with enough call sites have such a pair.
  Too few functions whose name three declarations share take the edit, so names that two share fill the rest, then unshared names.
  Each case records its `sharing_tier`.

## Oracle corrections

The oracle was corrected where Kast and the bytecode disagreed and the source showed the bytecode reading was wrong.
An oracle error that Kast happens to share stays invisible to this suite.

- A call through a synthetic `access$` accessor is credited to the caller's line.
- A `@JvmStatic` wrapper and a static initializer belong to their declaration.
- A `$default` dispatch is credited to the declaration the call resolves to, not to its override.
- Calls resolve across source sets, and Java class directories are read.
- A class name with spaces parses whole, and SMAP lines no longer widen a declaration's range.
- A callable reference such as `::name` and a compiler forwarder are not calls.
  A forwarder has a one-line body or belongs to a `DefaultImpls` class.
  A source overload with a longer body is a caller even when its call, such as an implicit `invoke` in
  `ApiKeyAuth { ... }`, never spells the name. This added `ServerFilters.kt:236` and `ServerFilters.kt:143`
  to two frozen cases after run `a5`; the case selection did not change.
- `reconcile` undoes line attribution drift: a missing bytecode line that does not name the function,
  paired with a Kast line within three lines that does, is one call seen from two sides. Each report counts these pairs.
- On 14 December 2026, four corrections followed the four wrong complete replies in
  [the navigation rerun](navigation.md#adjudication-of-the-wrong-complete-replies-on-14-december-2026):
  - A compiler forwarder stands for the declaration that it inherits. Examples are a specialized override and a
    generic bridge. A call through `BiDiBodyLens` stops at its forwarder `inject`, at the class header
    `body.kt:35`, but the source call `body.inject(...)` resolves to `LensInjector.inject`. A forwarder must pass
    the call to its own class, a supertype or that type's `DefaultImpls`. A one-line `invoke` whose body calls an
    unrelated object is a caller. The rule now also credits the call that such a body makes.
  - The inventory reads the main classes of the checkout's other built modules. They complete the type hierarchy,
    such as `BiDiWsMessageLens` in `core/realtime-core`. They add no candidate and no call site.
  - When two line-table entries share an offset, the last entry in table order holds the call. The compiler
    writes entries in the order it visits the source. `val LINK = map(` is `header.kt:67`, not `:80`.
  - A line past the end of its file is placed through the class's Kotlin source map when the map names a source
    file of the program. A lambda that a test passes to the inline function `composite` is `BiDiLensSpecTest.kt:341`.
    Other inlined ranges are still not call sites.

  The corrections change 17 of 941 inventory declarations: 105 sites added and 8 removed. Two of the original
  200 cases change by one line each, and `reconcile` already paired both. The frozen case file is unchanged.

## Results

The compiler comparison, the closure comparison, the edits and the closure cases ran on 28 December 2026 on Kast 1.0.2
(build 0.0.6083), main commit `24af03e4`. Gates A and B ran on 26 December 2026 on Kast 1.0.0 (build 0.0.5999), main commit
`c939fd01`. An agent run, gate D, names its own build below.

| Gate | Bar | Result |
| --- | --- | --- |
| A | 0 WRONG_COMPLETE, at least 95% EXACT_COMPLETE, at most 10 min | 0 wrong, 199 of 200 (99.5%), 2 min 16 s |
| B correctness | 0 WRONG_COMPLETE, at least 90% exact on 30 diffs | 0 wrong, 29 of 30 (97%) |
| B timing | at most 10 s for 20 declarations | 5.5 s |
| D, the report | it holds the omitted call | 44 of 44, for the diffs of `d6` |
| D, run `d4`, repeated in `d5` | report arm +30 points, exact McNemar p < 0.05 | 44 of 44 against 24 of 44, +45.5 points, p = 1.9e-6: pass |
| D, run `d6` with Haiku 5.5 | the same | 44 of 44 against 39 of 44, +11.4 points, p = 0.063: fail |

- [The compiler oracle](compiler-oracle.md#results-on-kast-102-28-december-2026) compares uses with kotlinc for 673
  declarations. Kast gives the exact set for all 673 in `core/core`, and for all 673 without a scope in the 14
  compiled modules. Whole-word text search was exact on 234 and 227.
- [The closure oracle](closure-oracle.md) compares callers, callees, implementations, supers, dispatch, absent names and module
  references: 0 wrong of 2,107 complete lists. It also compares 136 edits with Gradle.
- [The closure cases](#closure-cases): 365 of 365 match.

Gate A's 1 rejection is `remove` in a local class (NO_DECLARATION). Kast 1.0.1 and later answer it.

Gate B counts two kinds of row as correct that the bytecode oracle leaves out: a callable reference such as `::name`, and each member
that a changed override overrides.

### Gate D

`gpt-6.1-terra` at low effort reviewed each case once per arm through Codex. The plan leaves the review
model as an owner decision, so this choice is provisional.

Runs `d3` to `d5` used reports from Kast 0.0.490984, a local product built from `92d4f6ed61`.

Run `d3` follows [its pre-registration](gate-d-preregistration.md), fixed before any episode ran. The review is
confined to `core/core`. Naming the declaration that makes the omitted call, with its class or file, counts. All 44
functions that take the edit are cases. The edit still throws, because too few functions allow a silent swap.

All 88 episodes were valid. The report arm found the omitted call in 32 of 44 cases and the plain arm in 23, with 12
discordant pairs against 3. The report helps (p = 0.035), but its 20.5-point gain misses the 30-point bar, so gate
D fails. Under location rules alone the counts are 27 and 19.

The report listed the omitted call in all 44 cases. In each of the report arm's 12 misses, every finding sits at the
changed declaration and says that existing calls now throw, without naming the call. Some name it in a form rule 3
does not accept, such as the receiver class `BiDiLensSpec` for a top-level function in `lensSpec.kt`. They stay
misses: the rules do not change after a run. The plain arm found the call in half the cases, because the throwing
default tells a reviewer to look for callers.

Run `d4` makes the one change to the report's presentation that the plan allows,
[pre-registered](gate-d-preregistration-d4.md) before its episodes. The report arm reads the report as text: one line
per changed declaration, the uses the diff does not edit, and a request to check each listed use and report a broken
one at its own file and line. Cases, plain prompt, scorer and model are d3's, and both arms ran again.

All 88 episodes were valid. The report arm found the omitted call in all 44 cases and the plain arm in 24, with 20
discordant pairs against 0 (p = 1.9e-6). Gate D passes. Under location rules alone the counts are 44 and 18. The
report arm also flagged uses that the change does not break: 14 findings in 5 of the 36 cases whose report lists more
than one use. The plain arm flagged none. Same-run token totals were equal (1.69 million each).

Run `d5` separates d4's two changes, [pre-registered](gate-d-preregistration-d5.md) as a two-by-two of the report's
form, JSON or text, and the closing request to check each listed use. It ran all five conditions on d4's cases:
220 episodes, all valid. The disk filled after 191 of them. The remaining 29 ran with the same settings, and no
recorded episode ran twice.

| Condition | Found | Against `plain` |
| --- | --- | --- |
| `plain` | 23 of 44 | |
| `json` | 33 of 44 | +22.7 points, p = 0.013 |
| `text` | 33 of 44 | +22.7 points, p = 0.013 |
| `json-instructed` | 44 of 44 | +47.7 points, p = 9.5e-7 |
| `text-instructed` | 44 of 44 | +47.7 points, p = 9.5e-7 |

The form does nothing: `json` against `text` has 4 discordant pairs each way (p = 1.0). The request does all of it:
`json` against `json-instructed` gains 11 cases and loses none (p = 0.001), and so does text. Given the request, the
two forms found the same 44 cases. Tokens did not differ. The pre-registered decision follows: a reply should
state what its result means for the task, and its format stays. The d4 gain over d3 came from the request, not
from the text.

Run `d6` repeats the gate with Haiku 5.5 at low effort, [pre-registered](gate-d-preregistration-d6.md) on the same 44
cases with new reports from Kast 0.0.5729. All 132 episodes were valid. Gate D fails for this agent, because it
finds most omitted calls with source search alone. [`gate-d-d6-haiku.tsv`](gate-d-d6-haiku.tsv) records each episode.

| Condition | Found | Against `plain` | Cost at list price | Cost for each case, against `plain` |
| --- | --- | --- | ---: | ---: |
| `plain` | 39 of 44 | | $0.083 | |
| `text` | 44 of 44 | +11.4 points, p = 0.063 | $0.102 | 1.20 times |
| `text-instructed` | 44 of 44 | +11.4 points, p = 0.063 | $0.107 | 1.28 times |

- Two repeats ran on later builds with the same cases. On Kast 0.0.5933, the three conditions found 39, 44 and 44 of 44, at $0.093,
  $0.107 and $0.109. On Kast 1.0.2, they found 43, 43 and 44 of 44, at $0.094, $0.106 and $0.115. In that last run, `text` corrected
  1 miss and caused another one, and `text-instructed` corrected 1 and caused none.
- In `d6`, the report corrected all 5 misses and caused none. In each miss, the review said that the change can break callers, or
  that the parameter has no use, but it did not name the call.
- In `d6`, the request added nothing, because the report alone already found all 44.
- `d5` and `d6` differ in the agent, the harness (Codex or Claude Code) and the Kast build. They do not show which of
  these makes `plain` better.
- The run stopped once, after 15 episodes. The pre-registration holds the amendment.
- The stored case for `urlEncoded` at `KotlinExtensions.kt:52` has an edit that is not valid Kotlin: it changed a second
  declaration as if it were a call. All conditions of `d6` found its omitted call, so it does not change the comparison.

