# What did a verified caller review cost?

**On http4k, Sonnet spent 9 cents per verified batch with Kast and 21 cents with source tools alone.**
On Konsist with the clearer instructions it spent 14 cents and 29 cents, respectively.
Even on the 22 http4k batches both arms got right, Kast reduced total spend from $4.09 to $2.01.

A batch asks for the direct callers of 5 to 26 functions. One wrong or uncertain list keeps
the whole batch out of the verified count. Each list must match the compiler's set of
`path:line` pairs exactly and the agent must mark it complete. A confident wrong answer fails.
The price per verified batch divides **all** session spend, including failed attempts, by that count.
It measures the cost of delivering this mix of reviews. It does not predict the price of retrying a specific failure.

## All attempts

Each cell runs from **source only → source plus Kast**. Both arms could search source and run scripts.
The second could also use Kast and received its instructions. The session cost includes those instructions.

| Study and agent | Verified batches | Total tokens, millions | Total list price | Price per verified batch | Reduction per verified batch |
| --- | ---: | ---: | ---: | ---: | ---: |
| http4k · Sonnet 5.6 | 22 → 24 of 24 | 3.63 → 1.68 | $4.51 → $2.16 | $0.205 → $0.090 | 56% |
| Konsist, clearer rules · Sonnet 5.6 | 19 → 24 of 24 | 4.48 → 2.69 | $5.59 → $3.42 | $0.294 → $0.142 | 52% |
| http4k · Haiku 5.5 | 40 → 65 of 72 | 12.66 → 9.62 | $1.06 → $0.72 | $0.0266 → $0.0110 | 58% |
| Konsist · Haiku 5.5 | 17 → 63 of 72 | 16.71 → 9.59 | $1.52 → $0.68 | $0.0896 → $0.0107 | 88% |
| Konsist, original rules · Sonnet 5.6 | 12 → 22 of 24 | 4.86 → 2.50 | $5.77 → $3.11 | $0.481 → $0.141 | 71% |

The last row uses an ambiguous prompt about overrides and documentation. Prefer the clearer repeat for Sonnet.
Konsist used the same cases twice. Haiku made three attempts per case. No row has more than 24 distinct cases.
The [Konsist study](name-frequency-konsist.md#amendment) explains why it repeated the first Kast arm.
The void sessions contribute to neither arm here.

### Does the saving depend on source failures?

Restricting Sonnet to pairs where **both** delivered a verified batch gives a useful sensitivity check.
It selects on success, so keep the full table above for planning.

| Same verified work | Pairs | Source | With Kast | Spend reduction |
| --- | ---: | ---: | ---: | ---: |
| http4k | 22 | $4.093 | $2.013 | 51% |
| Konsist, clearer rules | 19 | $4.286 | $2.576 | 40% |

The task is especially costly when a search returns many namesakes. In the [http4k study](name-frequency.md#cost)
Sonnet spent $0.256 per common-name case with source and $0.068 with Kast. For rare names the gap was
only $0.084 against $0.064. On Konsist the trend across name frequencies did not meet the registered threshold.

### What did the largest verified reviews cost?

Use the [corpus size rule](corpus.md#admit-a-task) to select reviews
before checking prices. Require more than four functions **and** more
than 56 call sites. That picks out exactly the six wide cases on each
project. This is a retrospective breakdown of the rows above. These
reviews meet the size rule but have no room for an accuracy gain on
Sonnet. Both arms got every list right and marked it complete.

| Sonnet 5.6 | Lists | Call sites | Source tokens | Kast tokens | Source total | Kast total | Savings |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| http4k | 75 | 791 | 1,091,425 | 613,843 | $1.565 | $0.862 | 44.9% |
| Konsist, clearer rules | 82 | 711 | 730,958 | 471,223 | $1.286 | $0.963 | 25.1% |

Kast cost less in **all 12 paired reviews**. Leave out any one review
and the savings range from 40.5% to 51.8% on http4k and 19.8% to 27.6%
on Konsist. The dollar differences leave room for an average of **11.7
cents** and **5.4 cents** of additional infrastructure cost per review,
respectively, before those savings disappear. This divides the difference
in recorded prices by six. The studies did not meter that infrastructure.

On the same size filter, Haiku delivered 8 versus 13 verified batches
on http4k and 5 versus 16 on Konsist across 18 attempts per arm.
On http4k its total price fell only 4.5%, from $0.254 to $0.242.
Kast used more tokens there and the number of misleading lists rose from
one to four. The lower cost per verified batch depends on how many reviews
pass. Keep the three attempts per case together.

Reproduce the size filter and leave-one-out ranges from this directory.

```python
from pathlib import Path
from change_sets import SOLVED, Size
from name_frequency import Arm, cost_stability, productivity, read_ledger

for file in ("name-frequency.tsv", "name-frequency-konsist-clear-rules.tsv", "name-frequency-konsist.tsv"):
    rows = read_ledger(Path(file))
    for model in sorted({r.model for r in rows}):
        group = [r for r in rows if r.model == model]
        productivity(group)
        wide = [r for r in group if Size(r.functions, r.calls).exceeds(SOLVED)]
        assert set(r.case for r in wide) == {r.case for r in group if not r.in_frequency_set}
        first = [r for r in wide if r.arm == Arm.SOURCE and r.run == 1]
        print(file, model, sum(r.functions for r in first), sum(r.calls for r in first))
        print(productivity(wide), cost_stability(wide))
```

### Does a single case drive the result?

Sonnet spent less with Kast on 47 of 48 cases across http4k and the clearer Konsist run,
before considering whether the answer was right. Removing any one case still left at
least a 49% reduction in cost per verified batch on both projects.

| Study and agent | Cases where Kast cost less | Reduction leaving out one case at a time | Middle 95% of resampled reductions |
| --- | ---: | ---: | ---: |
| http4k · Sonnet 5.6 | 24/24 | 52–59% | 46–65% |
| Konsist, clearer rules · Sonnet 5.6 | 23/24 | 49–53% | 45–58% |
| http4k · Haiku 5.5 | 20/24 | 53–61% | 46–68% |
| Konsist · Haiku 5.5 | 22/24 | 85–90% | 80–94% |

The last column varies the mix of cases. Within each of the four groups (rare, medium,
common and wide), sample six cases with replacement. Keep each case's two arms and
all repeats together. Recompute total spend divided by verified batches for each arm
and then the percentage reduction. Repeat 20,000 times with seed 20261222. Every draw
had verified batches in both arms. This exploratory bootstrap describes sensitivity
within these workloads. It cannot account for other repositories, models or prices.

## What did an installed skill change?

The separate [tool suites](tool-suites.md#comparison-the-result)
let Sonnet choose whether to invoke Kast. They covered inferred return
types, functions without direct test calls, and rule baselines. Divide
the published total session price by the number of trusted answers
(exact and marked complete). Count the spend on failures too.

| 20 cases in each arm | Trusted | Model spend | Dollars per trusted answer | Summed session minutes |
| --- | ---: | ---: | ---: | ---: |
| Source | 14 | $13.88 | $0.991 | 45 |
| Kast and its skill | 20 | $7.56 | $0.378 | 56 |
| Kast plus a pointer to a skill section | 18 | $8.37 | $0.465 | 91 |

Kast cut total spend by about 46% and spend per trusted answer by
about **62%**. The sessions took longer in aggregate. They ran
concurrently on a shared host. Report both time and price, since they
can move in opposite directions. Telling the agent which section to
read had a higher price and two fewer trusted answers than Kast alone.

These are calculations from the [published totals](tool-suites.md),
rounded to cents and minutes. The raw receipts for that study are
outside this checkout. The 60 counted sessions used Kast 0.0.6305,
main `4c580bcbb4eb49cc0437269cabbdfebfe60d8cea`, and skill `831549d5e`.
They are separate from the 432 caller reviews and from the Sol runs.

## Which tasks justified the extra report?

Two other historical http4k studies with Haiku 5.5 low and Kast 0.0.5729
help define where the savings apply. They use different tasks and success
criteria. Keep them out of the caller review totals.

| Work delivered | Source | With Kast | Source price per success | Kast price per success |
| --- | ---: | ---: | ---: | ---: |
| [All lists exact in a wide change](change-sets-haiku.tsv) | 11/18 | 16/18 | $0.04553 | $0.00993 |
| [Identify a broken call in a diff](gate-d-d6-haiku.tsv), report only | 39/44 | 44/44 | $0.00212 | $0.00232 |
| Same diffs, report with instructions | 39/44 | 44/44 | $0.00212 | $0.00244 |

For the [six wide changes](corpus.md#first-comparison-21-december-2026),
sum `usd` within each arm and divide by the number of rows with `solved=true`.
Each change had three runs. For [Gate D](README.md#gate-d), sum `usd` within
each condition and divide by the sum of `found`. Both comparisons use the
same 44 plain reviews. That task cost **more** per broken call found with
Kast, even though the report arm used only 50 tool calls against 68 for
source. The gain in detection missed the original significance threshold.
Counting tool calls alone would give the wrong conclusion about price.

## Reproduce the calculation

The caller review calculation uses 432 recorded sessions, analyzed on 29 December 2026.
It leaves the original registered tests and their conclusions unchanged. In particular,
the [clearer Sonnet run](name-frequency-konsist.md#results-of-the-second-run) did not establish a reliability gain.
These are low-effort Claude Code session prices. They exclude machine setup, hosting and human review.
The studies did not measure time saved by a developer or the cost of an entire repair.

| Records | Workspace revision | Kast used in those sessions |
| --- | --- | --- |
| [http4k](name-frequency.tsv) | [3200e873](https://github.com/http4k/http4k/commit/3200e87303028fd098792f49eca11711aa678037) | [1.0.2](compiler-oracle.md#results-on-kast-102-28-december-2026), reported 0.0.6083, main `24af03e41672f0f108771fa6446679e3b8b4d2f8` |
| [Konsist](name-frequency-konsist.tsv) and [clearer repeat](name-frequency-konsist-clear-rules.tsv) | [d292a43d](https://github.com/LemonAppDev/konsist/commit/d292a43d7bc25b6558a692bd4bf8a8b2e4042cda) | [0.0.5729](https://github.com/amichne/kast/tree/developer-v0.0.5729), tag commit `c74e9e3d8f523e4d916e2fbf509b6f3982e3fa59` |

Run from this directory. The [calculator](name_frequency.py) pairs each model by case and repeat.
It rejects a missing arm, a repeated session or mismatched workloads. It reads the recorded dollars
directly because cached and uncached tokens have different prices.

```sh
python3 name_frequency.py productivity --ledger name-frequency.tsv
python3 name_frequency.py productivity --ledger name-frequency-konsist.tsv
python3 name_frequency.py productivity --ledger name-frequency-konsist-clear-rules.tsv
for file in name-frequency.tsv name-frequency-konsist.tsv name-frequency-konsist-clear-rules.tsv
do
  python3 name_frequency.py stability --ledger "$file"
done
```
