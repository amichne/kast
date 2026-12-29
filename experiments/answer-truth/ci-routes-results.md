# How quickly did agents deliver a correct CI plan?

**Reverse-order check.** All 36 new participants submitted. Kast
delivered **16 exact plans against four in 63.5% less time** including
query time and one startup. Among the 17 sets with four submissions,
Kast delivered 13 exact plans twice, source two. See the
[repeat and evidence check](#did-the-gain-repeat).

**KotlinPoet, first pass.** With Kast, agents returned 15 exact plans in
18 attempts. With source tools, they returned five. One source agent
[declined after opening its task](ci-routes.md#handling-a-declined-assignment).
Taking **that entire pair out**, Kast delivered **14 exact plans against
five in 59% less time**, including every query and one workspace startup.
The change in the average fraction of correct work was much smaller,
**+0.92 percentage points** among the 17 pairs with two submissions.

A plan lists every test within four calls of any of five changes, along
with file and line evidence for a shortest path from each test. An exact
plan needs the entire right list and a valid shortest path for **every**
test. The [plan and admission screen](ci-routes.md) fixed 18 sets of
changes before the comparison. The independent Kotlin compiler key
accepts ties. The screen and timing tracer are separate.

[Submitted answers](routes-main.tsv) · [Results by set](routes-main-cases.tsv)
· [All 90 walks](routes-main-queries.tsv) · [Runtime check](ci-example.md)

## Accuracy

The first two columns count every scheduled attempt. The last two
remove set 09, including its correct Kast answer. The missing source
answer alone accounts for 604 omissions and 25 minutes of scored time.

| Measure | Source, 18 | Kast, 18 | Source, 17 | Kast, 17 |
| --- | ---: | ---: | ---: | ---: |
| Exact plans | 5 | 15 | 5 | 14 |
| Exact lists before checking explanations | 7 | 17 | 7 | 16 |
| Mean usable fraction per set | 93.290% | 99.713% | 98.778% | 99.697% |
| Shortest valid proofs | 9,641 | 10,309 | 9,641 | 9,705 |
| Required proofs | 10,331 | 10,331 | 9,727 | 9,727 |
| Omitted tests | 641 | 0 | 37 | 0 |
| Extra tests | 26 | 13 | 26 | 13 |
| Disconnected paths | 42 | 22 | 42 | 22 |
| Longer paths | 7 | 0 | 7 | 0 |

The primary score divides valid proofs by required tests plus extra tests
and invalid rows. No submission had malformed rows. Give each set one
vote. The registered two-sided sign test found 13 sets better with Kast,
zero worse and five tied (p = 0.00024). The mean gain was 6.42 percentage
points, the median 0.43. For exact plans, 10 improved, none regressed
and eight tied (exact McNemar p = 0.00195).

* With two submissions, 12 scores improved, none regressed and five
  tied (p = 0.00049). The median gain was 0.42 points. Nine additional
  plans passed in full (p = 0.00391). Dropping any one more pair left a
  mean gain of 0.76 to 0.98 points.
* Outside the six sets used for screening, nine scores improved, none
  regressed and three tied (p = 0.00391). Kast got 10 of 12 plans
  exactly right, source three. Removing 09 leaves nine against three.
* Excluding the [implicit operator cases](ci-routes.md) from both arms
  removes 34 required proofs across the 18 sets. That leaves 16 exact
  plans with Kast and five with source. This is a sensitivity check.

The same tests and call paths recur. These are paired observations on
one project. They do not provide thousands of independent trials.
The secondary comparisons are descriptive. Several easier task families
[failed admission](corpus.md) before this one.

## Delivery time on the 17 submitted pairs

| Measure | Source | Kast |
| --- | ---: | ---: |
| Shell commands | 649 | 324 |
| Agent time, minutes | 126.83 | 41.96 |
| Query time, minutes | 0 | 8.65 |
| Startup once, minutes | 0 | 1.16 |
| Total minutes | 126.83 | 51.76 |
| Verified proofs per minute | 76.0 | 187.5 |
| Minutes spent per exact plan | 25.37 | 3.70 |
| Exact plans per hour | 2.37 | 16.23 |

Clock each agent from first task read to submission. Add all five serial
walks per Kast attempt and 69.587 seconds once to ready the repository
with existing on-disk caches. Count the time spent on wrong answers.
Totals sum the time of individual deliveries. Up to three independent
agents worked concurrently. These rates describe this workload and do
not predict calendar time for a team.

Kast was faster on all 17 pairs with equal or better scores, even
charging the measured startup on **every** set. That repeated charge
leaves a **45%** reduction in total time. Before startup the median
paired time ratio was 0.377. The aggregate ratio ranged from 0.369 to
0.417 after removing any one pair. Even the five sets both got exactly
right took 17.79 minutes with Kast against 38.80 with source before
startup. With all 18 attempts, including the missing answer's penalty,
the scored totals were 55.11 and 151.83 minutes including one startup.

These Sol sessions provide no token or dollar receipts. To break even
on spend per exact plan in the submitted pairs, Kast's **total** spend
could be 14/5 = 2.8 times source spend. The threshold alone cannot
show a saving. [Recorded model costs](productivity.md) come from
different models and tasks.

## What mattered in real test runs?

Across the submitted pairs, 8,749 required selections actually entered
a changed function during [the JUnit run](ci-example.md#check-every-kotlinpoet-set).
Source omitted 20 of these and Kast omitted none. For example,
`memberNameBuilder` was missing on set 02 and entered three of its
changes. Both arms still selected at least one test for each of the
84 observed changes. Including set 09 adds 461 source omissions and
five entirely uncovered changes, all from the missing answer.

An entry cannot establish that an edit would break a test. Execution
also reached changes outside the static four-call rule. A perfect score
does not certify a safe CI subset.

## Where Kast still failed

* On set 06 the agent followed implicit `invoke` calls such as
  `TypeVariableName("T")`. The task counted explicit named calls.
  This accounted for 13 extra tests and 20 disconnected proofs.
* On 03 and 15 both test lists were correct with Kast. One path in each
  started in an overloaded helper, skipping the call from the test.
  In `UtilTest.stringLiteral`, the first citation was line 146. The
  test starts at line 59 and calls the helper at line 63.
* Of 90 walks, 51 were complete and 39 partial. Every set had a partial
  walk. At the requested citation granularity, 5,401 proofs had support
  from a complete report and 4,930 only from partial reports. All had
  at least one match. A partial result still offers no guarantee of
  coverage on a new query.

## Audit the first pass

On 29 December 2026, 36 fresh Sol 6.2 low sessions used KotlinPoet
`cfacd265062785a143e8540eca275999ff78ad43` and installed Kast
`0.0.6301` from main `35c69153880f978951b337b9255ef96f39bc9514`.
Source launched first on odd sets. Both arms could script the same
tree and test inventory. This shell had no Kotlin compiler. The
difference was supplying five Kast reports and their field descriptions.
This measures deliberate use of the reports. It cannot measure tool
discovery or attribute gains to changes in a skill.

Five participants checked their assignments before beginning and then
proceeded in the same sessions. Set 09's source participant declined.
There were no replacements. Starting with dispatch 20 we clarified
fixture ownership and how to read the task. See the
[protocol note](ci-routes.md#handling-a-declined-assignment).

Run in this directory with Python and Promptfoo 0.127.0. The replay
checks saved answers. Its own latency and costs have no bearing on
the measured deliveries. Expect 20 passes, 16 failures, zero errors
and exit status 100.

```sh
python3 route_report.py routes-main.tsv --queries routes-main-queries.tsv --cold-ms 69587
python3 route_execution.py report routes-main.tsv
ROUTE_SUBMISSIONS="$PWD/routes-main.tsv" promptfoo eval \
  -c promptfooconfig-routes.yaml --no-share --no-write --no-cache --no-table --max-concurrency 1
```

## Did the gain repeat?

On 29 December I reversed which arm launched first on each set, with
36 fresh Sol 6.2 low sessions. I restarted the workspace with its
existing disk caches and kept the same KotlinPoet snapshot and task
inputs. Main had advanced to `7e6f9ea88c4cf73005433e95d1000c2a1e3a4144`,
Kast `0.0.6308`. No participant needed replacement or missed the deadline.
The two passes use the same 18 cases. Keep them separate.

[Repeat submissions](routes-repeat.tsv) · [Results by set](routes-repeat-cases.tsv)
· [Walks](routes-repeat-queries.tsv) · [First reads](routes-repeat-reads.tsv)

| Repeat, all 18 pairs | Source | Kast |
| --- | ---: | ---: |
| Exact plans | 4 | 16 |
| Exact lists before checking explanations | 5 | 17 |
| Mean usable fraction per set | 99.020% | 99.726% |
| Valid proofs out of 10,331 | 10,248 | 10,310 |
| Omitted tests | 38 | 0 |
| Extra tests | 20 | 13 |
| Disconnected paths | 38 | 21 |
| Longer paths | 7 | 0 |
| Shell commands | 725 | 347 |
| Agent minutes | 143.96 | 43.40 |
| Query minutes | 0 | 8.24 |
| One startup in minutes | 0 | 0.90 |
| Total minutes | 143.96 | 52.54 |
| Verified proofs per minute | 71.2 | 196.2 |
| Minutes per exact plan, charging every attempt | 35.99 | 3.28 |
| Exact plans per hour | 1.67 | 18.27 |

The mean score rose 0.71 percentage points, the median 0.22. Fourteen
scores improved, four tied and none declined (two-sided sign p = 0.00012).
Twelve more plans passed in full, with no losses (exact McNemar
p = 0.00049). Outside the six sets used to admit the task, Kast got
**11 of 12** plans exactly right and source **one of 12**. Eleven scores
improved and one tied. No rows were malformed in either arm.

* **Same work.** Both agents got sets 01, 05, 08 and 17 exactly right.
  These deliveries took 34.19 minutes with source, 12.31 with Kast
  including queries, before startup. On set 09, previously missing,
  source got 598 of 604 proofs and Kast got all 604.
* **Accounting.** The median paired time ratio was 0.323 before startup.
  Dropping any single pair left the aggregate ratio between 0.344 and
  0.370 and the mean improvement between 0.58 and 0.75 points.
  Charging all 53.756 startup seconds on every set still left Kast
  faster on all 18 and reduced summed time by 53%. The measured saving
  is in agent delivery time. It cannot establish a dollar saving.
* **Longer chains.** Of 5,018 required paths three or four calls deep,
  source missed or misexplained 56 and Kast 20. On set 12 all 15 source
  omissions were four calls away. On the 1,964 direct paths the error
  counts were three and zero.
* **Remaining errors.** The set 06 operator error recurred with 13 extra
  tests and 20 broken explanations. The only other failure was the
  overload in `annotatedEquivalence` on set 02. The first citation was
  line 111 in a helper. The test calls that helper on line 89.
  Excluding the registered implicit operator paths leaves 17 exact
  plans against four and 14 improved scores.
* **Observed calls.** Both arms still selected a test for every one of
  the 89 changes observed at runtime. Of 9,210 required selections
  with observed entries, source omitted 18 and Kast none. Among the
  17 sets with four submissions, five such omissions recurred on the
  same set and test in both source passes. Three concern the same test,
  [`memberNameBuilder`](ci-example.md#the-same-test-in-set-02).

### Repeatability and report contents

For the 17 sets with all four submissions, Kast's score was higher
on both attempts on 10 sets and lower twice on none. Kast finished
sooner with at least equal quality on every one of those sets in both
passes. With set 09's original penalty, these counts become 11 higher
twice, none lower twice and 18 faster twice. Exactly 14 plans passed
twice with Kast and two with source when all 18 count.

The [record comparison](ci-routes.md#comparing-two-different-main-builds)
matched all 90 walks, with 40,416 records per pass. The states,
gaps, limitations, normalized records and tests supported by shortest
paths matched. The [read check](ci-routes.md#did-the-agent-read-the-supplied-reports)
observed access to all 90 JSON files inside the timed sessions. It
cannot show that a participant used every record. Changes in service
load, session randomness, launch order and query speed remain possible.

### Reproduce the repeat checks

Promptfoo 0.127.0 again returned 20 passes, 16 failures and zero errors
(exit status 100). The totals happen to match the first replay. The
distribution between arms changed.

```sh
python3 route_report.py routes-repeat.tsv --queries routes-repeat-queries.tsv --cold-ms 53756
python3 route_report.py routes-main.tsv --queries routes-main-queries.tsv --cold-ms 69587 \
  --repeat routes-repeat.tsv --repeat-queries routes-repeat-queries.tsv
python3 route_execution.py report routes-repeat.tsv
ROUTE_SUBMISSIONS="$PWD/routes-repeat.tsv" promptfoo eval \
  -c promptfooconfig-routes.yaml --no-share --no-write --no-cache --no-table --max-concurrency 1
```
