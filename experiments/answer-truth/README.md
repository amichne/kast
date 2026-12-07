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
python3 review_placement.py report --ledger LEDGER.jsonl
```

`KAST_RECIPE_KAST` selects the `kast` executable the recipe calls; the default is `kast` on `PATH`.
The `affected` and `build` commands edit the checkout and restore it with `git checkout`. They refuse a dirty checkout.

## Cases

- **Gate A.** 200 functions in four strata of 50: no call sites, one to five, six or more, and names that three or more declarations share.
  The inventory leaves out what the bytecode cannot attribute to one source declaration. `Exclusion` in `answer_truth.py` lists each reason.
- **Gate B.** Each diff inserts one comment line into the body of one case function, which leaves the bytecode unchanged.
  Thirty single diffs, plus one diff of 20 functions for the timing bar.
- **Gate D.** Each case adds `strict: Boolean = false` to a function and passes `strict = true` at every call site but one in another file.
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
