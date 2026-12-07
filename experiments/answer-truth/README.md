# Answer-truth suite

This suite asks Kast fixed questions and compares each answer with expected values that never came from Kast.
It runs without a model. [The value plan](../../docs/value-plan.md) defines its gates, A to D.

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

`KAST_RECIPE_KAST` selects the `kast` executable the recipe calls; the default is `kast` on `PATH`.
The `affected` and `build` commands edit the checkout and restore it with `git checkout`. They refuse a dirty checkout.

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

Runs `a1` to `a5` came before some of these corrections. They are development evidence, not a baseline.

## Results

Kast 0.0.490897, a local product built from `c7c29e4628`, with the recipe at `9361977852`.
It is not release-qualified.

| Gate | Bar | Result | Run |
| --- | --- | --- | --- |
| A | 0 WRONG_COMPLETE, at least 95% EXACT_COMPLETE, at most 10 min | 0 wrong, 193 of 200 (96.5%), 3 min 12 s | `a7` |
| B correctness | 0 WRONG_COMPLETE, at least 90% exact on 30 diffs | 0 wrong, 30 of 30 | `b4` |
| B timing | at most 10 s for 20 declarations | 13.1 s | `b4` |
| D | report arm +30 points, exact McNemar p < 0.05 | 11 of 20 against 5 of 20, +30 points, p = 0.070 | `d2` |

Gate A's 7 rejections are all `COMPLETION_UNPROVEN`: `iterator` operators (2), a qualified declaration listing
from an unselectable enum entry (1), `ZipkinTraces.invoke` on a companion (1), `equals` (1), a refinement limit (1)
and a test clock's `getZone` (1). None is a wrong answer.

Gate B misses its timing bar because the host answers concurrent queries one at a time, about 0.3 s each.
The 20-declaration diff touches 15 files: 15 declaration listings, 20 use queries and their page reads.
Recipe work is no longer the cost: one awk pass now places every use site.

Each fix below was found by these gates and landed before the final runs:

- A label such as `this@build` named its function as a use (run `a4`, 2 WRONG_COMPLETE).
- An object literal entered the declaration universe, and an anonymous object's member property had no identity.
- `--jq` refused a qualified document, though its rows are proven.
- An operator call on a named object, such as `ServerFilters.ApiKeyAuth { true }`, was qualified whenever any
  source generic delegate existed.
- `source read` rejected a primary-constructor property's ref, which rejected 8 of 200 cases.

### Gate D

`gpt-6.1-terra` at low effort reviewed each of the 20 cases once per arm through Codex. The plan leaves the review
model as an owner decision, so this choice is provisional.

- Run `d1` is void. Its edit gave `strict` a default of `false` that no body read, so the omitted call was no defect,
  and the reviews said so.
- Run `d2` uses a default that throws. Scored by finding location alone, 2 report reviews and 1 plain review named the
  omitted `file:line`. Most reviews anchor the defect at the changed declaration and name the broken call in their text,
  such as "the unchanged call at ClientFiltersTest.kt:379". The scorer now also counts a `File.kt:line` in the text,
  for both arms. This rule was set after `d2` was seen. Under it the report arm found 11 and the plain arm 5, with 7
  discordant pairs against 1. The difference meets the 30-point bar. The p-value of 0.070 misses 0.05, so gate D fails.

The run does not settle the hypothesis, for three reasons:

- **One correct finding is false.** The cases update call sites in `core/core` only. Calls in other http4k modules also
  omit `strict`, and reviews in both arms report them.
- **Naming by function is not counted.** Both arms often name the omitted call by its function, such as
  `MemoryBody.text` for `http.kt:71`. A scorer that accepts this needs an enclosing-declaration map fixed before a run.
- **The throwing default makes the break obvious.** It invites a reviewer to search for callers. The plan's parameter
  swap leaves no such signal, and http4k core has only 2 functions that allow it.

A decisive rerun needs a case design and scorer fixed before any episode runs: a single-module workspace or edits
that update every call site outside the one omitted, a silent edit, scoring by location or enclosing declaration, and
enough cases for power. With 7 discordant pairs to 1, the test needs about 8 to 1 to reach p < 0.05.

