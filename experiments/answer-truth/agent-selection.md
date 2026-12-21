# Can an agent predict which Kotlin tests will fail?

**Kast did not improve exact test selection on these 20 changes.** Sol found every file with source
alone. Sol missed one set with optional Kast. Luna got 15 changes right in each arm. All four
groups would have exposed every change that caused a failure, but they would have seen different
subsets of the failures. That matters if the goal is to find *all* affected tests.

For a caller migration, start with a scoped lookup. To choose tests, also follow indirect calls and
shared setup. Confirm the prediction by running tests when possible. A proof about direct uses cannot
establish what executes. The [review study](agent-review.md) illustrates the difference.

## First submissions on 20 December 2026

Arrows compare **source → optional Kast**. Each change has one fresh participant per arm and runner.
A correct selection includes all failing files and no other files. Detection requires at least one.
The [paired analysis](agent-selection-plan.md#comparison) uses exact selections per change.

| Runner | Exact selections / 20 | Detected / 17 | Correct empty sets / 3 | Missed files | Extra files |
| --- | ---: | ---: | ---: | ---: | ---: |
| Sol 6.2 low | 20 → 19 | 17 → 17 | 3 → 3 | 0 → 4 | 0 → 0 |
| Luna 6 high | 15 → 15 | 17 → 17 | 3 → 3 | 11 → 18 | 4 → 0 |

The next table counts changes where only one arm got the exact set. Ties include cases both missed.
The two-sided exact McNemar test uses the discordant pairs. Holm adjustment covers the two runners.
Several changes share tests and helpers. With at most four discordant pairs per runner,
we cannot tell whether one workflow reliably outperforms the other.

| Runner | Source only | Kast only | Ties | Two-sided p | Holm-adjusted p |
| --- | ---: | ---: | ---: | ---: | ---: |
| Sol 6.2 low | 1 | 0 | 19 | 1 | 1 |
| Luna 6 high | 2 | 2 | 16 | 1 | 1 |

### What a selection would run

Across all 20 changes, running the complete suite each time requires 10,800 test executions.
Selecting just the failing files requires 930 and covers all 578 failures. These are projections
from [per-file counts](agent-navigation/selection-files.tsv) in the full suite. They assume that
subsets behave the same. We did not time subset runs.

| Runner | Tests selected / 10,800 | Failures covered / 578 | Failures missed |
| --- | ---: | ---: | ---: |
| Sol 6.2 low | 930 → 909 | 578 → 572 | 0 → 6 |
| Luna 6 high | 888 → 814 | 555 → 509 | 23 → 69 |

* On `hashCode`, Sol with source selected all 13 files. The Kast arm selected nine and missed six
  failures in the other four. Both Luna arms missed those files and one more.
* On `matches`, Luna with source added four unrelated files. The Kast arm gave the exact set.
  On `start`, Luna with source selected all 25 files. With Kast it missed three, including
  `ReviewedValueTransferTest.kt`, which alone accounted for six failures.

### How much text the agents received

| Runner | Used Kast / 20 | Successful semantic commands / attempts | Inspections | Inspection output tokens | Less output with Kast / 20 |
| --- | ---: | ---: | ---: | ---: | ---: |
| Sol 6.2 low | 19 | 30 / 31 | 218 → 266 | 491,760 → 538,965 | 12 |
| Luna 6 high | 20 | 34 / 39 | 167 → 211 | 498,101 → 293,088 | 17 |

Sol received 9.6% more text in total with optional Kast despite smaller outputs on 12 changes.
On `admits`, it received 62,150 → 124,027 tokens and both answers were exact. Luna received 41.2%
less text overall with Kast but missed 46 more failures. On `start` the output fell from 105,223 to
9,361 tokens alongside the three missed files. Both runners made more inspections with Kast.
These figures count returned text in `o200k_base` tokens [with the review exclusions](agent-review.md#tool-use-and-returned-text).
Adding task prompts and answers changes the totals to 9.7% more for Sol and 40.4% less for Luna.
They cannot establish a change in billed tokens, time or cost.

### A failed lookup counts

On `select01`, the first case, both Kast agents attempted a lookup. Each received exit 4
(`CONFIGURATION_CONFLICT`). Warm-up had used the resolved JDK path and explicit Gradle directories.
The participant processes passed a symlink and different Gradle settings. A separate query reproduced
the rejection. Sending the original paths through the participant interface restored a complete
answer on the same Host. A preflight check now uses that environment. No participant was replaced.

Both Sol agents found the two files. Luna found one file using source and both in the Kast arm.
That particular win cannot be attributed to semantic results. Neither Kast agent received any.

The [first-pass records](agent-navigation/selection.tsv) include unsuccessful attempts. As a
sensitivity check only, leaving out the entire first change in both models gives Sol **19 → 18**
and Luna **15 → 14** exact selections out of 19. Both adjusted p-values remain 1. Excluding
sessions based on whether a model chose a successful command would break the paired comparison.

### One lookup compared with an agent

After the last submission we applied two fixed rules to the clean checkout. All 20 `kast uses`
queries completed with no gaps in the requested scope. One callable reference in production did
not affect the test files. [Every lookup](agent-navigation/selection-retrieval.tsv) counts, even
when it returned no test files.

| Rule | Exact / 20 | Detected / 17 | Missed files | Extra files | Tests selected | Failures covered / 578 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Text matching the name followed by `(` | 3 | 12 | 95 | 110 | 913 | 275 |
| Test files with direct Kast uses | 8 | 10 | 137 | 1 | 162 | 131 |

For example, the `admits` lookup found no direct uses in test files. There were failures in **41**
files, all correctly identified by all four agents in the first pass. The `fromSegments` query
returned seven test files for a change that affected 46. A complete answer about direct calls can be
a poor way to select tests. Both agent workflows exceeded both mechanical rules on exact sets
and detection. These comparisons do not isolate the effect of giving an agent Kast.

### Repeat with guidance about shared test setup

In the first pass, `ValueAccessPath.fromSegments` failed 206 tests in 46 files. Sol selected
all of them in both arms. Luna missed two files with source and eight with Kast. The latter eight
accounted for 39 failures. In both JUnit runs, all 39 traces led from the constructor at
`ReviewedValueFixture.kt:31` through `flowPath` at `ValueSourceFlowOracleTest.kt:347`
to the changed function. That gave us a concrete instruction to try.

Before any repeat, the [follow-up plan](agent-selection-plan.md#following-fixture-construction)
selected **all six changes affecting five or more files**. Both arms got the same new advice about
tracing setup, helpers, property initializers and fixture constructors. They got no test names or
hints about the filter. The [24 new submissions](agent-navigation/fixtures.tsv) use distinct
`selectF` identifiers. The data below pair the first prompt with the fixture guidance, within the
same runner and arm. Read each cell as **first → repeat**.

| Runner | Tools | Exact / 6 | Missing | Extra | Tests selected | Failures covered / 532 | Output tokens |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Sol 6.2 low | Source | 6 → 5 | 0 → 4 | 0 → 0 | 838 → 817 | 532 → 526 | 276,734 → 301,459 |
| Sol 6.2 low | Optional Kast | 5 → 5 | 4 → 4 | 0 → 0 | 817 → 817 | 526 → 526 | 349,435 → 296,748 |
| Luna 6 high | Source | 3 → 1 | 10 → 14 | 0 → 0 | 779 → 757 | 510 → 483 | 283,300 → 212,186 |
| Luna 6 high | Optional Kast | 1 → 2 | 18 → 70 | 0 → 1 | 722 → 442 | 463 → 312 | 140,411 → 170,542 |

On the repeat, Sol missed the same four `hashCode` files in both arms and got the other five sets
right. Luna with Kast got `start` and `withExecution` right, up from one exact set. But its selections
covered **151 fewer failures**. It omitted 26 files for `fromSegments` and 35 for `admits`. All
sessions still picked at least one failing file. These results argue against using a reminder
about fixtures as a substitute for running the suite.

Both runners used Kast on all six assignments in that arm on each pass. Sol had 12 successful
semantic commands in 12 attempts on each pass. Luna had 14/15 then 9/10. In source and Kast
order, Sol made 141 and 159 inspections originally, then 133 and 162. Luna made 62 and 93, then
93 and 95. The repeat kept the same timing rule. The only timing reminder across the two
test selection studies went to the original `select06` Luna Kast session, asking it to submit
from the evidence already collected.

These six changes account for 532 of the original 578 failures. The selection depends on the
JUnit results. The advice followed a review of an earlier mistake and new agents answered the same
questions. A difference can also reflect session variation. We report the repeat separately, without
a new significance test or combining the two passes.

## What the answers mean

Use the [locked plan](agent-selection-plan.md) and the [20 declarations](agent-navigation/selection-targets.tsv).
This is a test selection task on the Kast repository. It is separate from the
[http4k migration plans](agent-review.md). The question names one exact Kotlin function.
The agent predicts which test files contain a test that will fail if that function always
throws on entry. It cannot compile or run the tests. An answer can include no files.

Participants used the official [Kast 0.0.5696](https://github.com/amichne/kast/commit/eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d)
with a shared warm Host. Only the task prompt included local guidance. The installed build did
not include the proposed skill and CLI edits.

The source arm can inspect `kotlin/engine/relation/contract/src`. The other arm also has optional
Kast with one example of `kast uses`. The example identifies the module and tells the agent to check
source for gaps. Both arms get the same advice about helper calls, indirect execution and test files.
There is no ready-made shortlist. The first answer stands. The [records](agent-navigation/selection.tsv)
identify the assigned runner, effort, arm, product, checkout, inspection receipts and submission.

A file counts once per change, even if several tests in that file fail. We map class names to
the Kotlin files that declare them. For example, `ValueFlowStepContractTest` is declared in
`ValueSiteContractTest.kt`. A list of failing class names with `.kt` appended can be wrong.
A missed file is distinct from missing the fault entirely. If the agent selected just one of two
failing files, running its selection would still expose the change.

The tests at the pinned main commit supplied the [answers](agent-navigation/selection-failures.tsv).
The original build passed all 540 tests across 111 files. The same tests passed in a separate build
with all the guards inactive. For each trial one guard threw an `AssertionError` on entry. The Gradle
test tasks used a fresh JVM per trial with the module test runtime classpath and JUnit Platform.
The grader compared the exact set of executed methods and the exact set of failures on both runs.
It never used the tool answer. This challenge tests reachability of injected faults in one module,
including indirect calls. It cannot estimate the success rate of historical repairs.

## Verify or repeat

Use Python 3.12, Git and a full clean checkout of Kast at
`eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d` in `$ROOT/kast-target`.
Use an absolute path for ROOT outside the repository. From `experiments/answer-truth`,
the first command checks the checkout and text screen before regrading saved submissions.
The second prints the task for one agent. Neither command runs Gradle.

```sh
python3 agent_selection.py --checkout "$ROOT/kast-target"
python3 agent_selection.py --prompt select01 kast
python3 -m unittest test_agent_selection
```

### Rebuild the test answers

Only run the upstream Gradle build in a trusted checkout. The following uses JDK 25 and the pinned
wrapper. It uses the ordinary `:relation:contract:test` task for every run. The recorded run batched
the guarded trials as separate Gradle Test tasks using the same test classes and runtime classpath.
The recorded guarded forks used `-XX:TieredStopAtLevel=1` and `-XX:ActiveProcessorCount=2`.

```sh
set -eu
work="$ROOT/selection-grader"
reports="$ROOT/reports"
git clone --quiet --local --no-hardlinks "$ROOT/kast-target" "$work"
git -C "$work" checkout --detach eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d
python3 agent_selection.py --checkout "$ROOT/kast-target" --diff > "$ROOT/guards.diff"
run_trial() {
    label=$1
    mkdir -p "$reports"
    mkdir "$reports/$label"
    status=0
    (cd "$work" && KAST_TRIAL="${label%-repeat}" ./gradlew --max-workers=2 \
        :relation:contract:test --rerun) > "$reports/$label.log" 2>&1 || status=$?
    if [ "$status" != 0 ]; then
        grep -q '^> Task :relation:contract:test FAILED' "$reports/$label.log" || exit 1
        grep -q 'There were failing tests' "$reports/$label.log" || exit 1
    fi
    cp "$work"/kotlin/engine/relation/contract/build/test-results/test/TEST-*.xml "$reports/$label/"
}
run_trial baseline
git -C "$work" apply --check "$ROOT/guards.diff"
git -C "$work" apply "$ROOT/guards.diff"
run_trial off
for name in $(cut -f1 agent-navigation/selection-targets.tsv); do
    run_trial "$name"
    run_trial "$name-repeat"
done
python3 agent_selection.py --checkout "$ROOT/kast-target" --reports "$reports" > "$ROOT/answers.tsv"
diff -u agent-navigation/selection-failures.tsv "$ROOT/answers.tsv"
python3 agent_selection.py --checkout "$ROOT/kast-target" --file-counts "$reports" > "$ROOT/files.tsv"
diff -u agent-navigation/selection-files.tsv "$ROOT/files.tsv"
```

### New agent sessions

Follow the [navigation session setup](agent-navigation.md#regrade-and-repeat), with a separate
`$ROOT/runs/select01-sol-source` directory and an equivalent one for each other assignment. Keep
the checkout in `$ROOT/kast-target` and JDK 25 in `$ROOT/jdk25`. Warm that checkout before the run.
Use the canonical JDK path for both `JAVA_HOME`
and `KAST_GRADLE_JAVA_HOME`. When using custom Gradle directories, symlink `$ROOT/gradle-home`
and `$ROOT/gradle-cache` to the original `GRADLE_USER_HOME` and read-only `GRADLE_RO_DEP_CACHE`
respectively. Warm the Host with the resolved paths. The launcher resolves these symlinks.
Prepare each group of four with
`python3 agent_batch.py select01 --verify-host --root "$ROOT" --kast-checkout "$KAST_CHECKOUT"`,
substituting the packet name. Use `agent_selection.py --prompt` to inspect just one task.
The last field of the version record is the revision of `kast-target`. The Kast installation must match the latest main at the time of the run.
Give each agent only its task and own absolute `look` path. Collect the 80 first submissions with
the same locked tokenizer as the review study.

```sh
python3 agent_navigation.py --record "$ROOT"/runs/select??-* > "$ROOT/selection.tsv"
python3 agent_selection.py --checkout "$ROOT/kast-target" --records "$ROOT/selection.tsv"
```

### Reproduce the fixture repeat

To collect new sessions, use the same setup as the first study, replacing `select06` with
`selectF06` and likewise for 07, 09, 14, 16 and 20. Regrade the repeat in isolation.

```sh
python3 agent_selection.py --prompt selectF06 kast
python3 agent_navigation.py --record "$ROOT"/runs/selectF??-* > "$ROOT/fixtures.tsv"
python3 agent_selection.py --checkout "$ROOT/kast-target" --fixtures --records "$ROOT/fixtures.tsv"
```

### Compare with a direct lookup

The two [mechanical comparisons](agent-selection-plan.md#two-retrieval-comparisons) run **after**
the agents. Each method predicts from the clean source. One takes test files with a matching name
and opening parenthesis. The other takes only the Kotlin test paths returned by a complete scoped
`kast uses` query. Both include helper files under `src/test`. Neither tries to trace through a caller.
The agent arm could see source and choose additional queries.

The first command below scores the [saved lists](agent-navigation/selection-retrieval.tsv)
without a live workspace. Each row has the case, build, exit code and two file sets.
A dash means no files and a question mark means no proven answer. The other commands run the
first lookup, widen to all 20 without repeating saved responses, then check the projection from
the raw outputs. Use the same checkout, Gradle paths and verified installation as for the agents.
Use a fresh folder for another run.

```sh
python3 agent_retrieval.py
python3 agent_retrieval.py --checkout "$ROOT/kast-target" --kast-checkout "$KAST_CHECKOUT" \
    --capture "$ROOT/direct" --first
python3 agent_retrieval.py --checkout "$ROOT/kast-target" --kast-checkout "$KAST_CHECKOUT" \
    --capture "$ROOT/direct" > "$ROOT/retrieval.tsv"
python3 agent_retrieval.py --checkout "$ROOT/kast-target" --replay "$ROOT/direct" > "$ROOT/replay.tsv"
cmp "$ROOT/retrieval.tsv" "$ROOT/replay.tsv"
python3 agent_retrieval.py --records "$ROOT/retrieval.tsv"
```
