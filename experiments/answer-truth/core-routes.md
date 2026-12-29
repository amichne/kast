# Can the Kotlin result transfer from builders to HTTP code?

## Plan recorded before the first http4k path session on 29 December 2026

The [Java screen](java-routes.md#screen-outcome) showed that agents with access
to the Java compiler could solve all sampled plans. This separate check asks
whether a second Kotlin codebase, with filters, routers, lenses and extension
functions, is difficult with the tools from the [KotlinPoet study](ci-routes.md).
Kast development has used http4k before. This limits the conclusions we can
draw about unseen repositories.

### Fix the workspace and cases

Use the 200 Kotlin files in the main and test source roots of
[http4k-core 5.6.0.0](https://github.com/http4k/http4k/tree/6d7181f6338246ac2c7b1bb9e935fda6f090033d/http4k-core).
Stage the original source blobs in a [disposable JVM build](overload_workspaces.py)
with Kotlin 1.9.25. Resolve the six companion libraries at the same release.
Exclude their transitive published core jar. Compile core locally, then use
that jar to resolve their references back to core when analyzing both source
roots together. The compiler must resolve every source without errors. Only
explicit calls between named Kotlin functions in this tree contribute edges.

This check uses all 753 methods annotated `@Test`, including disabled test
declarations. The assignment concerns static reachability in that inventory.
It cannot say which tests a runner enables or which branches execute.
Participant shells have source, scripts and inventories. The grader, dependency
jars, Kotlin compiler and [answer key](cases/routes-core.tsv) stay outside.

The original requirement of five roots each reaching a test at least three
calls away produced only five cases. That is too few for the corpus rule even
if every comparison favors Kast. Before viewing any participant or Kast output
for this check, allow one of the five functions to reach a test only two calls
away. Keep the other four deep. Use the original deterministic
[selector](ci_routes.py), requiring a deep function whenever all remaining
slots must be deep. Every function still reaches at least ten tests. Every
set uses five distinct files and exceeds 56 direct sites. No function recurs.

The ten sets cover 50 functions and 610 distinct test declarations. There are
1,892 decisions and 3,733 shortest-path citations counting reuse. Of the
decisions, 599 need at least three steps. The unit of comparison is a change
set. Keep these results separate from KotlinPoet.

### Stop if source already solves it

1. Sort sets by the sum of shortest path lengths and then ID. Divide the list
   into six consecutive groups with boundaries at the floor of each sixth.
   Take the smallest SHA-256 of `routes-core-20261229:` plus ID within each.
   Screen source in order on 10, 09, 08, 06, 03 and 02. Start with 10.
2. Check a separate fresh timing pair on 10, the smallest by total length.
   Keep screen and tracer out of the comparison. Use the same fresh Sol 6.2
   low sessions, time limit, isolation, five raw walks, external grader and
   [paired measures](ci-routes.md#admission-and-comparison) as for KotlinPoet.
3. Reject the family unless source misses at least four of six plans. Even
   four misses would require at least nine pairs under the optimistic
   [corpus rule](corpus.md#admit-a-task). If admitted, evaluate all ten sets
   in numerical order, starting with source on odd sets and Kast on even sets.
   Report the four outside the screen separately. A sample this small can
   provide supporting evidence for a large effect only.

## Rebuild and replay

Use JDK 21 and a new absolute directory in `RUN`. Regenerate the graph from
the pinned sources and compare the compact key byte for byte. The key has
SHA-256 `66fcd2f731d4af37051130108694eeb39141c7e981b076e1ae27f25ecbe7bbf4`.

```sh
python3 impact_session.py rebuild-core "$RUN"
export REVIEW_CHECKOUTS="$RUN/work"
python3 impact_session.py --routes controls --core --out "$RUN/controls.tsv"
ROUTE_SUBMISSIONS="$RUN/controls.tsv" promptfoo eval \
  -c promptfooconfig-core-routes.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-pattern '^core-(10|09|08|06|03|02) '
```

Promptfoo 0.127.0 accepted all six correct controls, rejected the six seeded
mistakes and had no errors, returning exit code 100 as expected. Use
`impact_session.py --routes prepare` and `collect` with the [private shell
procedure](test-impact.md#reproduce-the-matrix-check). Give the Kast arm
all five reports, including partial walks. Add `--core` to `route_report.py`
and pass the measured setup time in milliseconds via `--cold-ms`.

### Sensitivity to Kotlin operator syntax

The source screen exposed a possible ambiguity. A Kotlin object can
implement `operator fun invoke`. The expression `ServerFilters.GZip()`
then looks like a named function call. The primary task excludes operator
syntax, so it counts `GZip.invoke()` if spelled explicitly. It excludes the
implicit invocation in `GZip()`. For example, on set 09 a source participant
followed the implicit call in `JavaHttpClientTest.kt` at line 29 to a
`then(Filter)` call in `ServerFilters.kt` at line 320. The `then` that
appears directly on line 29 calls the `HttpHandler` overload instead.
The distinction changes which tests belong on the list.

Before opening the paired comparison, I added a conservative check to
both Kotlin studies. It uses the [compiler](ImpactGraph.java) to resolve
each call expression as well as its written name. When only the expression
binds to an in-tree `invoke` declaration, record that edge separately.
Starting at each change, trace all paths of up to four steps that use at
least one such edge. Exclude their tests from both the expected set and
each submission, even if an explicit path would have been shorter.
The same exclusions apply to missing tests, extra tests and correct proofs.
Keep all change sets. The registered scores and admission decisions stay
unchanged.

Rebuilding the key checks the [exclusions](cases/invoke-core.tsv) byte
for byte as well. Look for `without_implicit_invoke` in the report.
Across all ten sets, 1,439 of 1,892 required decisions remain. Use this
analysis to check dependence on the interpretation of a prompt. It cannot
predict how an agent would have performed with different instructions.

## Screen outcome

**Admit the ten sets under the registered rule.** Fresh Sol 6.2 low
participants delivered no exact plans in [six source sessions](core-routes-screen.tsv).
At six misses in six, the optimistic minimum is six pairs. The result
depends strongly on whether the implicit calls above count. Treat this as
a secondary comparison.

| Set | Valid proofs | Missing | Extra | Broken | Seconds | Valid after excluding possible implicit paths |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 10 | 96/99 | 0 | 6 | 3 | 131.682 | 95/98 |
| 09 | 111/111 | 0 | 24 | 0 | 216.701 | 105/105 |
| 08 | 130/132 | 2 | 20 | 0 | 239.010 | 110/112 |
| 06 | 147/148 | 1 | 4 | 0 | 181.344 | 147/148 |
| 03 | 207/207 | 0 | 2 | 0 | 371.314 | 204/204 |
| 02 | 263/284 | 0 | 259 | 21 | 458.370 | 139/139 |
| All | 954/981 | 3 | 315 | 24 | 1,598.421 | 800/806 |

Of 315 extra selections, 259 came from a single change set. All 315 had
a possible path through an implicit invocation. When the sensitivity
check removes those tests and 175 required decisions, source delivers
three exact plans, misses three tests and provides three disconnected
proofs. With that score alone the optimistic minimum would be twelve
pairs, more than this project supplies. The [KotlinPoet](ci-routes.md)
screen has the same number of misses under either interpretation.

The six shells were prepared as one screen on 29 December 2026 with
main `c800d9fabdf1c1fead152731b0f101742313529b`, Kast `0.0.6297`.
The participant on 08 confirmed the shell's purpose before opening the
task. No case was replaced. A local usage pilot and build checks shared
the machine during calibration. The source participants received no
reports. Promptfoo 0.127.0 replayed six failures and zero errors.

```sh
python3 route_report.py core-routes-screen.tsv --core --phase screen
ROUTE_SUBMISSIONS="$PWD/core-routes-screen.tsv" promptfoo eval \
  -c promptfooconfig-core-routes.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-providers source --filter-pattern '^core-(10|09|08|06|03|02) '
```

## Timing tracer

On set 10, [both agents](core-routes-tracer.tsv) selected every one of
the 99 required tests. Both also listed six extra tests reachable via
implicit invocation. The [source participant](core-routes-tracer-cases.tsv)
gave 96 shortest proofs and the Kast participant 99. Excluding the
operator paths described above leaves 95 of 98 and 98 of 98, respectively.
For instance, the source answer for test T325 cited the call to
`gzipped()` on line 115 of
[RequestFiltersTest.kt](https://github.com/http4k/http4k/blob/6d7181f6338246ac2c7b1bb9e935fda6f090033d/http4k-core/src/test/kotlin/org/http4k/filter/RequestFiltersTest.kt#L109-L118).
It skipped the call on line 117 from the test to its local helper.

All [five walks](core-routes-tracer-queries.tsv) returned partial
results. Together their records supported a shortest explanation for
only 62 required tests under the grader's matching rule. The answer
with Kast supplied the remaining 37 proofs too. This checks that the
task can distinguish filling gaps from accepting every report row.

Source took 143.148 seconds. Kast took 137.735 seconds including 23.578
seconds of queries. The first workspace wait adds 50.651 seconds,
reversing the time comparison. These two Sol 6.2 low runs used main
`3f8b5612a2c8761052108eeafa6cec6203393f06`, Kast `0.0.6318`
on 29 December. The source participant confirmed the assignment before
opening it. Promptfoo 0.127.0 graded both plans as failures with zero
errors. The tracer contributes no observations to the comparison.

```sh
python3 route_report.py core-routes-tracer.tsv --core --phase tracer --cold-ms 50651 \
  --queries core-routes-tracer-queries.tsv
ROUTE_SUBMISSIONS="$PWD/core-routes-tracer.tsv" promptfoo eval \
  -c promptfooconfig-core-routes.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-pattern '^core-10 '
```

## What happened on all ten http4k sets?

**The KotlinPoet result did not carry over.** The two groups each
missed two required tests. Only the Kast participant on set 05 submitted
an exact plan. The source participant there selected all 154 required
tests, added 52 others and gave one broken explanation. Even on the four
sets outside the screen (01, 04, 05 and 07), neither group could deliver
a second exact plan.

| Ten paired sets | Source | With Kast |
| --- | ---: | ---: |
| Exact test lists | 0 | 1 |
| Exact plans with proofs | 0 | 1 |
| Shortest proofs out of 1,892 | 1,825 | 1,843 |
| Broken proofs | 65 | 47 |
| Extra tests | 559 | 506 |
| Mean usable work per set | 82.02% | 85.27% |
| Shell commands | 300 | 278 |
| Minutes including queries, workspace ready | 43.58 | 40.13 |
| Minutes with one project wait | 43.58 | 40.98 |
| Shortest proofs per minute with one wait | 41.9 | 45.0 |

The [per-set results](core-routes-main-cases.tsv) show six quality
wins for Kast, one loss and three ties (two-sided sign test, p = 0.125).
The mean difference was 3.25 percentage points and the median only
0.56. Leaving out 05 cut the mean to 0.75 points. On the four sets
outside the screen the means were 79.03% and 86.16%, with three wins
and one loss (p = 0.625). The one difference in exact plans across the
ten pairs gives p = 1.

Kast was faster on seven sets (p = 0.344), with 103.253 seconds of
query time included. For ten plans on one project, adding the tracer's
50.651-second workspace wait once leaves a 6.0% saving. For isolated
plans, adding that wait each time makes Kast **11.5% slower** overall.
The time advantage disappears at 20.669 seconds of setup per plan.
We have no model charges for these sessions.

### Why did so many plans fail?

On 01 both answers added 139 tests and on 02 both added 261. For
example, the source answer on 01 cites
[`Request(GET, "http://httpbin.org")`](https://github.com/http4k/http4k/blob/6d7181f6338246ac2c7b1bb9e935fda6f090033d/http4k-core/src/test/kotlin/org/http4k/CurlTest.kt#L15-L17)
and [the call to `Uri.of` inside `invoke`](https://github.com/http4k/http4k/blob/6d7181f6338246ac2c7b1bb9e935fda6f090033d/http4k-core/src/main/kotlin/org/http4k/core/http.kt#L257-L258).
That is a real dependency. Its first step falls outside the requested
explicit calls. A team selecting tests for execution may want that test.

Excluding all possible implicit paths as planned above leaves 1,439
decisions. Source supplies 1,432 shortest proofs and Kast 1,435.
There are 11 versus 12 extra tests and two omissions each. Exact plans
rise to four and seven. Mean quality rises to 98.86% and 99.21% with
three Kast wins, two losses and five ties (p = 1). Much of the apparent
difficulty here comes from the boundary of the assignment.

Only nine of the [50 walks](core-routes-main-queries.tsv) were complete.
Under the report matching rule, complete walks supported a shortest
path for 396 decisions, partial walks alone for 776, and neither for 720.
[Ten of the partial walks](core-routes-main-failures.tsv) returned exit
10, no records and a single `READER_CONTRACT_VIOLATION`. The last column
links the reason from the JSON to the original report by SHA-256.
A reader failure provides no evidence that the function has no callers.
We retained every report and charged its time.

### Replay the twenty submissions

We used the same main revision, installed build, project and date as
the timing tracer. All twenty fresh Sol 6.2 low sessions submitted.
[First reads](core-routes-main-reads.tsv) of all fifty reports occurred
during the respective assignments. Three participants verified their
fixture mapping, two while timed. Two others confirmed the assignment
before starting. The first recipients of Kast 09 and source 10 declined
without opening the tasks. We verified empty command histories and no
recorded task access before reassigning the unchanged fixtures. No
attempted task was removed. Promptfoo 0.127.0 replayed the
[answers](core-routes-main.tsv) with one pass, 19 failures and zero errors.

```sh
python3 route_report.py core-routes-main.tsv --core --cold-ms 50651 \
  --queries core-routes-main-queries.tsv
ROUTE_SUBMISSIONS="$PWD/core-routes-main.tsv" promptfoo eval \
  -c promptfooconfig-core-routes.yaml --no-share --no-cache --no-write --max-concurrency 1
```

## What changed when we fixed the reader?

**The branch recovered 337 shortest paths and lost none.** This is
a replay of the product queries on 29 December, after scoring. No
agent saw the repaired reports. All participant results above stand.

| Fifty four-hop queries | [Main control](core-walks-control.tsv) | [Branch](core-walks-branch.tsv) |
| --- | ---: | ---: |
| Reader failures | 10 | 0 |
| Walks reporting complete coverage | 9 | 9 |
| Caller records across queries | 2,677 | 4,602 |
| Required decisions supported by complete walks | 396 | 396 |
| Supported only by partial walks | 776 | 1,113 |
| No matching shortest path | 720 | 383 |
| Share supported out of 1,892 | 61.95% | 79.76% |

A callable reference can occur alongside proven callers. The traversal
rejected the entire page because it expected callable evidence only when
walking callees. The coordinator made the same assumption when decoding
the reply. The [traversal change](https://github.com/amichne/kast/commit/b0f090253af5e8f435dbe530939d1fc350869d89)
checks the requested direction against both the frontier and the plan.
The [decoder change](https://github.com/amichne/kast/commit/f1f7330c8cb3a25a4eec0c09f245d7d5370f7d30)
applies the same target and direction rules as a single relation read.
Changing the Host alone resulted in a rejected response from the
installed coordinator.

### Check a single hop

Run from the root of the [prepared core module](#rebuild-and-replay).
Both queries exit 10, which means the answer is partial.

```sh
file=src/main/kotlin/org/http4k/core/Uri.kt
kast callers --name of --file "$file" --line 15 --json
kast walk --name of --file "$file" --line 15 --relation callers --depth 1 --json
```

On main the first command found 88 uses across 65 callers. The walk
returned zero records. On the branch the walk matched all 88, including
multiplicities, by caller ref, file, line and attribution within the same
workspace. The reference at `lens/BiDiMapping.kt:78` remains unproven
in the callers answer. It contributes no call edge. The walk retains
an omission for unsupported items and makes no claim of completeness.

### Check all fifty

Both runs used the same source tree, warm disk caches and a fresh
Host and coordinator per build. The control used main
`3f8b5612a2c8761052108eeafa6cec6203393f06`, Kast `0.0.6318`.
For the branch, build `:runtime:hosted:hostedPlugin` at `f1f7330c8`.
We used a private Linux mount namespace to supply this plugin to the
workspace and its `contract`, `wire` and `traversal-contract` jars to
the coordinator in the same installation. We checked the hosted contract
before each run and the plugin digest before and after. The tables
identify the base installation, code revision, plugin tree and raw
answer hashes. There is no timing comparison between these builds.

For each entry in `ci_routes.core_catalog()`, run the walk above with
each labelled declaration's name, file and line and `--depth 4`. Keep
exits 0 and 10. Compute `ci_routes.record_digest(walk)` and
`ci_routes.walk_support(case, label, walk)` on each JSON result.
The latter requires a continuous path that agrees with both Kast and
the compiler at every hop, with the globally shortest length. Count
each test once per change set. A report can support a proof of a path
even when it cannot establish the absence of other paths.

All 50 control walks matched the original study in normalized records,
gaps, limitations, state and supported tests. Exactly the ten failed
walks changed on the branch. All ten still reported partial coverage.
Seven sets gained support. Set 02 alone gained 167 paths. Reproduce the
counts from this directory with Python.

```python
import csv
from collections import Counter
from pathlib import Path
import ci_routes, route_report

def read(path):
    with Path(path).open() as rows:
        return list(csv.DictReader(rows, delimiter="\t"))

def proofs(walks):
    evidence = {"COMPLETE": set(), "PARTIAL": set()}
    for row in walks:
        name, tests = row["case"], set(row["shortest_tests"].split()) - {"-"}
        assert tests <= ci_routes.lookup(name).expected.keys()
        evidence[row["state"]].update((name, t) for t in tests)
    required = sum(len(c.expected) for c in ci_routes.core_catalog().values())
    full, partial = evidence["COMPLETE"], evidence["PARTIAL"]
    print(len(full), len(partial - full), required - len(full | partial))
    print(Counter(r["failure"] for r in walks), sum(int(r["records"]) for r in walks))
    return full | partial

prior = read("core-routes-main-queries.tsv")
base, branch = (read(f"core-walks-{arm}.tsv") for arm in ("control", "branch"))
print(route_report.compare_walks(prior, base))
print(route_report.compare_walks(base, branch))
old, new = proofs(base), proofs(branch)
print("added", len(new - old), "lost", len(old - new))
```

### Did the fix change work on the fixed Host check?

We ran [Host work](../host-work/README.md) on the repository's
`affected-small` command. This checks a different operation, so it
cannot measure the performance of a caller walk. The two branch commits
with the reader fix were present at `b45942246`. Main was `3f8b5612a`.
The answers had the same SHA-256 in all four runs
(`23de9414fb07f86b82a85d114e688d5ccdf445a3d8072691e5915f83924d6dbe`).

| Launch order | Build | First steps | Repeat steps | First seconds | Repeat seconds |
| --- | --- | ---: | ---: | ---: | ---: |
| 1 | Installed main | 77,602,196 | 8,736,421 | 68.8 | 2.8 |
| 2 | Checkout | 77,599,310 | 8,743,675 | 71.9 | 4.1 |
| 3 | Checkout | 77,609,177 | 8,740,516 | 69.1 | 2.5 |
| 4 | Installed main | 77,605,823 | 8,743,402 | 60.2 | 2.5 |

Work changed by less than 0.1% in both orders. The repeat clock
disagreed with the counts in the first pair. A test run shared part
of that checkout measurement. We repeated in reverse order without
other tests and the repeat times matched. First queries took longer
on the branch in both pairs. The IDE logged a missing
`CollectAdditionalSourcesExtension` class in the Kotlin compiler
plugin cache on both builds. Both delivered complete answers. These
times are too variable to support a speed claim.

Run `mise run host-work measure` with `--installed`, then with no flag,
then with `--again`, then with `--installed --again`. The default
comparison uses an older historical record. To compare these runs,
load the four new files with `records.load_records` in
`experiments/host-work` and call `host_work.print_comparison` with the
same scale on runs 1 and 2, then on 4 and 3.
