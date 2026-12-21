# When did Kast help the agent?

**On [16 short repairs](agent-repairs.md), asking for a Kast query did not
raise verified completion.** Sol 6.2 low passed 45/48 with either assignment.
Luna 6 high passed 33/48 with source tools and 31/48 with Kast requested.
Paired visible tokens rose 3.8% and 5.7% respectively. Only one issue had
any source-only Sol failures. No task qualified for a paired comparison
at 200,000 visible tokens in a single assignment.

**Reviewing Kotlin caller lists showed the clearest benefit.** With Kast available, Luna
got five more review packets right on http4k and six more on Kast's own code. The differences
remain uncertain. Sol got every packet right with either tool set. On both projects, the tools
returned less text with Kast on most packets for each runner.

Putting the command for a known declaration in the skill description changed how agents
started. With that example, each runner began with a successful direct lookup on 12 of 13
tasks, up from zero. Neither runner finished more edits in this comparison.

When agents could revise after a build, the two groups finished the same number of renames.
Kast also did not improve predictions of which test files would fail. Use a scoped lookup
to find callers and follow the test setup separately before narrowing a suite.

The repair study counts instructions, commands, edits and replies after clipping. The earlier
caller studies below count tool output before clipping. [Five worked examples](agent-repair-examples.md)
show when a useful lookup or a passing public check still led to a failed repair. The
[release study](agent-long-task-plan.md) asks whether any benefit persists
through a complete task that takes at least 200,000 tokens including tool replies.
The [OkHttp pilot](agent-okhttp-result.md) passed all 538 active consumer
checks while leaving 41 Java files in the library. Its 109,845 visible
tokens were insufficient for a paired comparison.

## Caller reviews and edits on 20 December 2026

Each cell shows **source tools → source tools plus Kast**. The agent chose what to inspect.
The treatment includes the prompt's guidance and tool availability. It includes every
session assigned to Kast, even if the agent chose other tools or a query failed.

| Task | Unit scored | Sol 6.2 low | Luna 6 high |
| --- | --- | ---: | ---: |
| [Find callers on http4k](agent-navigation.md) | Exact lists / 24 | 24 → 24 | 17 → 23 |
| [Review labelled lists on http4k](agent-review.md) | Perfect packets / 17 | 17 → 17 | 11 → 16 |
| [Review lists in Kast](agent-replication.md) | Perfect packets / 34 | 34 → 34 | 26 → 32 |
| [Change http4k APIs](agent-migrations.md) | Verified changes / 3 | 3 → 3 | 2 → 3 |
| [Rename two functions in Kast](agent-refactor.md) | First edits passing / 18 | 18 → 18 | 12 → 14 |
| Same sessions after feedback | Final edits passing / 18 | 18 → 18 | 15 → 15 |
| [Predict failing test files](agent-selection.md) | Exact sets / 20 | 20 → 19 | 15 → 15 |

A perfect review packet requires two correct caller lists, including every missing and
extraneous site. On the labelled http4k review Luna won six paired comparisons with Kast and
lost one. In the second repository it won eight and lost two. The two-sided exact McNemar
tests, adjusted for both runners within each review, gave p = 0.25 and p = 0.219 respectively.
An earlier http4k review used ambiguous headings. See the [prompt comparison](agent-review.md)
for the effect of counting an extra header as an edit. The guided navigation repeat also
tied on exact lists for both runners.

## How much text did the tools return?

The percentages give the fall in total inspection output, measured in `o200k_base` tokens.
The fractions count pairs with lower output when Kast was available.

| Task | Sol | Luna |
| --- | ---: | ---: |
| Labelled http4k review | 69.9% (16/17) | 65.9% (16/17) |
| Kast review | 61.2% (27/34) | 95.8% (34/34) |
| Two renames with feedback | 72.9% (16/18) | 61.0% (17/18) |

One Sol source search on the common name `of` generated more than 850,000 tokens. Removing
that pair lowered the reduction for renames to 12.2%. Output is counted before the client
can truncate it. These counts exclude hidden reasoning, tool arguments and other conversation.
They cannot measure total model use, cost or speed.

### Did the tools return less text when both agents succeeded?

Yes for most review and rename pairs. This additional breakdown uses only pairs where
both agents got the entire task right. Each fraction counts the pairs with strictly
less output in the Kast group out of those successes. For instance, on the second
review, Luna solved 24 packets in both groups. Kast returned less text on all 24.
On the six-change follow-up, the same pattern did not hold.

| Task | Sol | Luna |
| --- | ---: | ---: |
| Labelled http4k review | 16 / 17 | 10 / 10 |
| Kast review | 27 / 34 | 24 / 24 |
| Verified renames after feedback | 16 / 18 | 12 / 13 |
| Predict failing test files | 11 / 19 | 12 / 13 |
| Six changes with fixture guidance | 2 / 5 | 0 / 1 |
| Original http4k review with ambiguous headings | 16 / 17 | 4 / 4 |

We added this comparison after seeing the results. It checks whether shorter output
also occurred on successful work. Deciding which pairs to keep by their outcome can
bias a comparison, so use all the assigned sessions to assess task success. The
regrading commands for these stages print `OutputComparison`.

## Would agents find the command themselves?

In a [separate discovery trial](agent-discovery.md), agents had one chance to submit
the edits needed to rename two functions. The skill listing showed a name search. All 32 sessions
that queried Kast started with `find`. Luna verified 10 of 13 edits with source, 10 with
installed Kast and 12 with the local help, skill and formatter. Sol verified 13 with each
tool set. The local group saw more inspection text in total than source for both
runners. Only one of Sol's 13 local sessions queried Kast.

A [follow-up](agent-listing-plan.md) changed just the skill description presented to
agents. It included `kast uses --name NAME --file PATH --line LINE`. The same 13 tasks
went to 52 fresh sessions with identical tools. A direct first query had to look up an
assigned declaration successfully by name, path and line. Skipping Kast counted as a miss.

Each row shows the previous listing → the revision.

| Runner | Direct first / 13 | Both targets queried directly / 13 | Verified edits / 13 |
| --- | ---: | ---: | ---: |
| Sol 6.2 low | 0 → 12 | 0 → 12 | 13 → 13 |
| Luna 6 high | 0 → 12 | 6 → 13 | 12 → 12 |

Each runner gained 12 direct first queries, lost none and tied once. The Holm-adjusted
p-value was 0.00098 for each comparison. With the revised listing, tools returned less text
on 11 of 13 Sol tasks and 12 of 13 Luna tasks. Total output fell 69.2% and 82.9% respectively.
Sol's median rose. Omitting the pair with the largest source search reduced its total drop
to 23.8%.

The first-query comparison measures how the agents approached a task. Each edit
still had to match the reference and pass all 540 tests. The listing appeared in the
prompt. These experiments cannot show how often a client would load the skill on its own.

## How to use the results

* For an exact Kotlin declaration, start with
  `kast uses --name NAME --file PATH --line LINE --relation-in DIR`. Keep each
  file and line together. Check calls and callable references separately. A function
  can have zero calls and several references such as `receiver::save`.
* For a migration, compare the planned edits with the resolved uses, compile and test.
  On `invocation`, Luna with Kast fixed a missed callable reference only after seeing the
  compiler error. On `edge`, only the source session finished the repair.
* For test selection, check helpers and shared setup. On `admits`, no test directly
  called the function, yet 41 files failed. A separate prompt about fixtures also missed
  indirect failures. Run the suite to confirm coverage.

## Scope and reproduction

The 696 fresh sessions include 254 on http4k and 442 on Kast. This count includes ten
development sessions, repeats of the same questions, and a six-change follow-up on
test selection. The tables show the main comparisons. The linked studies include the
other runs and give their prompts, scoring rules, inputs and commands for regrading.
Do not pool these trials or count a revision as another session.

The official installation was [Kast 0.0.5696 at eb0d30c4c](https://github.com/amichne/kast/commit/eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d).
The targets were [http4k](https://github.com/http4k/http4k/commit/3200e87303028fd098792f49eca11711aa678037)
and that same Kast revision. All agents used the assigned model and effort in fresh
contexts. The discovery and listing trials used the same engine with different help,
skill text or formatter according to assignment. The research compares controlled tasks
on warm workspaces. It cannot establish a general accuracy gain, the effect of the local
CLI changes in isolation, or performance on historical repair tasks.
