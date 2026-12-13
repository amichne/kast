# Paired navigation on http4k

## Retrieval results on 12 December 2026

Kast reduced the number of irrelevant locations to inspect. It also took longer per lookup.
These are lists presented **before agent review**. Neither final agent accuracy nor total token use
was measured here.

| Inventory | Lists | Exact | Raw exact | Locations | Extra | Missed | Question tokens | Median | p95 | Slowest |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Original | Source | 113/200 (56.5%) | 112 | 4,144 | 2,948 | 58 | 105,762 | 6.0 ms | 10.0 ms | 20.8 ms |
| Original | With Kast | 195/200 (97.5%) | 193 | 1,299 | 53 | 8 | 47,993 | 388.4 ms | 1.40 s | 68.16 s |
| Other names | Source | 224/476 (47.1%) | 223 | 8,457 | 7,233 | 232 | 220,140 | 5.9 ms | 8.5 ms | 29.0 ms |
| Other names | With Kast | 453/476 (95.2%) | 451 | 2,458 | 1,234 | 232 | 100,434 | 344.4 ms | 870.6 ms | 47.11 s |

- **Original 200.** Only Kast was exact on 82 declarations (+41.0 percentage points). Both methods were
  exact on 113 and neither was exact on five. All 195 complete Kast replies matched. Four unproven
  completions and one unselectable declaration used the source fallback. Among the 130 declarations
  with calls, source search contained every call on 122 and Kast on 129, allowing extra locations.
- **Other 476.** Only Kast was exact on 229 declarations (+48.1 points). Both were exact on 224 and
  neither was exact on 23. Nineteen replies used the fallback. Both methods contained every call on
  328 of 338 declarations with calls. Two `bind` fallbacks account for 203 of the 232 misses each.
  The advantage here was filtering irrelevant results. Neither inventory had a source-only exact win.

In the original shared-name group, 4 of 50 source lists and 47 of 50 Kast lists were exact. Outside
that group the counts were 109 and 148 of 150. For the ByteBuffer overload of `base64Decoded`
(`nav-0b47c13174`), source search also returned the String overload's call in `BiDiMapping.kt:140`.
Kast returned only `KotlinExtensions.kt:22`. Two declarations, `equalTo` and `header`, account for
1,643 of the 2,895 extra locations removed. For the infix function `q`, Kast **added** 22 missed
locations. Less text alone would have rewarded an empty answer.

Four of 457 complete Kast replies on other names disagreed with the reference. They still count as
errors. A follow-up `javap` check found concrete receivers and inherited methods for `inject` and
`extract`, two different line numbers at one bytecode offset for `map`, and a Kotlin source map
pointing from generated line 428 to line 341 for the inlined `int` call. The answers stayed frozen.

Promptfoo 0.127.0 ran both providers serially with caching disabled on Linux x86-64. The table uses
[Kast 0.0.5412][build] from commit `5bc583a4b`. The first `maxAge` request with a new index and
cached Gradle dependencies took 215 seconds. The table shows subsequent warm queries, including
fallback time. Timings describe one host. The same tasks on 0.0.5410 produced identical lists,
fallback decisions and scores. Each declaration counts once. The questions, including candidate
lists, were identical across conditions for 118 original pairs and 244 other pairs.

## Question and scoring plan

Can compiler resolution reduce the number of irrelevant call sites an agent has to inspect without hiding real calls?
Measure retrieval and agent decisions separately. The unit is one declaration, paired across two conditions.

Use the [frozen inventory](cases/http4k-core.json) and its existing bytecode oracle. The checkout is http4k
`3200e87303028fd098792f49eca11711aa678037`. The case digest is
`de6f5cf1188775cba67224339071f5cc5e25267ce1c5e9182ddf43a72ccb17bb`.
All 200 declarations count, with 50 each in the zero, few, many and shared-name strata.
Search the Kotlin and Java sources in `core/core`, including tests and test fixtures.

1. **Source only.** Find call-shaped uses of the name in source. Include explicit import aliases, type arguments
   and trailing lambdas. Exclude declaration headers and callable references. This is a reproducible shortlist
   for inspection. A skilled reader can improve on it.
2. **Source with Kast.** Select the same declaration by name, file and line with `kast recipe call-sites`.
   Use its list when the verdict is complete. Fall back to the same source search on a semantic refusal or
   qualified result. Keep these cases in the denominator and report the fallback count. A process failure,
   an invalid reply or a mismatched checkout invalidates the measurement.

The primary outcome is an exact set of repository-relative `file:line` locations. Apply the existing
[bytecode line reconciliation](answer_truth.py) symmetrically. Also count raw exact answers, missing sites,
extra sites, wrong complete Kast replies and the number of locations presented for inspection. Empty sets
must be exact too. Show both directions of disagreement, outcomes per stratum and the paired percentage-point
difference. The exact two-sided McNemar calculation is descriptive. Declarations may share source and names,
and this inventory has been used for development. It cannot estimate performance on a new repository.

For an agent comparison, hold the model, reasoning effort, read-only source access, scope, task and instruction
to check the evidence fixed. Change only the supplied shortlist. Give each participant a fresh workspace with
no answers, prior run history or direct access to either generator. Collect command count, elapsed time, input,
cached input and output tokens separately. Include retrieval time when measuring end-to-end time.
A run with missing, duplicate, failed or mixed pairs cannot support a comparison. Keep model results separate
from retrieval, grader controls and the [Pi repair study](../natural-tasks/README.md).

## Check on different names

Before running the second inventory, rebuild the full http4k inventory. Exclude any declaration whose name
is in the original 200 cases or either frozen review catalog. Sort by full declaration ID and take all 476
remaining declarations (305 names). Their SHA-256 digest under the original case serialization is
`dbcf98b8a46bbfb0b18817ad719bd6083da7dcc9ef53572d7d8cbf5ae18e9ca4`.
Use the same providers, fallback policy and grader. Report this inventory separately. Its strata have
different sizes, and it checks how much name overlap matters. Neither inventory represents all Kotlin code.

## Run the comparison

Work in this directory with Python 3.12, Git, Node 24.21.0 and a managed Kast installation on
`PATH`. Set `KAST_NAV_CHECKOUT` to a clean checkout of the pinned [http4k revision][http4k].
Keep all outputs outside both checkouts. The sequence below uses Bash and a temporary tool directory.
The retrieval providers do not run a model or send prompts to a service. Preparing the workspace
may download Gradle dependencies.

```bash
export KAST_NAV_CHECKOUT=/absolute/path/to/http4k
unset KAST_NAV_INVENTORY
run_dir=$(mktemp -d)
npm install --prefix "$run_dir" --no-audit --no-fund --save-exact promptfoo@0.127.0
export PROMPTFOO_PYTHON="$(command -v python3)" PROMPTFOO_CONFIG_DIR="$run_dir/state"
export PROMPTFOO_DISABLE_TELEMETRY=1 PROMPTFOO_DISABLE_UPDATE=1 PROMPTFOO_DISABLE_SHARING=1

run_navigation() {
    local status=0
    "$run_dir/node_modules/.bin/promptfoo" eval --no-share --no-cache --no-write \
        --no-table --max-concurrency 1 "$@" || status=$?
    [[ $status == 0 || $status == 100 ]]
}

run_navigation --filter-pattern smoke --output "$run_dir/smoke.json" &&
    python3 navigation_report.py --smoke "$run_dir/smoke.json"

run_navigation --output "$run_dir/retrieval.json" &&
    python3 navigation_report.py "$run_dir/retrieval.json" > "$run_dir/summary.json"
```

Run the smoke cases first to warm the Host. Promptfoo exits 100 when any assertion fails. The two
providers are expected to disagree. Always run the paired report, which rejects execution errors,
cached responses, mismatched prompts or data, and incomplete pairs. It regrades every response from
the frozen answers. Promptfoo's aggregate pass rate pools both conditions and cannot measure the gain.

The smoke filter takes the first declaration in each stratum. To debug a single pair, substitute a
case ID such as `--filter-pattern nav-0b47c13174`. The report requires the full inventory, the four
smoke pairs or the 20 pilot pairs. Run `python3 -m unittest test_navigation` for the local controls.

To measure the text supplied to an agent without invoking one, install the repository's locked tokenizer
and regrade the export with the optional flag.

```bash
npm ci --ignore-scripts --prefix ../context-map
python3 navigation_report.py --input-sizes "$run_dir/retrieval.json"
```

This encodes the complete user question with its JSON candidate list using `o200k_base`. It excludes
system instructions, later searches, reasoning and answers. The numbers describe input size only.

### Rebuild the expected answers and select different names

Use JDK 21 to build the compiled classes for the bytecode inventory. The original
comparison reads the checked-in catalog. To reproduce the oracle and evaluate the other names,
use the same shell and checkout as above.

```bash
(cd "$KAST_NAV_CHECKOUT" && ./gradlew :http4k-core:testClasses :http4k-core:compileTestJava)
python3 answer_truth.py inventory --checkout "$KAST_NAV_CHECKOUT" --module-dir core/core \
    --kotlin-module http4k-core --source-set main --source-set test --source-set testFixtures \
    --repository https://github.com/http4k/http4k --revision 3200e87303028fd098792f49eca11711aa678037 \
    --out "$run_dir/inventory.json"
python3 answer_truth.py sample --inventory "$run_dir/inventory.json" --seed 20261207 \
    --per-stratum 50 --out "$run_dir/rebuilt.json"
cmp cases/http4k-core.json "$run_dir/rebuilt.json"
(
    export KAST_NAV_INVENTORY="$run_dir/inventory.json"
    run_navigation --output "$run_dir/other.json" &&
        python3 navigation_report.py "$run_dir/other.json" > "$run_dir/other-summary.json"
)
```

### Measure the lexical ceiling and inspection cost

Both measures run without a model and without Kast. The ceiling needs the full inventory
from the previous block, because a collision can come from any declaration with the same name.
The inspection cost needs the locked tokenizer. Add `--context-lines` to change the window.

```bash
npm ci --ignore-scripts --prefix ../context-map
python3 navigation_ceiling.py --inventory "$run_dir/inventory.json" --retrieval "$run_dir/retrieval.json"
python3 navigation_report.py --inspection-cost "$run_dir/retrieval.json"
(
    export KAST_NAV_INVENTORY="$run_dir/inventory.json"
    python3 navigation_ceiling.py --inventory "$run_dir/inventory.json" --retrieval "$run_dir/other.json"
    python3 navigation_report.py --inspection-cost "$run_dir/other.json"
)
```

### Run the agent comparison separately

The following override runs **eight Codex sessions** using your configured login. It requires a Codex CLI
with `exec`, structured output and JSON events, and a Codex home with `auth.json`. Set an explicit model
and keep low effort fixed. The example uses the model from the [earlier review study][review].
Running the entire original inventory by removing both smoke flags uses 400 sessions.

```bash
export KAST_NAV_MODEL=gpt-6.1-terra
export KAST_NAV_EVIDENCE="$run_dir/retrieval.json"
run_navigation --providers file://navigation-agents.yaml --filter-pattern smoke \
    --output "$run_dir/agents.json" &&
    python3 navigation_report.py --smoke --evidence "$KAST_NAV_EVIDENCE" "$run_dir/agents.json"
```

For a separate 20-pair pilot, run the next block after setting the same model and
evidence variables. Use the original 200-case retrieval export. This schedules 40 sessions.

```bash
run_navigation --providers file://navigation-agents.yaml --tests file://navigation_report.py:pilot_tests \
    --output "$run_dir/agent-pilot.json" &&
    python3 navigation_report.py --pilot --evidence "$KAST_NAV_EVIDENCE" "$run_dir/agent-pilot.json"
```

The pilot excludes every smoke name. It visits declarations in ascending order of SHA-256 of their case
ID, skipping previously selected names and groups already at five cases. It takes five per group. This
selection rule was set after the retrieval study began and before any live agent decisions. No score,
latency or returned list enters the selection. A pilot checks feasibility. Do not pool it with smoke or
full runs. Count both directions of disagreement on identical lists as a check on model variability.

The provider reuses a validated pair of lists. Each participant sees the same task plus an unlabeled
JSON list, with only the tracked Kotlin and Java files in a fresh repository. The source list comes from
`git grep` and syntax filters. The participant can search and read the whole module, discard irrelevant
locations or add missing ones. The Kast list is presented in exactly the same format.

Codex runs read-only with an empty home, a temporary Codex home containing a link to the credential,
no user settings, and no Kast executable on its search path. The harness checks command events for
outside access and rejects unexpected tools and missing receipts. These controls guard experimental
validity. Run on a trusted host. The report verifies the digest of each input and checks that the
CLI, model and effort match across the run. It sums usage counters separately. Cached input is included
in input tokens. The estimated total time adds recorded retrieval time to the new decision time and
excludes workspace setup. This measures a supplied list's effect on answers. It cannot measure
spontaneous tool adoption, repairs or billed cost.

[build]: https://github.com/amichne/kast/releases/tag/developer-v0.0.5412
[http4k]: https://github.com/http4k/http4k/tree/3200e87303028fd098792f49eca11711aa678037
[review]: gate-d-preregistration-d5.md
