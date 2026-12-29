# When does Kast save agent work?

A CI engineer wants to run the tests that reach any of five changes and
explain each choice in review. An answer has to cite a shortest chain of
calls from every selected test. On KotlinPoet, giving the agent five Kast
caller walks **more than halved delivery time in two passes**. The gain
in complete plans was large. The gain on any one test was small.

| KotlinPoet | Pairs | Exact plans, source → Kast | Total minutes, source → Kast | Less time |
| --- | ---: | ---: | ---: | ---: |
| First pass with two submissions | 17 | 5 → 14 | 126.83 → 51.76 | 59.2% |
| Reverse launch order | 18 | 4 → 16 | 143.96 → 52.54 | 63.5% |

Average usable work rose from **98.78% to 99.70%** in the first row
and **99.02% to 99.73%** in the second. Each set gets equal weight.
A usable answer needs a shortest chain for the test. Extra tests and
malformed rows count against the score.

**The baseline matters.** The original source shells had no Kotlin
compiler. Fresh agents with the [compiler and resolved dependencies](compiler-access.md#screen-result)
solved **six of six** plans without Kast. On the same sets,
the earlier source agents solved one of six in each pass. That
screen closed the compiler comparison. In a [separate timing pair](compiler-access.md#one-fresh-timing-pair),
both solved the task. Source took 129 seconds and Kast 195, including
queries. The gains above apply to teams starting from source
and a test inventory. They do not show
an advantage over a ready compiler or an existing analysis script.

These are fresh Sol 6.2 low participants. Both sides could script the
same source and test inventory. Add all query time, time spent on wrong
answers and one measured workspace wait per project. Charge a startup
on **every** plan and the time reductions are 45% and 53%. One source
participant declined after reading the first assignment for set 09.
The registered first pass counts the missing plan as a failure with the
full time penalty (5 versus 15 of 18). The first row removes both sides
of that pair to compare actual delivery time.

The [two passes](ci-routes-results.md) cover the same 18 sets.
Of the 17 with all four submissions, Kast got **13 exactly right
twice**, source two. Kast finished sooner on every one with equal
or higher quality both times. The 90 walks returned the same normalized
records on the two installed main builds. Even so, 39 reports were
partial. Kast cannot guarantee a complete test list from these walks.

## How much startup can the workflow afford?

Subtract measured agent and walk time with Kast from source time and
divide by the number of pairs. Total time breaks even at **269 seconds**
of startup per plan on the first pass and **308 seconds** on the repeat.
The measured waits were 69.587 and 53.756 seconds with on-disk caches.
A machine resolving dependencies for the first time could take longer.
The comparison starts with the tool installed.

For a five-minute review window, the first pass produced 12 exact plans
with Kast and zero with source. The repeat produced 14 and zero. Allow
ten minutes and those counts become 14 versus five and 16 versus four.
These are retrospective counts. In each per-set file below, count exact
answers finishing inside the window after adding a full startup to every
Kast row. The participants actually had 25 minutes. A shorter instruction
might change their approach.

## Does the all-or-nothing rule create the difference?

These are descriptive checks added after both runs. The table shows
counts of plans that meet each independent rule. A selection can be
correct even with a broken explanation. A test can reach the changed
code through a path different from the one in a submission.

| Acceptance rule | First 17, source → Kast | Reverse 18, source → Kast |
| --- | ---: | ---: |
| Every test and explanation exact | 5 → 14 | 4 → 16 |
| Correct test list, ignore explanations | 7 → 16 | 5 → 17 |
| No omitted required tests, allow extra tests | 7 → 17 | 5 → 18 |
| Include all required tests observed entering a change | 9 → 17 | 7 → 18 |
| At least 99% of the work usable | 11 → 16 | 14 → 17 |
| At least 95% usable | 16 → 17 | 17 → 18 |

With a 95% threshold both groups are near the ceiling. The stronger
case for Kast is getting a complete list ready to review sooner.
Neither arm left any observed change without at least one selected test
in these submitted pairs. [Runtime checks](ci-example.md) cannot predict
the number of regressions found.

To reproduce the table, use the [first](routes-main-cases.tsv) and
[repeat](routes-repeat-cases.tsv) per-set files, omitting set 09 only
from the first. The [replay commands](ci-routes-results.md#reproduce-the-repeat-checks)
print `exact`, `exact_selections`, `no_omissions`, `quality_at_least_percent`
and `setup_each_time`. For the first pass use `both_submitted`. For observed calls, run
`python3 route_execution.py report TABLE.tsv` on each full submission
ledger and count sets absent from `omitted_entered_by_case` for each arm.

## Does the result hold in a second Kotlin project?

On [ten http4k plans](core-routes.md#what-happened-on-all-ten-http4k-sets)
only one Kast participant and no source participant got everything
right. Each side missed two required tests. Mean usable work rose
from 82.02% to 85.27%. With one setup Kast saved 6% of total time.
With a setup per plan it took 11% longer. Ten of 50 walks failed
without returning records.

Both groups included many tests that relied on implicit Kotlin
operators. Excluding all tests with such paths lifted both groups
above 98% usable work. The large KotlinPoet gain is specific to a
workflow and codebase. It does not yet generalize to HTTP code.

The ten failed walks exposed a [reader bug](core-routes.md#what-changed-when-we-fixed-the-reader).
After the study, we fixed it on the branch and replayed all 50 queries.
Kast then supplied a shortest path for **1,509 of 1,892** required
decisions, up from 1,172. All ten repaired answers remained partial.
We have no agent results with this fix.

In [four new pairs with identical reports](recipe-check.md#did-the-guidance-transfer-to-http4k),
one agent received the skill's advice on tracing tests. Those agents
finished 14.5% sooner overall and chose zero extra tests versus 103.
They also omitted 11 required tests versus nine. Keep the advice
about checking gaps. These four observations give no assurance that
the shorter lists are safe to use on their own.

## What did agents spend?

The Sol sessions above did not expose model usage or charges. The
[price analysis](productivity.md) uses a different instrument. It
replays recorded session prices from 432 Claude Code caller reviews,
including unsuccessful attempts, using the models, Kast versions
and token pricing in the original studies. These numbers exclude
hosting and human review.

| Sonnet 5.6, 24 batches each | Verified batches | Tokens, millions | Dollars per verified batch | Reduction |
| --- | ---: | ---: | ---: | ---: |
| http4k | 22 → 24 | 3.63 → 1.68 | $0.205 → $0.090 | 56% |
| Konsist, clarified prompt | 19 → 24 | 4.48 → 2.69 | $0.294 → $0.142 | 52% |

Kast cost less on 47 of these 48 matched cases. Restricting the
comparison to batches both sides got right still left savings of 51%
and 40%. Leaving out any one case kept the savings per verified batch
above 48% on both projects. Names with many unrelated matches gave
the largest savings on http4k. That trend was inconclusive on Konsist.

For a check with **identical verified work**, take only the
[large caller reviews](productivity.md#what-did-the-largest-verified-reviews-cost)
with over four functions and over 56 call sites. Both Sonnet arms
verified every one of the 157 lists in these 12 batches. Kast cost less
on all 12. Total spend fell 44.9% on http4k and 25.1% on Konsist.

The extra report can cost more for small tasks. On a different http4k
diff review, Haiku 5.5 spent $0.00212 per broken call found with
source and $0.00232 with the report, despite making fewer tool calls.
Do not infer a price from command counts, seconds or tool output size.

An [installed skill study](productivity.md#what-did-an-installed-skill-change)
let Sonnet decide whether to use Kast. It covered inferred types, untested
functions and rule baselines. Kast delivered 20 trusted answers versus
14 from source, at $0.378 versus $0.991 per trusted answer. Its sessions
took **longer** in total, 56 versus 45 minutes. Price and delivery time
can move in opposite directions.

## Why use this task?

[Package inventories](package-review.md), [Java overload patches](overloads.md),
[Kotlin builder patches](builders.md), [three-hop CI selection](test-impact.md)
and [Java CI plans](java-routes.md) all left too little room in the
source screen. In [two fresh Java pairs](java-routes.md#two-fresh-timing-pairs),
compiler-equipped agents delivered identical plans in both arms.
Kast took 28% longer with ready workspaces. Keep these timing pairs
and the screens out of the Kotlin results. The [raw tool comparison](output-comparison.md)
covers a different question, how precise a caller list can be without
a model.
