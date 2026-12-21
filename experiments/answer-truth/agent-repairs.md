# Did Kast help agents finish Kotlin repairs?

**Requesting a Kast query did not improve verified completion on this sample.**
Sol verified the same 45 of 48 patches with either assignment. Luna verified
33 with source tools alone and 31 when asked to use Kast. Both runners used
more visible text in the paired comparison. These results do not establish
that Kast harms completion or that the two assignments are equivalent.

We tested [Kast 0.0.5696](https://github.com/amichne/kast/commit/eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d).
Kast queries saw each project's clean starting tree. Shell tools saw the
agent's own edits. The [separate long-task study](agent-long-task-plan.md)
had no qualifying pair at 200,000 visible tokens on one task.

## Which patches passed?

On 16 issues, each runner made three fresh attempts per issue with source tools,
three with optional Kast and three with a request to query Kast. The main
comparison pairs source and requested attempts by runner, issue and round.
The [plan](agent-repair-plan.md) fixes the grading and comparisons. Enrollment
stopped on December 21 when the study shifted to larger tasks.

Read each arrow as source alone → requested Kast. All percentages below are
changes in the geometric mean of paired token ratios.

| Runner | Verified | All pairs | Pairs where both verified | Total tokens | Tokens per verified repair |
| --- | ---: | ---: | ---: | ---: | ---: |
| Sol 6.2 low | 45/48 → 45/48 | +3.8% | +3.2% (45) | 476,304 → 484,637 | 10,585 → 10,770 |
| Luna 6 high | 33/48 → 31/48 | +5.7% | +4.9% (28) | 526,789 → 541,814 | 15,963 → 17,478 |

A verified repair passed a separate build of the submitted production patch.
We required the reference test names, their multiplicities and the same
pre-existing skips. The grader ran selected suites on http4k and the full JVM
suite on KotlinPoet, including checks the participant could never see.
A public check could compile a different edit. [On import aliases](agent-repair-examples.md#import-aliases),
three Sol patches passed all three new checks and broke an existing test.

Across all three assignments, 41 of the 265 submissions that passed a
public check or compiled successfully still failed a grading test. Five
of 16 submissions without an exact public check passed grading. The remaining
seven submissions failed compilation in both checks.

For Luna, 28 pairs passed in both assignments, five only with source, three
only with requested Kast and 12 in neither. Among the 15 source failures,
12 failed tests and three failed to compile. Among the 17 requested failures,
16 failed tests and one failed to compile.

## Did any issue improve on both measures?

**Neither runner improved both measures on any of the 16 issues.** Sol passed
all three source attempts on 15 issues. Only the import-alias issue left
room to improve, and neither assignment solved it. This limited the study's
ability to detect a gain on harder work.

Luna improved on [typed copies](agent-repair-examples.md#typed-copies), from 0/3 to 2/3
with 32.8% more text. It verified fewer patches on DynamoDB validation, raw
mail delivery and expression indentation. The other 12 issues tied.

We compared the number verified per issue across its three rounds and the
geometric mean of the three paired token ratios. A joint gain requires more
verified patches and less text on the same issue. The four two-sided sign
tests use issues as observations, discard ties and apply Holm adjustment.
Shared source files can make the issue results dependent. The small number
of issues and the early cutoff make these exploratory estimates.

Both runners used less text on six issues and more on ten. The four
Holm-adjusted p-values were all 1.00. Leaving out one issue at a time,
the paired token increase ranged from 2.5% to 5.5% for Sol and 3.6% to 8.0%
for Luna. These are sensitivity checks. They give no confidence interval.

| Project | Sol verified | Sol text | Luna verified | Luna text |
| --- | ---: | ---: | ---: | ---: |
| http4k, six issues | 18/18 → 18/18 | +2.5% | 13/18 → 11/18 | −3.5% |
| KotlinPoet, ten issues | 27/30 → 27/30 | +4.7% | 20/30 → 20/30 | +11.6% |

On http4k, Luna's smaller exchanges came with two fewer verified repairs.
Tokens per verified repair rose from 20,323 to 22,808.

## What changed the token totals?

The 288 main submissions used 3,041,315 visible tokens. An attempt averaged
10,560 tokens and ranged from 3,339 to 29,726. We counted the assignment,
task, commands, edits and returned text after clipping, including diagnostics
and the final acknowledgment, with `o200k_base`. The interface does not expose
private reasoning, repeated context, provider-loaded tool definitions or
billing. The [earlier caller studies](agent-studies.md#how-much-text-did-the-tools-return)
counted tool output before clipping.

Totals give long attempts more weight. The paired comparison gives each pair
equal weight. All attempts count toward tokens per verified repair, including
failures. Selecting only pairs where both succeeded can change the result.

| What counts | Sol total difference | Sol paired | Luna total difference | Luna paired |
| --- | ---: | ---: | ---: | ---: |
| All visible text | +8,333 | +3.8% | +15,025 | +5.7% |
| Exclude initial instructions | +2,429 | +2.5% | +9,121 | +4.8% |
| Also exclude explicit help replies | +2,429 | +2.5% | −14,915 | −0.9% |

The request added 123 visible instruction tokens per attempt, or 5,904 per
runner. Sol never requested help. Luna requested it in 36 of 48 assigned
attempts. Help accounted for 24,036 of Luna's 46,408 Kast reply tokens.
[Subtracting text](agent-repair-examples.md#how-much-of-this-change-came-from-setup)
keeps the grades and the commands that asked for help. It cannot tell us how
an agent would have acted under different instructions. We canceled the
separate wording comparison.

## Did an agent use Kast?

All 96 requested agents queried Kast. Sol made 55 non-help requests and
Luna made 75. A command can exit successfully and return no declaration.
A text match can also appear in a file that contains resolved uses.

Before the first public check, Kast showed a resolved declaration or use
in a file touched by both the reference patch and the submission in 93
of 96 requested attempts. Of those 93, 74 verified. In 47 attempts a
resolved result introduced at least one matching filename and path in the
recorded exchange. In 36 the name had appeared earlier. For 10, omitted
output made the order uncertain. This timing cannot tell us why the agent
edited the file.

No agent queried Kast in the 96 optional attempts. Sol verified 46/48 with
optional access and Luna verified 29/48. Paired text changed by +2.0% and
−1.1% respectively compared with the same source attempts. Those differences
cannot be attributed to a lookup.

## What stayed separate?

The 12 submissions on the KotlinPoet companion extension cover two rounds
only. All 12 verified. Sol used 14,037 tokens with source tools and 15,485
with requested Kast. Luna used 21,842 and 26,952 respectively.
The eight earlier setup pilots on two other issues used
different assignments. Neither group enters the 16-issue comparison. The
planned context-name issue and later comparisons received no submissions.

## Reproduce the comparisons

From `experiments/answer-truth` with Python 3.12 or newer, use the explicit
cutoff to validate all 300 post-pilot assignments and keep the extension
separate. The original schedule called for 18 complete issues.

```sh
python3 agent_repairs.py --cutoff
python3 repair_diagnostics.py --cutoff
python3 repair_diagnostics.py --cutoff --tokens
python3 repair_diagnostics.py --cutoff --setup
python3 repair_diagnostics.py --cutoff --pairs
python3 repair_diagnostics.py --cutoff --run r171c
```

The [tasks](agent-navigation/repair-tasks.tsv) identify each starting tree,
upstream change and grading inventory. The [prompts](agent-navigation/repair-prompts.json)
include templates for unused comparisons. Use the [submission table](agent-navigation/repair-runs.tsv)
for observed assignments. Join [test comparisons](agent-navigation/repair-checks.tsv),
[queries](agent-navigation/repair-queries.tsv), [resolved paths](agent-navigation/repair-paths.tsv)
and [file history](agent-navigation/repair-history.tsv) by attempt ID. The
[five worked examples](agent-repair-examples.md) explain individual rows.
