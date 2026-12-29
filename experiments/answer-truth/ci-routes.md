# Which tests should run, and where does each call the changed code?

See [paired results, delivery time and runtime checks](ci-routes-results.md).

## Plan recorded on 29 December 2026 before opening an episode

A CI maintainer reviews five changes across five files. For each test that reaches
any change in at most four Kotlin calls, give one shortest path from that test to a
change. Cite the file and line of each call. A teammate should be able to follow
the explanation in source. This measures static test selection. It cannot establish
that a test will execute a branch or fail on a regression.

In [three-hop selection](test-impact.md), source alone got five of six matrices
exactly right. Here the agent must also show that the calls connect and that
no other change has a shorter path. A right test with a wrong explanation earns
no credit. The [grader](ci_routes.py) accepts any equally short route. A source
line can contain multiple calls. In that case at least one continuous sequence
of compiler bindings at the cited lines must reach the named declaration.

### Fixed workload

Use the same pinned [KotlinPoet compiler graph](test-impact.md#independent-population).
The [key](cases/routes.tsv) records one named function per row. Each pair in
`calls` gives a source line in the caller and the ID of its callee. The key,
compiler and grading code stay outside the participant's shell. Both arms have
the same 825-test inventory, files, changes, source tree, scripting tools, and
25 minutes. The two prompts differ only in the description of Kast's five
`walk --relation callers --depth 4` JSON reports. In that arm each report
identifies the caller, callee and call site. The agent must join those edges to
the tests, handle shared paths, choose a shortest proof and check gaps. Charge
all five serial queries. Retain incomplete reports.

Select production functions with identifier names, at least ten reachable tests
and at least one three or four calls away. Exclude the development probe at
`FunSpec.kt:531`. Pick one per file without reusing any function across sets.
Pick the most directly called, by distinct file and line, until the sum exceeds
56. Then favor the most newly covered tests, breaking ties by the most tests
already covered. Break remaining ties by full declaration path and line as text.
Stop when five distinct files or the size threshold cannot be met.

The resulting 18 sets cover 90 different changes in 20 files, with 258 to 763
selected tests each. In 5,576 of 10,331 decisions more than one change is
reachable. In 5,018 the shortest path involves at least three calls. A complete
review of all sets needs 25,971 call sites, counting reuse. Only 789 distinct
tests occur. This is one project and many paths recur. A test or call site is
never an independent trial.

### Admission and comparison

1. Sort by the sum of shortest distances, then case ID. In each consecutive
   group of three choose the smallest SHA-256 of `routes-20261229:` plus case ID.
   Screen source only on `01`, `14`, `17`, `04`, `06`, `08` in that order.
   Start with one. Apply [the corpus rule](corpus.md#admit-a-task) to the entire
   family. At least two misses are needed to fit the optimistic minimum into
   18 pairs. Do not keep individual cases because source failed.
2. Use one separate fresh pair on `01` as a timing and report tracer. Inspect
   the report contract before committing to the full comparison. Discard both
   the tracer and screen. Document any protocol changes before new runs.
3. If admitted, run all 18 sets with fresh Sol 6.2 low sessions per arm,
   alternating the first launch by case number, source first on odd cases.
   Repeat with the opposite order as a separate stability check. Never pool
   repeats to inflate the sample. Keep the same installed main revision within
   each comparison. Report infrastructure replacements separately.
4. The primary measure is the fraction of usable decisions per set, defined as
   verified shortest proofs divided by required tests plus extra tests plus
   invalid rows. A duplicate disqualifies the repeated test. Compare the
   direction of paired differences with a two-sided exact sign test at 0.05,
   dropping ties. Also report the size of the difference, complete sets
   (exact McNemar), omissions, extra tests, broken and longer paths. Report
   the twelve sets outside the screen separately as a sensitivity check.
5. Record time from opening the task to submission plus query time. Charge a
   missing or late submission the entire allowance and zero credit. Report
   verified proofs per minute across all attempts, median paired time ratio,
   elapsed time per exact set, and timing on jointly exact pairs. Include
   a sensitivity check with the initial workspace wait. A speedup requires
   comparable or better quality. Treat secondary tests as descriptive.
   Report session usage only where measured. Shell output size, Promptfoo
   replay latency and elapsed seconds do not measure token cost.

This is a study of supplying Kast reports on purpose. It does not measure
whether an agent discovers Kast. Results concern this graph and model. Sampling
by workload, trying several task families and reusing one project limit
inference beyond these cases.

## Reproduce the grader

[Rebuild](test-impact.md#reproduce-the-matrix-check) the compiler graph in a new
`RUN` directory. A separate forward search from the tests makes positive
controls. The six negative controls omit a test, add a test, change a file,
substitute a real but longer path, repeat a test and change a line. The arm
names only route synthetic examples. They represent no agent work.

```sh
python3 impact_session.py --routes controls --out "$RUN/route-controls.tsv"
ROUTE_SUBMISSIONS="$RUN/route-controls.tsv" promptfoo eval \
  -c promptfooconfig-routes.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-pattern '^routes-(01|14|17|04|06|08) '
```

Promptfoo 0.127.0 should return six passes, six failures, zero errors and
exit code 100. Use the same [isolated session procedure](test-impact.md#reproduce-the-matrix-check)
with `impact_session.py --routes prepare` and `impact_session.py --routes collect`.
Use `route_report.py` for elapsed time, quality and pairing. Keep screen,
tracer, comparison and repeat in separate directories and separate tables.
Use `--reports NEW_FILE.tsv` when collecting a paired run to see every
walk's duration, status, byte count, record count, gaps, limitations and
SHA-256. A partial walk stays partial even when the submitted plan passes.

For a paired run pass `--by-case NEW_FILE.tsv` to `route_report.py` to see
each project's raw counts per case and total milliseconds including queries.
The report also recalculates the ratio of total times and the mean quality
difference after excluding each case in turn. This additional descriptive
check asks whether one expensive case accounts for the effect. It leaves
the registered test and sample unchanged.

## What counts as a missed test?

The [first source omission](ci-example.md) follows a four-call path from
`memberNameBuilder` through rendering to `CodeBlock.Builder.build`.
A JUnit run under the debugger confirmed the same path at runtime.
This check illustrates a failure after the fact. It does not change the
compiler key or the scoring rule.

After seeing a screen answer with the right test list but longer explanations,
I added two diagnostic breakdowns. An exact selection contains every required
test once, no extra tests and no invalid rows, regardless of the explanation.
The depth breakdown groups required and valid proofs by the shortest number of
calls in the compiler graph, even if the agent supplied a longer route.
Neither breakdown changes the primary measure or which cases qualify.

## Admission result

**Admit the entire family.** In the [six source sessions](routes-screen.tsv)
only one plan was exact. Even if Kast corrected every miss, at the observed
rate the [minimum useful comparison](corpus.md#admit-a-task) would require
eight pairs. Eighteen are available. The rule only tests whether there is
room for a difference. It is not a power guarantee.

| Set | Valid proofs | Missing tests | Disconnected proofs | Longer proofs | Seconds |
| --- | ---: | ---: | ---: | ---: | ---: |
| 01 | 762/763 | 1 | 0 | 0 | 461.9 |
| 14 | 472/472 | 0 | 0 | 0 | 506.2 |
| 17 | 416/422 | 2 | 4 | 0 | 349.4 |
| 04 | 670/676 | 0 | 0 | 6 | 528.7 |
| 06 | 669/675 | 2 | 4 | 0 | 447.1 |
| 08 | 621/624 | 0 | 3 | 0 | 522.0 |

Three of six test lists were exact. There were no extra tests, malformed
rows or timeouts. Source got all 847 direct calls and 3,610 of 3,632 total
proofs right. The headroom in individual proof quality is small. Checking
complete plans and elapsed time matters here. These source sessions and the
tracer below are excluded from the comparison. A separate model usage pilot
shared the machine during part of calibration.

The six participants were fresh Sol 6.2 low sessions on 29 December 2026.
The installation check verified `0.0.6297` on main
`c800d9fabdf1c1fead152731b0f101742313529b`. No source participant received
reports. Promptfoo 0.127.0 returned one pass, five failures and zero errors.

```sh
python3 route_report.py routes-screen.tsv --phase screen
ROUTE_SUBMISSIONS="$PWD/routes-screen.tsv" promptfoo eval \
  -c promptfooconfig-routes.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-providers source --filter-pattern '^routes-(01|14|17|04|06|08) '
```

## Fresh timing tracer

Two new Sol 6.2 low participants tackled set 01 on 29 December using the
same main build as the screen. [Answers](routes-tracer.tsv),
[paired counts](routes-tracer-cases.tsv) and [query log](routes-tracer-queries.tsv)
are separate from the screen and all comparisons.

| Arm | Valid proofs | Missing tests | Broken paths | Shell calls | Agent seconds | Query seconds | Total seconds |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Source | 755/763 | 5 | 3 | 35 | 391.165 | 0 | 391.165 |
| Kast | 763/763 | 0 | 0 | 20 | 199.287 | 131.504 | 330.791 |

Adding the 61.565 seconds to ready the existing workspace on this build
brings the Kast total to 392.356 seconds. This was a single calibration pair
on a shared machine. It does not establish a speed advantage.

Three of five walks returned partial results with work limits and unproven
static coverage. Matching report records to tests by file and method name
on this set gave all 763 required tests, five extra tests and 14 wrong
minimum distances. The walks can include edges such as constructor calls
that the explicit function-call task excludes. The participant used the
reports and source to produce a fully verified plan. Keep the original
reports, task and scoring unchanged for both comparisons.

```sh
python3 route_report.py routes-tracer.tsv --phase tracer --cold-ms 61565 \
  --queries routes-tracer-queries.tsv
ROUTE_SUBMISSIONS="$PWD/routes-tracer.tsv" promptfoo eval \
  -c promptfooconfig-routes.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-pattern '^routes-01 '
```

The replay had one pass, one failure and no errors.

### How many proofs did the reports contain?

After the tracer I checked whether the walks supplied usable evidence.
Starting at the selected function, [follow both graphs](ci_routes.py) at
once. A step must preserve the walk's caller and callee references and
the compiler's declaration bindings. Require the same caller name, file
and call-site line in both graphs. Count a test only when the two chains
reach it at the minimum depth over all five changes. This is a match at
the granularity of the requested citations. Two calls on one line can be
indistinguishable.

In the tracer, complete walks supplied a shortest chain for **261 tests**.
The other **502** had such a chain only in partial walks. All 763 thus
had matching evidence. This does not make the walks exhaustive or show
that the agent used any particular record. Source checks still matter.
The audit uses the hidden compiler key only after the session. The
`shortest_tests` field in each query receipt lists matching IDs. The
`--queries` report above takes the union per set, counting each test once.

### Productivity checks for the comparisons

Before the full comparisons, add two descriptive checks to help interpret
the timing results. Count exact plans per hour by dividing verified plans
by total time across all attempts, including failed sessions and queries.
Report it again after adding one measured setup per workspace. The hours
are the sum of individual delivery times, even when sessions ran in parallel.

Also count pairs where one arm finishes strictly sooner with at least the
other arm's fraction of verified proofs. Report faster but lower-quality
deliveries and elapsed-time ties separately. Charge queries to each pair.
Keep shared setup out of this per-pair count. Apply both checks to the
[Java comparison](java-routes.md) as well. These checks do not change the
primary outcome, planned population or admission rule.

For KotlinPoet, pass `--repeat SECOND_TABLE.tsv` with the first table.
Count how many sets each arm gets exactly right twice. Also count where
each arm delivers higher quality twice, finishes sooner twice, or finishes
sooner with at least the same quality twice. Each set contributes at most
once per measure. The reverse-order run uses a restarted host with a new
workspace wait, preserving the existing checkout and on-disk caches.

### Would implicit calls to Kotlin objects change the conclusion?

I added the [operator sensitivity check](core-routes.md#sensitivity-to-kotlin-operator-syntax)
after the http4k screen exposed extra tests reached through `invoke`.
Only set 06 in KotlinPoet has [such paths](cases/invoke-kotlinpoet.tsv).
Of 10,331 required decisions, 10,297 remain after exclusion. In the
source screen all 22 errors remain, including the same five missing tests.
The report prints this diagnostic under `without_implicit_invoke`.

### When would the extra work pay off?

Before either full Kotlin comparison, add two descriptive calculations.
They do not affect the primary test.

* `setup_each_time` reuses the measured workspace wait as a charge on
  **every** Kast attempt. Contrast this scenario with paying it once
  across the whole workload. A repeated wait is a sensitivity check.
  We did not reinstall or rebuild a project for every plan. In Java,
  look at each project separately because the waits differ.
* `break_even_spend_ratio` asks how much both arms could spend and
  tie on price per verified plan. Divide the number of exact plans with
  Kast by the number with source. If the actual total spend ratio
  (Kast divided by source, including unsuccessful attempts) is below
  this threshold, Kast costs less per exact plan. If either arm has no
  exact plans, leave it undefined. The threshold contains no billing
  data and cannot show what a Sol session cost. The [caller study](productivity.md)
  has measured prices on different tasks and models.

### Do omitted tests actually enter a changed function?

Register a separate KotlinPoet execution check before opening the paired
runs. The compiler measures static paths. A missed path can be in an
untaken branch or a test the runner ignores. Conversely, dynamic dispatch
can enter a changed function outside the requested static scope.

Run the Kotlin JUnit 4 tests both unchanged and with a method-entry
probe in each of the 90 declarations that has a body. Keep probes out of
participant workspaces. Compare runner outcomes before interpreting any
counts. Combine parameterizations by test ID. For each set count required
tests with at least one observed entry to a change in that set, then count
how many **of those tests** each submitted plan omitted. Also check whether
a plan omitted every observed test of a changed function. A selected test
with an incorrect explanation still runs for this check. Report uncovered
or abstract declarations, ignored tests and failures separately.

An entry need not follow the submitted route, be within four calls, or
imply that a particular edit would fail the test. The check cannot certify
a safe test subset. Keep the static score and admission rule unchanged.

### Handling a declined assignment

During the first comparison, the source participant on set 09 read
`task.txt` outside the intended shell, inspected the session label,
questioned the assignment and declined. No shell command or answer
followed. The participant reported the read. The recorded file access
time was 17:42:20 UTC on 29 December 2026. Keep that attempt as a
missing submission under the original rule. There is no retry.

I added support for this case to the collector. A separate record of
the early read identifies the case, arm, reason, file access time and
a simultaneous wall and monotonic clock reading. The collector can
charge an empty shell log only after this documented access and the
full allowance. An unopened fixture remains an error. Zero commands
and zero bytes describe that shell only. The 1,500 seconds are an
analysis penalty. They do not measure work or a provider charge.

Also report `both_submitted`, a sensitivity check added after the
decline. Remove the entire pair if either arm had no timely submission.
Use this subset to judge speed on delivered work. Keep every timely
answer, including wrong plans. From dispatch 20 on, make explicit to
all participants before they open the task that the fixture is theirs
and that they should read it only through the timed shell. Scoring,
task text and exposed tools stay fixed.

### Comparing two different main builds

During the first run a new main changed declaration overload projection.
Before the repeat, add a check for changes to what an agent could read.
For each case and change, compare the walk state, gaps, limitations,
supported shortest tests and `record_sha256` between query tables.
The raw response digest is still `sha256`.

The [record digest](ci_routes.py) ignores order and replaces opaque
references with the referenced declarations, marking the fixed subject
separately. It preserves duplicate rows, caller signatures and locations,
callee identity, edge attributes, sites and depths. A dash means an edge
lacked a declaration for comparison. The digest does not compare
pagination checkpoints, timing, result handles or the order in which
a model might first see the records. Even identical records cannot
exclude a change in query performance.

For the reverse-order audit, add `--repeat SECOND.tsv --repeat-queries SECOND-queries.tsv`
to the first pass's `route_report.py` command with `--queries`. Check
both query tables against the corresponding answer ledgers first.
`walk_comparison` names any changes in evidence. An unverifiable digest
never counts toward `unchanged`. A walk can have both missing digest
information and a visible change in coverage.

Alongside the full stability check, `four_submissions` keeps only sets
with an on-time answer from both arms in both passes. This additional
check excludes the declined assignment from repeatability counts. It
keeps all wrong submissions. Neither pass becomes a new case.

### Did the agent read the supplied reports?

Before opening the reverse-order assignments, add a passive read check.
Run the [observer](observe_walks.py) on Linux outside the participant
shells. It has no input to the score. On a new run directory, start
`uv run --locked --script observe_walks.py "$RUN" "$OUTPUT.tsv"`.
Wait for the ready message. After preparing a Kast episode, touch
`"$RUN/watch/$CASE"` and wait for its armed message before dispatch.
After the last submission, touch `"$RUN/watch/finish"` and wait for
exit before reading or collecting any evidence. No other process
should open the reports during this interval.

The observer records the first Linux `IN_ACCESS` event for each JSON
file. Directory listings, metadata checks and opens alone do not count.
Milliseconds refer to event receipt relative to the first shell command.
Flag late starts, events outside the timed session and missing submissions.
A lost watch or a queue overflow invalidates this diagnostic. An observed
read may be a partial read or an incidental search. It does not demonstrate
reliance on that file. An absent event cannot rule out every access method,
including memory mapping. The original comparison had no observer.
