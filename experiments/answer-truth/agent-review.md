# Can an agent stop a wrong caller edit?

Before renaming one Kotlin overload, a reviewer checks a proposed list of lines to edit. A list can
have the right number of sites and still include a caller of a different overload. The reviewer has
to find both the missing caller and the unrelated one. Flagging a valid list also fails the review.

The [plan](agent-review-plan.md) fixes 34 previously unused names with real same-name collisions
in the http4k compiler probes. Seventeen lists were correct. The other 17 each replaced one caller
with a call to a different declaration. The agent saw two lists at a time without a verdict or tool
answer. The second arm had Kast and a short usage example. Tool use was optional.

## Results on 20 December 2026

Every cell compares **source → optional Kast**. A perfect packet requires two correct decisions and
the exact corrections for every faulty proposal. The unit of the paired test is the packet. A false
alarm is a proposed change to one of the 17 correct lists.

| Presentation | Runner | Perfect packets / 17 | Exact lists / 34 | Faulty lists fixed / 17 | False alarms / 17 |
| --- | --- | ---: | ---: | ---: | ---: |
| [Original](agent-navigation/review.tsv) | Sol 6.2 low | 17 → 17 | 34 → 34 | 17 → 17 | 0 → 0 |
| Original | Luna 6 high | 4 → 14 | 11 → 29 | 4 → 14 | 10 → 2 |
| [Labelled](agent-navigation/clear.tsv) | Sol 6.2 low | 17 → 17 | 34 → 34 | 17 → 17 | 0 → 0 |
| Labelled | Luna 6 high | 11 → 16 | 28 → 33 | 13 → 16 | 2 → 0 |

**Use the labelled repeat to judge the size of the observed gain.** Luna made five more fully
correct reviews in 17 packets. Six packets were perfect only with Kast, one only with source and
ten in both arms. The two-sided exact McNemar p-value was 0.125 and the Holm-adjusted value was
0.25. This comparison is inconclusive. Sol had no discordant packets in either pass. Both raw and
adjusted p-values for Sol were 1.

### Why the repeat matters

In the original presentation the target heading looked like another proposed change. Luna's source
answer included just that extra header on 17 of its 23 incorrect lists. This also explains all five
incorrect lists with Kast. The original paired comparison had ten Kast-only wins, no source-only
wins and seven ties for Luna (two-sided p = 0.00195, Holm-adjusted p = 0.00391). That result is highly
sensitive to the presentation.

* Keeping every other error but ignoring an otherwise correct submission's extra header gives
  Luna **28 → 34 lists and 12 → 17 perfect packets**. A caller on the declaration line itself can
  still be relevant. This diagnostic never removes a required correction.
* In `review09` Luna using source prefixed locations with plus and minus signs, outside the requested
  format. We preserved those answers and gave neither strict credit. Ignoring the signs alone changes
  one list and no packet. The other list missed a real caller.
* The repeat used new agents on the same plans with explicit headings and indented candidate lines
  in both arms. Neither arm made a header-only error. The repeat is exploratory because the change
  followed an inspection of the original errors. Treat the passes separately.

Two examples illustrate what remained. In `clear01` Luna with source would have removed
`FlashAttributesFilter.kt:20` from the `Response.flash` plan. That line calls **both**
`request.flash()` and `response.flash()`. The Kast arm correctly kept it. In `clear11`, Luna with
Kast found a missing `plus` at `FormFieldTest.kt:38` but left an unrelated `plus` in
`EventFilters.kt:51`. The source arm found both corrections. The direct lookups in the Kast session
exited successfully. A successful query alone cannot establish a correct review.

### Tool use and returned text

| Presentation | Runner | Sessions using Kast / 17 | Inspections | Total output tokens | Median per packet | Reduction in total |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Original | Sol 6.2 low | 14 | 92 → 60 | 120,737 → 42,291 | 5,576 → 1,796 | 65.0% |
| Original | Luna 6 high | 16 | 69 → 85 | 92,925 → 34,333 | 4,049 → 1,903 | 63.1% |
| Labelled | Sol 6.2 low | 15 | 69 → 62 | 108,372 → 32,641 | 4,710 → 1,329 | 69.9% |
| Labelled | Luna 6 high | 17 | 71 → 115 | 82,963 → 28,264 | 3,760 → 1,872 | 65.9% |

Each row had less output with Kast on 16 of 17 packets. As a sensitivity check, recomputing after
dropping any one pair from the labelled repeat gives reductions of 66.9–73.3% on Sol and 57.4–68.1%
on Luna. The comparison keeps sessions that did not use Kast in their assigned arm. Luna made
more inspections in the Kast arm in both passes.

The unit is the `o200k_base` token in each inspection's output before any additional client
truncation. This excludes the task, any examples, model reasoning, command arguments, tool
wrappers and the submitted answer. It measures the volume of returned text only.

## What the comparison measures

Both arms used the same pinned [http4k checkout and session interface](agent-navigation.md#regrade-and-repeat).
The official build was [Kast 0.0.5696](https://github.com/amichne/kast/commit/eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d).
The prompt draws on the updated skill. The installed product did not include the local help or skill changes.
The comparison includes the example and the availability of the tool. It cannot isolate their separate effects.
No participant saw the compiler answer or an initial Kast shortlist.

Each session was fresh. A shared warm Host, related APIs and recurring source files can correlate
packets. These are synthetic change lists in one repository. [Compiled migrations](agent-migrations.md)
test a different outcome. Neither study measures end-to-end billed tokens on historical repairs.

## Regrade and repeat

Use Python 3.12 in `experiments/answer-truth` and the [pinned checkout](agent-navigation.md#regrade-and-repeat).
The two reports verify the commit and compiler scope digest. They need neither Node nor a running Host.

```sh
python3 agent_review.py --checkout "$ROOT/http4k"
python3 agent_review.py --clarified --checkout "$ROOT/http4k"
python3 -m unittest test_agent_review
```

For new sessions, run `npm ci --ignore-scripts` here to install the locked tokenizer. Use the same
session directory and version setup as for navigation, substituting the review name and prompt.
The following examples print the first assignment in each presentation.

```sh
python3 agent_review.py --prompt review01 source
python3 agent_review.py --clarified --prompt clear01 kast
```

Give each participant just its task and the absolute path of its own `look` symlink. Keep the 17
packet names and the assigned model and arm in each session directory name, e.g. `clear01-sol-kast`.
After collecting all four sessions per packet, record and regrade into a new file outside the repository.

```sh
python3 agent_navigation.py --record "$ROOT"/runs/clear??-* > "$ROOT/clear.tsv"
python3 agent_review.py --clarified --records "$ROOT/clear.tsv" --checkout "$ROOT/http4k"
```

Review receipts extend the navigation format with a fourth field, the number of output tokens.
The interface counts each response separately with the [locked tokenizer](tokens.cjs) and saves the
count without keeping the text. Regrading uses those recorded counts. It does not replay searches.
