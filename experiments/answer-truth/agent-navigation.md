# Can an agent find every call to one Kotlin overload?

For a change to `Filter.then(next: RoutingHttpHandler)`, a search for `then` also finds calls that pass a
plain handler or another filter. Missing a call leaves work undone. Including an unrelated call sends an
editor to the wrong place. This exercise grades the locations an agent **submits** after choosing its own
searches. Neither arm receives an initial shortlist.

## Results on 20 December 2026

With optional Kast, Luna gave the exact set on **23 of 24 declarations**, up from **17** using
source alone. Sol found every set in both arms. On a fresh pass with more explicit instructions,
the strict scores tied for both runners. The source baseline also rose on this pass.
Under a 32 KiB inspection limit, Sol missed one call with source and found it with Kast.
Luna improved from eight to ten exact answers out of twelve under that limit.

Two follow-ups tested what agents do with their findings. The [blind review](agent-review.md)
asked agents to correct proposed caller lists. On [three scoped migrations](agent-migrations.md),
Luna completed one more with Kast. Sol completed all three in both arms.

Every row below shows **source → Kast**, with the same http4k revision and
[Kast 0.0.5696](https://github.com/amichne/kast/commit/eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d).
Each check has 24 questions over six packets and 79 expected call lines. The guided pass repeats
those targets. Keep the passes separate.

| Pass | Runner | Exact answers | Perfect packets | Missed lines | Extra lines | Inspections | Output bytes |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| [Optional](agent-navigation/check.tsv) | Sol 6.2 low | 24 → 24 | 6 → 6 | 0 → 0 | 0 → 0 | 45 → 94 | 532,488 → 324,817 |
| Optional | Luna 6 high | 17 → 23 | 1 → 5 | 7 → 0 | 16 → 3 | 44 → 65 | 517,698 → 260,568 |
| [Guided](agent-navigation/guided.tsv) | Sol 6.2 low | 24 → 24 | 6 → 6 | 0 → 0 | 0 → 0 | 42 → 84 | 456,615 → 319,748 |
| Guided | Luna 6 high | 22 → 22 | 5 → 4 | 1 → 3 | 4 → 1 | 42 → 51 | 574,197 → 231,338 |

* **Adoption.** On the optional check Sol ran semantic commands in six of six sessions and Luna in
  five of six. All 24 and 20 attempts respectively exited successfully. Luna got all four answers
  right in its session without a Kast command. It stays in the assigned arm.
* **Paired answers.** On the optional check six answers were exact only with Kast for Luna and
  none only with source. On the guided repeat two were exact only in each arm. Both runners made
  a successful direct lookup of every guided target, each in 25 attempts. Sol had no discordant
  answers in either pass.
* **What failed.** Both optional Luna sessions on the first packet added three calls to
  `Response.status` for the target `MemoryResponse.status` at `http.kt:393`. A direct query for the
  override returns a complete empty set. The repeat distinguished the declarations. On that
  repeat Luna with Kast missed all three `form` lines and added one unrelated line. It also
  grouped 22 correct `q` lines by file using commas. The latter loses strict credit for format.
  Counting location sets alone gives Luna 22 → 23 on the repeat. The original submission is unchanged.
* **Effort.** In the optional check the Kast arm returned 39.0% fewer bytes on Sol and 49.7% fewer
  on Luna. Both made more inspections. In the guided pass the reductions were 30.0% and 59.7%.
  These are ratios of summed bytes, with no token or time claim.

### Same names, new declarations

The [six family packets](agent-navigation/family.tsv) pair two declarations with the same name.
Together they have 159 distinct call lines across 12 targets. Each correct answer still needs the right
lines **for its declaration**. The agents were told to start with a direct lookup in the Kast arm.

| Runner | Exact answers | Perfect packets | Missed lines | Extra lines | Inspections | Output bytes |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Sol 6.2 low | 12 → 12 | 6 → 6 | 0 → 0 | 0 → 0 | 43 → 45 | 445,262 → 262,231 |
| Luna 6 high | 8 → 12 | 2 → 6 | 19 → 0 | 60 → 0 | 33 → 38 | 497,240 → 166,326 |

Luna improved on `and`, `cookie`, `then` and `map`. Its source answer for `Router.and` alone
missed all nine lines and added 59. That packet also accounted for most of the byte reduction.
The Kast arm returned less output on three of six Luna packets and all six Sol packets.

On both runners 11 targets had a successful exact lookup. Both attempts at `ZipkinTraces.invoke`
exited 10. The agents also searched source and both submitted all eight correct lines. A diagnostic
query allowing partial results returned nine sites on those eight lines, with two calls at
`ServerFilters.kt:143`. Kast still marked its evidence incomplete. The grade comes from the independent
compiler set.

### Same names with limited output

After the family pass, we fixed a [constrained repeat](agent-navigation/budget.tsv) on those same
12 targets. Fresh sessions had 32 KiB of returned output per packet and at most 4 KiB per inspection.
Both arms saw both limits and the same advice on filtering. The limits change two things at once.
This comparison cannot separate the effect of the smaller individual responses from the total allowance.

| Runner | Exact answers | Perfect packets | Missed lines | Extra lines | Inspections | Output bytes | Clipped inspections |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Sol 6.2 low | 11 → 12 | 5 → 6 | 1 → 0 | 0 → 0 | 64 → 64 | 172,915 → 156,086 | 8 → 13 |
| Luna 6 high | 8 → 10 | 3 → 4 | 30 → 1 | 3 → 1 | 59 → 49 | 178,276 → 92,477 | 31 → 12 |

* Both runners missed `conditional.kt:7` with source on `Filter.then`. Both found it with Kast.
  Luna with source also missed 18 lines on the two `map` declarations. Both were exact with Kast.
* Source won on `ZipkinTraces.invoke` for Luna. Its Kast submission put `ClientFilters.kt:50` under
  `client` instead of `filter`. The agent noticed after submitting. Its first answer stands.
* On `Response.cookie`, Luna with Kast listed `ServerForClientContract.kt:104` twice for two chained
  calls. This failed the distinct-line requirement. Luna with source missed three lines. Counting
  location sets alone gives Luna 8 → 11 for this pass. After observing the duplicate, we changed
  the parser to retain the error as a strict loss and score the remaining questions.
* One session in each Sol arm and three Luna source sessions used the full allowance. On the
  `then` packet Luna with source reported submitting, but no answer was recorded. After another
  unsuccessful submission attempt, the participant returned the prepared answer directly. The
  operator entered it verbatim without granting further inspections. Excluding that packet gives
  Luna 7 → 8 exact answers out of ten.

The interface merges stdout and stderr. It reserves exit 125 for clipped output or a spent budget.
A clipped query never earns a successful lookup. After exhaustion the interface accepts submissions
but starts no new inspections. The byte totals exclude notices about clipping and the remaining allowance.

### Development runs

| Packet | Runner | Exact answers | Inspections | Output bytes | Successful semantic commands / attempts |
| --- | --- | ---: | ---: | ---: | ---: |
| [Smoke](agent-navigation/smoke.tsv) | Sol | 1 → 1 | 20 → 11 | 165,396 → 118,946 | 1/2 |
| [Orient](agent-navigation/orient.tsv) | Sol | 4 → 4 | 7 → 19 | 80,379 → 115,832 | 8/8 |
| Orient | Luna | 3 → 4 | 10 → 15 | 96,497 → 28,926 | 5/5 |
| [Stress](agent-navigation/stress.tsv) | Sol | 4 → 4 | 17 → 22 | 307,632 → 228,894 | 8/8 |
| Stress | Luna | 3 → 4 | 16 → 7 | 310,503 → 31,753 | 4/4 |

The smoke included a rejected `find` followed by a successful `uses`. Both Sol answers found 21
distinct call lines. In orient, Luna using source missed six lines calling `RequestContext.get`,
including bracket access. In stress its `BiDiLensSpec.map` answer had the right count but nine
missed and nine extra lines. Sol made eight semantic calls for four questions in each development
packet. That led to the polling instruction and the reminder to reuse complete answers.

## What counts

A question gives the agent a file, line and function name. Its answer must match the complete set of
distinct call lines in `core/core/src`, including production code, tests, test fixtures and implicit calls.
The [frozen compiler probes](compiler-oracle.md) supply the expected locations. Imports and callable
references do not count. The same source line can contain two calls and still counts once. This matters
for chained calls. The test would be insufficient to certify a patch that changed only one of them.

Each participant can read and search source and run local scripts. The second arm has Kast. Use is optional through the check stage and directed thereafter.
The command log distinguishes help, unsuccessful lookups and successful semantic commands. A participant
who ignores Kast stays in that arm. Compare assignment to each workflow with the given guidance. Choosing to use Kast is itself a participant decision in the optional check.

Run each packet once per arm with a fresh context on each runner. Keep Sol 6.2 low and Luna 6 high
separate. A packet shares a session, so four correct answers in one packet do not constitute four
independent replications. Count exact answers, missed lines, extra lines, unanswered questions and
whole packets correct. Compare output bytes and inspections at session level only. One inspection can
contain a pipeline or a script. Bytes include stderr and count the output the interface emits before
any further client truncation. They do not measure model tokens, cost or elapsed time.

## How the inputs changed

The [packet list](agent-navigation/packets.tsv) records the declaration IDs in presentation order.
The smoke and development cases are separate from the six check packets. The smoke was briefed by hand. Its generated task is a replay of the same question.

| Stage | Question | Guidance in the Kast arm |
| --- | --- | --- |
| Smoke | Can Sol submit a complete set for one heavily overloaded function? | Tool available, help suggested |
| Orient | Can both runners discover the tool on a mix of extension, operator and empty cases? | Tool available, help suggested |
| Stress | Can they choose the right overload and scope on widely shared names? | One direct command template and a reminder about incomplete results |
| Check | Does the same approach work on other function names? | Same template as stress, both arms told how to collect pending output |
| Guided | What happens on a fresh pass with explicit instructions? | Query each target directly, reuse a complete empty set. Both arms distinguish static binding and implicit calls |
| Family | Can agents keep two same-named declarations apart? | Same as guided, both arms told to maintain separate lists and repeat paths |
| Budget | Do the results hold under an output limit? | Same as family, both arms shown identical limits and remaining output |

The development cases are hand-picked. The 24 check targets were fixed before the first Kast participant
submitted an answer. They exclude development names and `header` and `cookie`. From compiled production
declarations with at most 24 distinct call lines, take one from each of four groups per packet.

* The name occurs on fewer than 12 module lines and has at least one call.
* The name occurs on at least 40 lines and has no calls.
* It occurs on at least 40 lines and has one to five call lines.
* It occurs on at least 40 lines and has six to 24 call lines.

Count a word at most once per line, including declarations and comments. Within each group, order by
SHA-256 of `navigation-20261220/` followed by the compiler probe ID. In group order, take the first name
not yet used, then repeat for six packets. Within a packet, order by SHA-256 of `order-` followed by the ID.
These strata deliberately include many ambiguous names and negative controls. They do not represent the
distribution of questions in ordinary development.

The [family pass](agent-navigation/families.tsv) uses 12 other declarations. Exclude every earlier
navigation target and the three migration targets. Keep production declarations whose name occurs on
at least 100 lines and whose compiler answer has two to 30 distinct lines. For each name with at
least two eligible declarations, take the two with most lines, breaking ties by probe ID. This leaves
six names. Sort names and then the selected IDs within each name by SHA-256 of `family-20261220/`
followed by the name or ID. These questions reuse some names seen in development. The selection and
prompts were fixed before any family answer.

## Evidence limits

This is a development exercise on one shared, warm Gradle project. The runners are Codex agent sessions.
No Pi credential or billing receipt was used. Keep the results separate from the
[natural-task study](../natural-tasks/README.md), which uses verified repairs and paired token counts.
The runners shared a machine. The command interface records cooperative use and gives source commands
a separate home and a PATH without Kast. It does not provide machine isolation or detect arbitrary bypasses.
The expected sets come from an earlier build at the same revision. Regrading verifies the pinned checkout
and source digest. It does not recompile the probes.

## Regrade and repeat

Use Python 3.12 in `experiments/answer-truth`. Set `ROOT` to an absolute, disposable working directory
outside this repository. Put a full clean checkout of http4k at
`3200e87303028fd098792f49eca11711aa678037` in `$ROOT/http4k`. Regrading needs no running Host.

```sh
python3 agent_navigation.py --checkout "$ROOT/http4k" --details
python3 -m unittest test_agent_navigation
```

For new runs, fetch the latest Kast main and install it by commit as the
[evaluation guide](../AGENTS.md) requires. Verify the build revision with `kast status`.
Prepare the trusted checkout once, with JDK 21 and the Gradle wrapper. If you put the JDK in
`$ROOT/jdk21`, the [participant interface](agent_navigation_session.py) sets `JAVA_HOME` and
`KAST_GRADLE_JAVA_HOME` to that directory for Kast. Use those settings for the warm-up too.
Keep setup and indexing outside the participant measurements.

```sh
export JAVA_HOME="$ROOT/jdk21" KAST_GRADLE_JAVA_HOME="$ROOT/jdk21"
(cd "$ROOT/http4k" && kast query --name WarmStartProbe --kind class --fields name --json)
```

Use [the batch command](agent_batch.py) to prepare one packet on a fresh main installation.
It fetches main from the supplied Kast clone, checks the live product and clean target revision,
and writes separate home directories, tasks, version records and inspection links under
`$ROOT/runs`. It refuses to overwrite any session. Use a new root for a repeat. The historical
measurements used equivalent setup scripts.

```sh
python3 agent_batch.py check1 --verify-host --root "$ROOT" --kast-checkout "$KAST_CHECKOUT"
```

Supply the path of a Kast clone with the upstream `origin` remote as `KAST_CHECKOUT`.
Replace `check1` with a packet name such as `guided1`, `family1`, `budget1`, `clear01` or
`select01`, or with one of the migration tasks `cookie`, `lens` and `mapping`. Test selection
uses the target checkout in `$ROOT/kast-target` and the Java home in `$ROOT/jdk25`.
For review and selection, first install the pinned tokenizer with `npm ci --ignore-scripts`
in this directory.

Use `--verify-host` to run a readiness query with the participant settings on the warmed checkout.
Each output row gives the requested model, effort, task path and command path. The command
launches no agents. Use the printed order, which alternates the starting arm across packets and
reverses it between runners. Only the development smoke uses a single runner.

Give each fresh runner just its task and the absolute path to its own `look` command. The runner uses
`look 'COMMAND'` for inspections and `look submit` with the answer on standard input. Use `sol` for
`gpt-6.2-sol` low or `luna` for `gpt-6-luna` high. The labels record the requested runner assignment,
without an independent provider attestation. A session seals on submission. Review tool usage separately
for attempts to read outside the assigned scope.

```sh
python3 agent_navigation.py --record "$ROOT"/runs/check1-sol-* > "$ROOT/check1-sol.tsv"
```

Each row contains packet, model, effort, arm, build identity, command receipts and the answers in
labelled fields. Build identity gives the Kast commit, version and http4k commit. Each receipt gives
the command family, exit status and output bytes separated by colons. Starting in the guided pass, `uses.B` marks the exact scoped command for B.
Repeated successes credit B only once. The first guided packet's labels were added from its local
command audit after matching exit status and byte count on replay. Earlier sessions record only
command families. A dash is an explicit empty
answer. A question mark is unanswered and never exact. Missing submissions invalidate a comparison.

For a repeat, collect the whole stage in one file. For example, after running all six check packets
on both models and in both arms, regrade the 24 sessions as follows.

```sh
python3 agent_navigation.py --record "$ROOT"/runs/check[1-6]-* > "$ROOT/check.tsv"
python3 agent_navigation.py --checkout "$ROOT/http4k" --records "$ROOT" --stage check --details
```
