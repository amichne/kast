# Caller review in a second repository

Luna corrected both caller lists in **32 of 34 packets with Kast and 26 with source tools alone**.
Sol corrected both lists in every packet in both groups. Kast sessions returned less inspection
text in all 34 Luna pairs and 27 of the 34 Sol pairs. The accuracy difference remains uncertain.

This [replication](agent-replication-plan.md) uses Kast's own Kotlin code and the labelled prompt
from the [http4k review](agent-review.md). Every participant got two proposed caller lists and
could choose their own searches. The second group also had optional Kast and a short usage example.
No one got an initial lookup result. Each packet had four fresh sessions. The 136
[first submissions](agent-navigation/replica.tsv) include five Sol sessions with Kast available
that did not invoke it. The agents used Kast 0.0.5696 from main at
[`eb0d30c4c`](https://github.com/amichne/kast/commit/eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d)
on 20 December 2026. The workspace was pinned to that same commit.

The [two-rename study](agent-refactor.md) uses different declarations and lets agents revise after a build.

## Did the corrections work?

The first table shows **source → optional Kast**. A perfect packet requires all missing lines
and all proposed lines that call a different declaration, without extra changes. A false alarm
changes a valid list. There were 34 faulty lists and 34 valid ones.

| Runner | Perfect packets / 34 | Exact lists / 68 | Faults fixed / 34 | False alarms / 34 |
| --- | ---: | ---: | ---: | ---: |
| Sol 6.2 low | 34 → 34 | 68 → 68 | 34 → 34 | 0 → 0 |
| Luna 6 high | 26 → 32 | 60 → 66 | 30 → 32 | 4 → 0 |

| Runner | Source only | Kast only | Ties | Two-sided exact McNemar p | Holm-adjusted p |
| --- | ---: | ---: | ---: | ---: | ---: |
| Sol 6.2 low | 0 | 0 | 34 | 1 | 1 |
| Luna 6 high | 2 | 8 | 24 | 0.109375 | 0.21875 |

The paired tests use whole packets and the adjustment covers both runners. Only ten Luna
packets differed. Sol had no room to improve on the source score. These are synthetic plans
from one Kotlin module with shared files. Keep the two projects and runners separate.

### Applying a review

For each answer a [script](agent_review_patch.py) renamed the 68 declarations and their
selected call sites. It applied the two answers to the proposed lists and held the other
66 lists correct. Every patch also updated the same seven
[callable references](agent-navigation/replica-references.tsv), which the prompt excluded.
The participants submitted corrections. The grader wrote and built the patches.

| Runner | Compiled and passed all 540 tests | Compile error | Could not apply |
| --- | ---: | ---: | ---: |
| Sol 6.2 low | 34 → 34 | 0 → 0 | 0 → 0 |
| Luna 6 high | 26 → 32 | 7 → 0 | 1 → 2 |

All 126 passing submissions produced the same reference patch. The
[build records](agent-navigation/replica-builds.tsv) map every session and both controls to
a patch or an unapplicable answer. **Nine distinct patches** needed builds. The reference
changed 393 lines in 111 files and passed the same 540 JUnit tests as the original module.
Applying every unreviewed proposal produced 61 Kotlin errors. Seven other patches failed
compilation. Three answers named locations the editor could not change. Compilation and all
tests agreed with the strict review grade in this sample. Other modules remain outside the check.

* On `field`, Luna with source removed the unrelated call at `CallbackBindingCanonical.kt:57`
  and missed the required addition at `ValueStateEvidence.kt:184`. Kotlin reported an error at
  the missing line. The Kast answer supplied both corrections.
* On `forwarding`, Luna with Kast supplied line 167 in `CallbackWorkspaceAdmission.kt`.
  The call is in `CallbackSummaryEndpoints.kt`. On `formal`, it paired line 38 with
  `CallbackSupplierEndpoints.kt` when the unrelated caller to remove was in
  `CallbackFactoryBodyReadmission.kt`. Both source sessions were right. Compare the path and
  line together. For a removal take the path from the proposed edit.
* After submissions, independent scoped `kast uses` queries matched all 68 compiler call sets.
  The two repeated default-format lookups above matched the byte counts of the corresponding
  successful commands. Receipts omit the original text and arguments, so this diagnostic
  cannot establish exactly what those participants saw.

## How much text did the agents get?

| Runner | Sessions using Kast / 34 | Successful queries / attempts | Inspections | Output tokens | Reduction |
| --- | ---: | ---: | ---: | ---: | ---: |
| Sol 6.2 low | 29 | 58 / 58 | 248 → 127 | 874,653 → 339,641 | 61.2% |
| Luna 6 high | 34 | 68 / 68 | 171 → 113 | 490,018 → 20,448 | 95.8% |

These are sums of `o200k_base` tokens in returned inspection text, before any client truncation.
Median packet output was 17,723.5 → 2,036.5 on Sol and 6,236 → 336 on Luna. On `fromReviewed`
and `value`, both source sessions exceeded 100,000 output tokens. Both runners were correct
with either tool set. Dropping each pair in turn left a 55.5–65.9% total reduction for Sol
and 94.8–96.2% for Luna. Adding task prompts and submissions changed the full-sample reductions
to 59.1% and 90.5% respectively. These checks exclude tool arguments, setup, wrappers, model
reasoning and other conversation. They cannot establish cost, billed tokens or elapsed time.

For a known declaration, begin with a scoped `uses` query. For a runtime question, check
indirect paths too. The [test selection comparison](agent-selection.md) shows why.

## Regrade the saved runs

Use Python 3.12 or later in `experiments/answer-truth`. Set `ROOT` to an absolute scratch
directory. Use a clean checkout at `$ROOT/kast-target` pinned to
`eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d` and a new output folder. The first command grades
the responses. The second reconstructs the patch identities and checks the recorded grades.
Neither command runs Gradle.

```sh
python3 agent_replication.py --checkout "$ROOT/kast-target"
python3 agent_review_patch.py --checkout "$ROOT/kast-target" --verify agent-navigation/replica-builds.tsv
python3 agent_replication.py --prompt replica01 kast
python3 agent_review_patch.py --checkout "$ROOT/kast-target" --records agent-navigation/replica.tsv \
    --out "$ROOT/review-patches" > "$ROOT/review-index.tsv"
cut -f1,2 agent-navigation/replica-builds.tsv | diff -u - "$ROOT/review-index.tsv"
```

Each build row gives session, SHA-256 of the unified diff or `unapplied`, outcome, passed
tests, failed tests and compiler diagnostic count. To rebuild, use a clean disposable clone
at the same revision with JDK 25. Apply one `$ROOT/review-patches/DIGEST.diff` at a time with
`git apply`. Run `./gradlew :relation:contract:test --rerun` from that clone. Save JUnit XML
or compiler diagnostics before restoring with `git apply -R`. Verify the clone is clean
between patches. Use every distinct digest, including both controls.

### Reproduce the compiler inventory

The [screen](agent_replication.py) found 400 production declarations across 92 shared names
after excluding the test selection names. One full compiler build and two alternating halves
gave identical sets of call locations and callable references. The 2,914 marked warnings
comprised 2,865 direct calls and 49 references. There were 2,838 distinct declaration and call
line pairs, and 41 declarations had none. The [frozen inventory](agent-navigation/replica-callers.tsv)
gave 68 eligible names, 320 calls on 319 distinct pairs in the
[review packets](agent-navigation/replica-packets.tsv).

Use a separate clean disposable clone in `$ROOT/compiler` at the pinned revision.
The Gradle init script forces both compiler tasks to produce fresh warnings on every run.
The log reader needs the clean source tree at the path printed in those warnings.

```sh
set -eu
work="$ROOT/compiler"
mkdir "$ROOT/markers"
cat > "$ROOT/marker.init.gradle" <<'GRADLE'
gradle.lifecycle.beforeProject { p ->
    if (p.path == ':relation:contract') {
        p.tasks.configureEach { t ->
            if (t.name == 'compileKotlin' || t.name == 'compileTestKotlin') {
                t.incremental = false
                t.outputs.cacheIf('Collect all marked warnings') { false }
                t.outputs.upToDateWhen { false }
            }
        }
    }
}
GRADLE
for group in all odd even; do
    patch="$ROOT/markers/$group.diff"
    python3 agent_replication.py --checkout "$work" --diff "$group" > "$patch"
    (
        cd "$work"
        git apply "$patch"
        trap 'git apply -R "$patch"' EXIT
        ./gradlew -I "$ROOT/marker.init.gradle" :relation:contract:compileKotlin \
            :relation:contract:compileTestKotlin > "$ROOT/markers/$group.log" 2>&1
    )
done
python3 agent_replication.py --checkout "$work" --logs "$ROOT/markers" > "$ROOT/callers.tsv"
cmp agent-navigation/replica-callers.tsv "$ROOT/callers.tsv"
python3 agent_replication.py --checkout "$work" --references "$ROOT/markers" > "$ROOT/references.tsv"
cmp agent-navigation/replica-references.tsv "$ROOT/references.tsv"
```

For fresh agents use the [same environment as test selection](agent-selection.md#new-agent-sessions).
Prepare each packet with `python3 agent_batch.py replica01 --verify-host --root "$ROOT" --kast-checkout "$KAST_CHECKOUT"`,
substituting each packet name through `replica34`. Follow the printed assignment order.
Provide only each session's own task and absolute `look` path. Keep the verified installation
on the latest main and record all first answers. Use a new output path for any new trial.

```sh
python3 agent_navigation.py --record "$ROOT"/runs/replica??-* > "$ROOT/new-reviews.tsv"
python3 agent_replication.py --checkout "$ROOT/kast-target" --records "$ROOT/new-reviews.tsv"
```
