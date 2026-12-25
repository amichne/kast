# Paired navigation on http4k

[The compiler oracle](compiler-oracle.md) grades the 1.0.0 candidate on the same 676 declarations. The dated runs below compare
retrieval methods and agents, and each run names its build.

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
[The adjudication on 14 December](#adjudication-of-the-wrong-complete-replies-on-14-december-2026) found the
reference wrong on all four.

Promptfoo 0.127.0 ran both providers serially with caching disabled on Linux x86-64. The table uses
[Kast 0.0.5412][build] from commit `5bc583a4b`. The first `maxAge` request with a new index and
cached Gradle dependencies took 215 seconds. The table shows subsequent warm queries, including
fallback time. Timings describe one host. The same tasks on 0.0.5410 produced identical lists,
fallback decisions and scores. Each declaration counts once. The questions, including candidate
lists, were identical across conditions for 118 original pairs and 244 other pairs.

## Lexical ceiling and inspection cost on 13 December 2026

Better text search cannot close the gap on 33% of the original cases and 45% of the other names.
On those cases the name does not decide the answer, and source search was exact on none.
Reading the source lists also costs about three times the tokens of reading the Kast lists.
Neither measure runs a model. Agent accuracy and total token use are still not measured.

| Inventory | Cases | Name decides | Needs types | Source exact, needs types | Kast exact, needs types | Source exact, name decides | Kast exact, name decides |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Original | 200 | 134 | 66 | 0 | 64 | 113 | 131 |
| Other names | 476 | 262 | 214 | 0 | 198 | 224 | 255 |

- **Rule.** A case needs types when a source line that names the function is a bytecode call to a different
  declaration with the same name, and is not a call to the case's own declaration. A line that the grader's
  attribution reconciliation would credit to the case is not counted. A method that reads only the name cannot
  be exact on such a case. It needs receivers, argument counts, imports or other evidence about types.
  [`navigation_ceiling.py`](navigation_ceiling.py) applies the rule to the full inventory.
- **Lower bound.** The inventory leaves out declarations that the bytecode cannot attribute, and library calls are
  not attributed. Neither can create a collision, so more cases may need types than the table shows.
- **Examples.** `Request.cookies()` and `Response.cookies()` both take no arguments. So do `Parameters.httpOnly()`
  and `Cookie.httpOnly()`. Only the receiver type separates each pair. In the shared-name group, 42 of 50 original
  cases and 176 of 190 other cases need types.
- **Kast's misses.** On the original cases, both inexact Kast lists that need types are source fallbacks:
  `invoke` (`COMPLETION_UNPROVEN`) and `remove` (`NO_DECLARATION`). On other names, 14 of 16 are fallbacks, and
  2 are among the 4 wrong complete replies described above.
- **Source extras.** The bytecode proves that 723 of the 2,948 original source extras, and 3,755 of 7,233 on other
  names, are calls to another declaration with the same name. The others are not attributed: library calls, excluded
  declarations or text that is not a call. Every collision extra in the Kast arm (7 original, 822 other) comes from a
  fallback. Complete Kast replies had none.
- **Room for a better search.** Only the cases that the name decides remain. There, source search was exact on 113
  of 134 and 224 of 262.

[`navigation_report.py --inspection-cost`](navigation_report.py) counts `o200k_base` tokens to read each presented
location with five lines on each side. Overlapping windows in one file are read once, which favours clustered
source results. Each window starts with its path and line range. The floor reads the reference answer.

| Inventory | Floor | Source | With Kast | Source over floor | With Kast over floor | Kast cheaper, same, costlier |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| Original | 101,938 | 314,879 | 105,926 | 212,941 | 3,988 | 80, 118, 2 |
| Other names | 137,700 | 737,809 | 220,690 | 600,109 | 82,990 | 232, 244, 0 |

- **Window size.** With no context lines, the original excess is 102,743 for source and 1,397 with Kast. With ten
  lines, it is 283,594 and 6,615. The other names give 250,754 and 34,462, then 835,526 and 112,303.
- **Fallbacks.** On other names, the 19 fallbacks account for 81,627 of the 82,990 excess tokens with Kast and
  1,221 of its 1,234 extra locations. Four of them are `bind`.
- **Costlier lists.** Kast cost more only for `q` and `to`. Source search missed 22 and 17 of their calls.
- **What it leaves out.** A reader must also search for missed calls. That cost is not counted, so the measure
  understates the work for lists that miss calls. Read it with the miss counts in the first table.

These measures used a fresh retrieval run of [Kast 0.0.5410][build-5410] in a 4-core Linux x86-64 container
with JDK 21 for the build. The run reproduced every exact, raw exact, location, extra and missed count in the
first table for both inventories. The rebuilt inventory reproduced the frozen cases byte for byte. Warm Kast
latency was 347 ms median, 806 ms p95 and 29.6 s at most on the original cases, and 316 ms, 735 ms and 22.6 s on
other names. The first query on a new index exceeded Promptfoo's 300-second worker timeout and was run again.

## Rerun and agent pilot on 13 December 2026

[Kast 0.0.5419][build-5419] from commit `ed66eda527` reproduced the original 200 retrieval counts and the original
ceiling and inspection-cost results exactly. On other names, Kast was exact on 463 of 476 lists, up from 453.
In the 20-pair agent pilot, every arm was exact on all 20 final answers. The pilot cannot separate the arms.

| Other names, with Kast | 0.0.5410 | 0.0.5419 |
| --- | ---: | ---: |
| Exact | 453 | 463 |
| Source fallbacks | 19 | 9 |
| Extra locations | 1,234 | 252 |
| Missed locations | 232 | 28 |
| Exact, needs types | 198 | 208 |
| Inspection excess over floor | 82,990 | 23,473 |
| Wrong complete replies | 4 | 4 |

- **Fixed fallbacks.** All four `bind` cases are now complete and exact. This change follows commit `0c35abce96`,
  which confirms a Java static import against each overload it names. All nine remaining fallbacks are
  operator functions (`get`, `set`, `plus`, `minus`, `compareTo`) with `COMPLETION_UNPROVEN`.
  The four wrong complete replies are still `inject`, `extract`, `map` and `int`. Source search is unchanged.
- **Inventory.** The rebuilt inventory changed one header count: it reports 5,595 `SYNTHETIC` exclusions where the
  frozen file has 5,593. All 200 cases were identical, and the other-names selection matched its pinned digest.
  The compiled classes came from an earlier build of the pinned revision and were read with `javap` 25.
  The cause of the difference is not established.
- **Host.** The run used macOS arm64. Kast's Gradle store was copied from an existing installation to avoid
  downloads. Warm Kast lookups took 1.09 s median on both inventories, so their timings are not comparable with the
  Linux tables above.

The agent smoke (12 sessions) and pilot (60 sessions) used Codex CLI 0.174.0 with `gpt-6.1-terra` at low effort.
They held the 0.0.5419 original retrieval export. No receipt, isolation or pairing check failed. The pilot took
19 minutes 45 seconds. Its lists were identical in 11 of 20 pairs. Before review, the source lists were exact on
10 of 20 and the Kast lists on 19. Participants corrected every remaining list.

| Pilot arm | Exact | Commands | Input | Cached input | Uncached input | Output | Median total time |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Source | 20/20 | 40 | 770,214 | 628,736 | 141,478 | 6,752 | 16.8 s |
| Kast, blind | 20/20 | 38 | 726,932 | 584,448 | 142,484 | 6,280 | 18.7 s |
| Kast with verdict | 20/20 | 32 | 657,826 | 570,368 | 87,458 | 6,146 | 16.1 s |

The verdict arm received the statement on 19 of 20 cases. One `COMPLETION_UNPROVEN` fallback had none.
Each arm ran once per case. Uncached input differed almost fourfold between the two Kast arms on one case. Neither
the token totals nor the commands support an effect claim. In the smoke, the verdict arm ran more commands, 13
against 9.

### Full agent run on the original 200

All 600 sessions ran in 3 hours 11 minutes with the same model, CLI, effort and held evidence as the pilot.
The paired report found no execution error, missing receipt or incomplete pair. Participants corrected nearly
every list, so final accuracy differed by at most three cases. Kast lists cost less to review.

| Arm | Exact | Missed | Extra | Commands | Input | Cached input | Uncached input | Output | Cost |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Source | 196/200 | 0 | 24 | 384 | 7,441,794 | 6,151,040 | 1,290,754 | 63,090 | $1.914 |
| Kast, blind | 198/200 | 1 | 3 | 397 | 7,080,534 | 5,930,240 | 1,150,294 | 63,506 | $1.764 |
| Kast with verdict | 199/200 | 1 | 1 | 353 | 6,636,051 | 5,485,952 | 1,150,099 | 59,399 | $1.721 |

- **Accuracy.** Before review, the lists were exact on 113 and 195 cases. Against source, blind Kast won three
  pairs and lost one (exact McNemar 0.625). All four source errors kept extra locations on lists that differed
  between the arms, two of them `createClient`. One blind Kast error, `toClientStatus`, came from a list
  identical to the source list that the source participant answered exactly.
- **Verdict.** The statement reached 195 cases. Against blind Kast, the verdict arm won two pairs and lost one
  (McNemar 1.0) and ran 11% fewer commands. The five fallback pairs with byte-identical packets agreed.
- **Cost.** Cost uses `gpt-6.1-terra` list prices: $1 per million uncached input tokens, $0.05 per million cached
  input tokens and $5 per million output tokens. The sessions ran on a Codex subscription, so the prices only
  weight the counters. Blind Kast cost 0.92 times source and the verdict arm 0.90 times. On the 82 cases where
  the lists differed, the ratios were 0.87 and 0.86, and Kast was cheaper on 54 of 82 cases (exact sign test
  0.005). On the 118 identical lists they were 0.98 and 0.95, which shows the variability of a single run.
- **Limits.** Each arm ran once per case. This inventory has been used for development, and the p-values are
  descriptive. The run does not reach a cost ratio of 0.8, and it does not estimate performance on another
  repository.

## Adjudication of the wrong complete replies on 14 December 2026

The four wrong complete replies on other names were oracle errors. Kast was right on each one.
With [the corrected oracle](README.md#oracle-corrections), all 662 complete Kast replies on both inventories
are exact. Zero wrong of 662 gives a one-sided 95% upper bound of 0.45% on the wrong complete rate.
That bound covers this module only, and it does not cover an oracle error that Kast shares.

| Declaration | Oracle error | Call that the oracle missed or misplaced |
| --- | --- | --- |
| `LensInjector.inject` | Resolution stopped at forwarders in inheriting classes, such as `BiDiBodyLens.inject` at `body.kt:35` | `BodyTest.kt:120`, `RequestContextsTest.kt:16`, `coreHelpers.kt:33` |
| `LensExtractor.extract` | The same, and a receiver class in `core/realtime-core` that the oracle did not read | 8 calls, including `WsMessageLensTest.kt:34` and `:40` |
| `BiDiLensSpec.map` | Two line-table entries at offset 157, lines 80 then 67, and the parser kept 80 | `header.kt:67`, `val LINK = map(` |
| `int` in `lensSpec.kt` | Line 428 lies past the end of `lensSpec.kt`, so the oracle dropped it. The source map gives `341#2:428` | `BiDiLensSpecTest.kt:341`, in a lambda passed to the inline `composite` |

Each finding comes from `javap` output, the class's `SourceDebugExtension` and the source text. The table's
missed calls are exactly the extra sites that Kast reported.

| Inventory, Kast 0.0.5419 | Complete | Exact, old oracle | Wrong, old oracle | Exact, corrected | Wrong, corrected | Not complete |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Original 200 | 195 | 195 | 0 | 195 | 0 | 5 |
| Other names 476 | 467 | 463 | 4 | 467 | 0 | 9 |

- **Reproduction.** Under the old oracle, both rows reproduce the 0.0.5419 counts above. The not-complete
  replies are 13 `COMPLETION_UNPROVEN` and 1 `NO_DECLARATION`.
- **Other changes.** The corrections change 17 of 941 inventory declarations. Kast replied completely on 14 of
  them and matched the corrected oracle on all 14. The old oracle was wrong on 9 of those 14. Five of the 9
  are outside both inventories: four `invoke` operators in the filters and `LensInjector.of`, where the old
  oracle missed all 76 calls.
  `COMPLETION_UNPROVEN` rejected the other 3. Two of the original 200 cases move by one line each, and
  `reconcile` already paired both.
- **Selection.** The 476 other names are the same declarations. Their rows now have digest
  `36bbc9d9cdbdced9ad00b3aef30fae92dff0fe0d7f49f3a8ce4ef7f0b696e1c8`. Earlier runs read
  `dbcf98b8a46bbfb0b18817ad719bd6083da7dcc9ef53572d7d8cbf5ae18e9ca4`.
- **Bias.** The search for oracle errors started from disagreements with Kast. Each correction follows JVM or
  Kotlin compiler rules that do not depend on Kast. The search still finds only errors where the two sides
  disagree. A blind audit of a random sample of agreements is the next check.
- **Host.** Linux x86-64, 4 cores, JDK 21 for the http4k build. Kast came from commit `ed66eda527`. Maven
  Central answered HTTP 429 to the Host's Gradle import. The run copied the build's dependency cache into the
  isolated Kast Gradle home and added an init script there that tries Google's Maven Central mirror first.
  The first query took 313 seconds.
- **Latency.** Two queries ran at a time, with the same `kast recipe call-sites` command as the Kast provider,
  outside Promptfoo. The median was 0.585 s on the original cases and 0.573 s on other names; p95 was
  1.87 s and 1.42 s. `Uri.compareTo` took 486 seconds next to another query and 22.5 seconds alone.
  Kast rejected it both times. The cause of the difference is not established.

## Language-server arm on 14 December 2026

On the original 200, the Kotlin LSP was exact on 198 lists and Kast on 195. The difference is not significant
(exact McNemar p = 0.375). Both were exact on 194, only Kast on 1, only the LSP on 4 and neither on 1. These are
lists **before agent review**, as in the first table.

| Arm | Exact | Precision | Recall | Median | No reply |
| --- | ---: | ---: | ---: | ---: | ---: |
| Source | 113/200 | 0.289 | 0.954 | 27 ms | 0 |
| With Kast | 195/200 | 0.959 | 0.994 | 1,019 ms | 0 |
| Kotlin LSP | 198/200 | 0.993 | 1.000 | 172 ms | 1 |

- **LSP misses.** `iterator` at `lens/lens.kt:10` got no reply in 120 s, so the case has evidence
  `lsp:NO_REPLY` and is not exact. For `retrieve` at `filter/cookie/clientCookies.kt:24`, the server also
  returned 9 calls through implementing classes, in `DefaultCookieStorageTest` and `ClientCookiesTest`.
  A reference filter cannot remove them.
- **Kast misses.** All five used the source fallback, so no Kast reply was wrong and complete. `iterator`
  at `lens/lens.kt:10` and `testing/RecordingEvents.kt:13`, `invoke` at `filter/ZipkinTraces.kt:69` and
  `equals` at `routing/messages.kt:85` were `kast:COMPLETION_UNPROVEN`. `remove` at
  `RequestContextsTest.kt:37` was `recipe:NO_DECLARATION`. The last four are the LSP-only exact cases.
- **Completion.** A language server never states that a list is complete. Kast stated completion on 195
  lists, and all 195 were exact. The LSP gave a list of the same kind for exact and wrong answers.

The run used `main` at `d2093361`, Kast 0.0.5450 (commit `1d9d6168`, the newest main build), JetBrains
Kotlin LSP 271.3588.0 ("IntelliJ Language Server by JetBrains ILS-271.3588.0") and Promptfoo 0.127.0 on
macOS. The server started from its Java command line, because the Homebrew launcher did not start. Its
caches were warm from earlier runs: the first case waited 39 s for readiness, and a cold start took 238 s.
The 600 calls took 1,026 s, with no execution errors. Kast 0.0.5339 gave the same exact cases on all 200
declarations.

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
to check the evidence fixed. Change only the supplied shortlist and, in a third arm, one fixed statement of the
completion verdict. Give each participant a fresh workspace with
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
`PATH`. Update to the latest `main` and install Kast from it before each run, as
[the evaluation guide](../AGENTS.md#run-on-the-latest-main) requires. Record the `main` commit with the summary. Set `KAST_NAV_CHECKOUT` to a clean checkout of the pinned [http4k revision][http4k].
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
npm ci --ignore-scripts
python3 navigation_report.py --input-sizes "$run_dir/retrieval.json"
```

This encodes the complete user question with its JSON candidate list using `o200k_base`. It excludes
system instructions, later searches, reasoning and answers. The numbers describe input size only.

### Add a language-server arm

[`promptfooconfig-lsp.yaml`](promptfooconfig-lsp.yaml) adds a third retrieval arm, `lsp`, to the same cases.
The arm starts one stdio language server for the checkout and sends `textDocument/references` from each case's
declared name. [`navigation_lsp.py`](navigation_lsp.py) holds the client, and
[`navigation_lsp_protocol.py`](navigation_lsp_protocol.py) types each message that it sends and reads. It sends no
model prompt.

```bash
export KAST_NAV_LSP_COMMAND="kotlin-lsp --stdio"   # Any stdio language server.
run_navigation --config promptfooconfig-lsp.yaml --output "$run_dir/lsp.json" &&
    python3 navigation_report.py "$run_dir/lsp.json" > "$run_dir/lsp-summary.json"
```

- **Readiness.** The first case starts the server and waits until no work-done progress is open for
  `KAST_NAV_LSP_SETTLE_S` seconds (default 15), at most `KAST_NAV_LSP_READY_TIMEOUT_S` (default 1800).
  That case pays for import and indexing, as the first Kast case pays for its Host. A server that reports
  no progress can answer before it finishes indexing. Run the smoke cases first and check the first answers.
- **Filtering.** A server returns references, not call sites. The arm lexes each file for comments, strings
  and character literals, as Kotlin and Java define them. It removes references in a comment, KDoc or string,
  on import and package lines, and callable references after `::`. A `//` inside a string such as
  `"http://h"` is not a comment, and a call inside a `${...}` template stays a call. The filter cannot add a
  location or separate overloads.
- **No reply.** A references request that gets no reply in `KAST_NAV_LSP_REQUEST_TIMEOUT_S` seconds (default
  120) is cancelled. The case gets evidence `lsp:NO_REPLY` and an empty list, which is never exact, also when
  the case expects no call. The server keeps running for the next case. The summary counts these cases in
  `lsp.no_reply`. The LSP provider timeout in the config (2100 s) must stay above the readiness timeout plus
  the request timeout. Otherwise Promptfoo restarts the worker, and the next case starts a second server.
- **Evidence.** Every list has evidence `lsp`. The protocol never states completion, so the report counts no
  wrong complete reply for this arm. The summary's `lsp` object compares it with Kast on the same cases, with
  an exact McNemar test, and names the server version from `serverInfo` or `KAST_NAV_LSP_VERSION`.
- **One server.** Keep `--max-concurrency 1`. Each Promptfoo worker starts its own server.

[The run on 14 December](#language-server-arm-on-14-december-2026) is the first recorded result. On macOS, if
the Homebrew `kotlin-lsp` launcher does not start, set `KAST_NAV_LSP_COMMAND` to the server's Java command line. Run `python3 -m unittest test_navigation_lsp` for the client's local
controls, which use a scripted server.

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
npm ci --ignore-scripts
python3 navigation_ceiling.py --inventory "$run_dir/inventory.json" --retrieval "$run_dir/retrieval.json"
python3 navigation_report.py --inspection-cost "$run_dir/retrieval.json"
(
    export KAST_NAV_INVENTORY="$run_dir/inventory.json"
    python3 navigation_ceiling.py --inventory "$run_dir/inventory.json" --retrieval "$run_dir/other.json"
    python3 navigation_report.py --inspection-cost "$run_dir/other.json"
)
```

### Run the agent comparison separately

The following override runs **12 Codex sessions** using your configured login. It requires a Codex CLI
with `exec`, structured output and JSON events, and a Codex home with `auth.json`. Set an explicit model
and keep low effort fixed. The example uses the model from the [earlier review study][review].
Running the entire original inventory by removing both smoke flags uses 600 sessions.

```bash
export KAST_NAV_MODEL=gpt-6.1-terra
export KAST_NAV_EVIDENCE="$run_dir/retrieval.json"
run_navigation --providers file://navigation-agents.yaml --filter-pattern smoke \
    --output "$run_dir/agents.json" &&
    python3 navigation_report.py --smoke --evidence "$KAST_NAV_EVIDENCE" "$run_dir/agents.json"
```

For a separate 20-pair pilot, run the next block after setting the same model and
evidence variables. Use the original 200-case retrieval export. This schedules 60 sessions.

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

The third arm, `kast-verdict`, receives the Kast arm's list. When the held Kast reply is complete, its packet
adds one line before the list: "A compiler-resolved search of this module reported this list as complete."
The line names no tool. The packet keeps the instruction that the list can be wrong or incomplete. A source
fallback gets no statement, so on those cases the blind and verdict packets are byte-identical. The report
compares the verdict arm with the blind Kast arm in `verdict_effect`. It shows both directions of
disagreement, the McNemar calculation and, separately, the disagreement on identical packets as a check on
model variability. The other comparisons stay source against blind Kast, so the new arm does not change them.
This arm measures whether a stated verdict lets a participant stop checking. It does not measure whether the
participant should trust the verdict: a wrong complete reply in the held evidence stays wrong in both Kast arms.

Codex runs read-only with an empty home, a temporary Codex home containing a link to the credential,
no user settings, and no Kast executable on its search path. The harness checks command events for
outside access and rejects unexpected tools and missing receipts. These controls guard experimental
validity. Run on a trusted host. The report verifies the digest of each input and checks that the
CLI, model and effort match across the run. It sums usage counters separately. Cached input is included
in input tokens. The estimated total time adds recorded retrieval time to the new decision time and
excludes workspace setup. This measures a supplied list's effect on answers. It cannot measure
spontaneous tool adoption, repairs or billed cost.

[build]: https://github.com/amichne/kast/releases/tag/developer-v0.0.5412
[build-5410]: https://github.com/amichne/kast/releases/tag/developer-v0.0.5410
[build-5419]: https://github.com/amichne/kast/releases/tag/developer-v0.0.5419
[http4k]: https://github.com/http4k/http4k/tree/3200e87303028fd098792f49eca11711aa678037
[review]: gate-d-preregistration-d5.md
