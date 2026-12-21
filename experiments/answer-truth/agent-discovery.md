# Can agents find an exact Kotlin caller lookup?

**Showing the command in the skill description changed which query agents tried.**
With the previous description, neither runner began with a successful direct lookup
on any of the 13 tasks. With the revised description, each did so on 12. The groups
finished the same number of verified edits. The strongest practical benefit was that
agents got the information with fewer failed queries and less inspection output on
most tasks.

For an edit confined to one tree, use the file and line to select the declaration
and limit the caller search separately.

```sh
kast uses --name NAME --file PATH --line LINE --relation-in DIR
```

The two trials below used 130 fresh sessions in total. The first compared three
tool menus on new tasks. The second repeated those tasks with fresh agents and
changed only the skill description. Compare the groups within each trial. The
repeated tasks do not supply additional independent cases.

## Tasks and controls

Each agent saw the two Kotlin declarations with their file paths and line numbers.
It had to supply every call and callable reference to change. The editor handled both
declarations and implicit receiver labels. The 13 pairs cover 108 call lines and 22
callable references across 47 files. Each includes one function whose uses stay within
a file and one with calls in three or more files. The target declarations differ from
both the earlier [caller review](agent-replication.md) and the
[renames with feedback](agent-refactor.md). Files, names and callers can recur.

The [discovery plan](agent-discovery-plan.md) fixed the screen and the analysis before
we chose the pairs. We built the exact reference edits before collecting submissions.
A patch that omitted `::direct` failed to compile as intended. On task seven, the first
reference edit failed because the editor overlooked a receiver in
`formal(this@canonicalProjection)`. We fixed that rule, confirmed the earlier trials'
patch identities and qualified all 13 pairs. No task was replaced.

We ran each assignment in a fresh context with a warm workspace, the same source
tools, one submission and no build feedback. The experiment supplied a skill listing
inside the task text. Agents could open the skill, read help, run Kast, inspect source
or combine those options. The recorded outputs count source and tool results, including
documentation and errors, in `o200k_base` tokens before any display truncation. We
measured prompts and submitted text separately. These counts omit the agent's reasoning,
tool arguments and other conversation. They cannot measure total cost or speed.

The target was Kast's `:relation:contract` at the same revision as the installed
Kast 0.0.5696. Before each group we checked the installation against current main and
queried the loaded workspace. The assigned runner labels were `gpt-6.2-sol` with low
effort and `gpt-6-luna` with high effort. This is a controlled comparison on a small
Kotlin module. It does not measure skill activation in a particular client.

## Three tool menus on 13 new tasks

With no direct example in the listing, all 32 sessions that tried a Kast query
began with `find`. Sol tried Kast in 6 of 26 sessions with access. Luna tried it in
all 26. The following results count all assigned sessions. Each task contributes one
answer to each column for each runner. A pass requires the exact edits, a successful
Kotlin build and all 540 tests.

| Runner and measure | Source | Installed | Local |
| --- | ---: | ---: | ---: |
| Sol verified edits / 13 | 13 | 13 | 13 |
| Sol exact lists, reference / multi-file targets | 13 / 13 | 13 / 13 | 13 / 13 |
| Sol sessions querying / successful `uses` | — | 5 / 5 | 1 / 1 |
| Sol sessions reading skill / recipes / help | — | 7 / 2 / 0 | 1 / 0 / 0 |
| Luna verified edits / 13 | 10 | 10 | 12 |
| Luna exact lists, reference / multi-file targets | 12 / 10 | 11 / 11 | 13 / 12 |
| Luna sessions querying / successful `uses` | — | 13 / 10 | 13 / 12 |
| Luna sessions reading skill / recipes / help | — | 5 / 4 / 1 | 2 / 8 / 3 |

The installed group used the released help, skill, recipes and readable output. Local
changed those four assets, including a summary that counts callable references. Both
groups saw the same skill description. The Sol results give little evidence about the
local changes since just one of its local sessions queried Kast.

On Luna, local won three pairs, lost one and tied nine against source. It had the
same counts against installed. The two comparisons use the same 13 local sessions.
Both two-sided exact McNemar tests gave p = 0.625. Sol tied all 13 in each comparison.
All four p-values were 1 after Holm adjustment. We cannot attribute a general gain
to local help or to any single change.

### Did the missed edits involve callable references?

Sol missed none. Luna lost credit for one reference with source, four with installed
and none with local. These are strict parser counts. Two failures came from the
one-line-per-label requirement. On task 11, Luna with installed Kast wrote six
lines starting with B. On task 12, Luna with source wrote three starting with A.
Joining only repeated labels gives the exact reference diff in both cases. Under
that additional check, Luna's three counts would be 11, 11 and 12. The original
grades stand. Task 10 with installed Kast also failed before compilation. It put
`owner` on a line without a matching use. Four other submissions failed compilation.

### Inspection output with no direct example

| Runner and menu | Inspections | Output | Median | Task | Answer | Total measured |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Sol source | 94 | 512,139 | 25,544 | 4,071 | 960 | 517,170 |
| Sol installed | 106 | 656,193 | 49,083 | 5,332 | 960 | 662,485 |
| Sol local | 98 | 566,332 | 38,437 | 5,332 | 960 | 572,624 |
| Luna source | 85 | 546,346 | 19,680 | 4,071 | 953 | 551,370 |
| Luna installed | 107 | 262,159 | 14,970 | 5,332 | 956 | 268,447 |
| Luna local | 116 | 647,598 | 32,790 | 5,332 | 908 | 653,838 |

Compared with source, the local group received less output on eight tasks for Sol and
seven for Luna. Compared with installed it received less on nine and five respectively.
Total local output exceeded source by 10.6% on Sol and 18.5% on Luna. Adding the task
and answer gives 10.7% and 18.6%. A search in Luna's local session on task 10 timed out.
The agent continued in the same session and produced a passing edit.

## Change the skill description alone

After seeing five discovery tasks, we wrote the [listing plan](agent-listing-plan.md)
before changing the product text. We completed all 78 discovery sessions unchanged.
The follow-up used 52 fresh contexts. Both groups had the local tools. The **previous**
group saw the same description as in discovery. The **revised** group saw the same
text as the new skill front matter, including this example for a known declaration.

```sh
kast uses --name NAME --file PATH --line LINE
```

Only the description changed, both in the prompt and at the start of the skill.
It also explains relation scope, checking callable references and when to use
`kast find NAME`. The [earlier assets](agent-navigation/discovery-assets.tsv) and
[listing assets](agent-navigation/listing-assets.tsv) have separate manifests. We
verified that the revision changed no other prompt or menu content.

The primary outcome was a **successful direct first query**. We checked the first
semantic command against both supplied names, file paths and line numbers. It had to
use `uses` on one target, without dispatch expansion, and exit successfully. A session
with no semantic query counted as a miss. Source, skill reads and help were ignored
when finding this first query. The interface serialized concurrent inspections within
a listing session to record their execution order. We also checked whether both targets
were looked up directly at any point. Queries earned no credit for an edit.

### What each runner did

Each row represents 13 sessions. The first four counts are sessions. The last
column counts individual semantic commands. A failure is any nonzero status,
including a partial or rejected query. “Both direct” requires successful lookups
by name, file and line on both declarations. A lookup by reference alone may
succeed without meeting that criterion.

| Runner | Listing | Direct first | Both direct | Queried | Verified edits | Failed / attempted queries |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Sol | Previous | 0 | 0 | 0 | 13 | 0 / 0 |
| Sol | Revised | 12 | 12 | 12 | 13 | 0 / 24 |
| Luna | Previous | 0 | 6 | 13 | 12 | 34 / 88 |
| Luna | Revised | 12 | 13 | 13 | 12 | 1 / 29 |

Sol used source tools alone on task nine with the revised listing. Luna's first
query on task 13 returned status 64. It then looked up both declarations
successfully. Both agents submitted passing edits on those tasks. They remain
misses on the first-query measure.

The table below compares **direct first queries** on the same tasks. The two
predeclared tests use exact two-sided McNemar probabilities with a Holm adjustment
across the two runners. They measure the choice of query.

| Runner | Revised only | Previous only | Ties | Exact p | Holm-adjusted p |
| --- | ---: | ---: | ---: | ---: | ---: |
| Sol | 12 | 0 | 1 | 0.000488281 | 0.000976562 |
| Luna | 12 | 0 | 1 | 0.000488281 | 0.000976562 |

**Verified edits tied in count.** Sol passed every task with both descriptions.
Luna passed 11 tasks in both groups and one more in each group. The two exceptions
show why the edit result needs a separate check.

* On task seven, Luna with the previous listing found all the calls and references.
  It included `CallbackInvocationFlowCanonical.kt:52`, the same receiver label the
  editor already handles. The editor rejected the extra line.
* On task 11, Luna with the revised listing found the right sites but gave three
  separate B lines. Joining only repeated labels would yield the reference diff,
  as it would for a different participant in the first trial. This check came after
  the trial. The editor's rejection counts in the results.

The counts below identify sessions that opened each document or completed at least
one `uses` query, including a lookup by reference. A single session can do several.

| Runner | Listing | Skill | Recipes | Help | Successful `uses` |
| --- | --- | ---: | ---: | ---: | ---: |
| Sol | Previous | 0 | 0 | 0 | 0 |
| Sol | Revised | 1 | 0 | 0 | 12 |
| Luna | Previous | 4 | 7 | 5 | 10 |
| Luna | Revised | 13 | 0 | 0 | 13 |

### How much inspection text changed

| Runner | Listing | Inspections | Output | Median | Task | Answer | Measured total |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Sol | Previous | 94 | 1,437,333 | 28,330 | 5,332 | 960 | 1,443,625 |
| Sol | Revised | 74 | 442,683 | 36,655 | 5,553 | 960 | 449,196 |
| Luna | Previous | 123 | 421,852 | 16,021 | 5,332 | 967 | 428,151 |
| Luna | Revised | 50 | 71,993 | 1,929 | 5,553 | 964 | 78,510 |

The revised listing returned less output on **11 of 13** Sol pairs and **12 of 13**
Luna pairs. Restricting the count to tasks solved in both groups gives 11 of 13
and 10 of 11 respectively. The latter breakdown, and the checks below that omit one
task at a time, are additional diagnostics.

* **Sol.** Total output fell 69.2%. The previous session on task three returned
  937,203 tokens, including 875,154 from one source inspection. Omitting that pair
  reduced the drop to 23.8%. Omitting any one pair gave reductions from 23.8% to
  74.2%. The median of the two groups rose from 28,330 to 36,655, while the median
  change within a matched pair was 1,502 fewer tokens. The group medians can come
  from different tasks.
* **Luna.** Total output fell 82.9%. The median fell from 16,021 to 1,929. The
  median matched change was 13,831 fewer tokens. Omitting any one task yielded a
  reduction between 77.0% and 92.7%. The only increase was 91 tokens on task 12.
* Including task and answer text gives total measured text reductions of 68.9%
  for Sol and 81.7% for Luna. Some responses were large enough that a client might
  show only a portion of them. These figures do not measure billed input or time.

## Separate check of the lookup itself

After collecting every answer, we ran `kast uses` on all 26 declarations with
`--json`, once without a scope and once with
`--relation-in kotlin/engine/relation/contract/src`. We compared distinct file and
line pairs with the [compiler inventory](agent-replication.md#reproduce-the-compiler-inventory).
All 52 commands reported complete results and reproduced the exact 108 calls and
22 callable references within the selected tree.

The unrestricted lookups for six declarations returned **130 additional call lines
across 92 other files**. The command for `fromBoundary` alone returned 116 of those.
Adding the scope reduced the combined JSON from 47,691 to 27,520 bytes. It is
appropriate when the question is limited to that directory. For a workspace-wide
rename, those external uses matter. These diagnostic queries were separate from
participant sessions and excluded from their inspection totals.

## Limits and verification

This was a small controlled study of Kotlin source on one revision. The description
was visible in the prompt, so the experiment does not test how a client decides which
skills to offer. The two distinct tools in the first trial shared an engine. The
second trial isolated the description but did not isolate individual words. The
question set favours an exact lookup because it supplies the declaration coordinates.
The [earlier studies](agent-studies.md) cover other tasks, including a test-selection
comparison where Kast did not improve the answers.

Participants who tried the literal word `look` outside their assigned path were given
the same path again. This occurred twice in each trial. One listing session resumed in
the same context after a runner interruption before its first inspection. No answer
was discarded or replaced. Failed shell invocations outside the interface have no
recorded output. The checksums and counts refer to the actual interface calls.

We replayed all 14 controls and 130 submissions in another checkout with the Gradle
build cache disabled. Rejected inputs have no applicable patch. We also repeated the
original failure on the receiver label. In total, the 19 distinct patches produced
13 passing builds and six compiler errors, including the two negative checks. Every
test name and outcome in the passing builds matched the original run.

## Check the observations

The [discovery receipts](agent-navigation/discovery.tsv) and [listing receipts](agent-navigation/listing.tsv)
each include the assigned model and effort, menu, source and Kast revisions, command events,
the submitted text, patch hash, grade and token counts. Each row ends with a checksum over the
generated task, its menu manifest where applicable, and the row. The checksum detects drift. It cannot
attest to the runner or recover the original tool output.

Run from `experiments/answer-truth` with Python 3.12. Set `ROOT` to an absolute directory
with a clean clone at `$ROOT/kast-target`, pinned to
`eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d`. These commands regenerate the assignments,
match every submitted patch to its hash and use the saved Kotlin results.

```sh
python3 agent_discovery.py --checkout "$ROOT/kast-target" --plan > "$ROOT/discovery-pairs.tsv"
cmp agent-navigation/discovery-packets.tsv "$ROOT/discovery-pairs.tsv"
python3 agent_discovery_report.py --checkout "$ROOT/kast-target"
python3 agent_discovery_report.py --listing --checkout "$ROOT/kast-target"
python3 -m unittest -q test_agent_discovery test_agent_listing
```

To repeat the builds, set up the [separate checkout and JUnit baseline](agent-refactor.md#repeat-the-builds)
in a new root. Use those instructions through the copy of the `TEST-*.xml` files. Then run
these commands in place of the earlier trial's qualification and replay.

```sh
export GRADLE_OPTS='-Dorg.gradle.caching=false'
python3 agent_discovery.py --checkout "$ROOT/kast-target" --qualify "$ROOT" > "$ROOT/controls.tsv"
python3 agent_discovery_report.py --rebuild "$ROOT"
python3 agent_discovery_report.py --listing --rebuild "$ROOT"
```

## Set up another trial

Use the [session procedure](agent-navigation.md#regrade-and-repeat), a fresh root with both
checkouts, JDK 25, a working baseline and the controls above. Install the locked tokenizer
with `npm ci --ignore-scripts`. Warm the Host on the target checkout and match its JDK and
Gradle paths. Set `KAST_CHECKOUT` to a repository containing the candidate and an up-to-date
main remote. Use `LOCAL_CLI` for the path to the candidate executable. The trial used the root
help from the local CLI, the candidate's scripts for `uses` and the same main installation
for semantic results. The skill and the recipe reference are files opened on demand.

```sh
python3 agent_discovery_run.py --root "$ROOT" --kast-checkout "$KAST_CHECKOUT" \
    --stage "$LOCAL_CLI" > "$ROOT/original.tsv"
cmp agent-navigation/discovery-assets.tsv "$ROOT/original.tsv"
python3 agent_discovery_run.py --root "$ROOT" --kast-checkout "$KAST_CHECKOUT" --prepare discover01
```

Use `--local COMMIT` with `--stage` if the history was reapplied and the local commit ID
changed. Select the commit with the revised readable count before the listing change. A
different menu will fail the manifest check. The pinned protocol also stops if the installed
build and current main no longer match the recorded revision. Qualify and name a new study on
the new main in that case.

Prepare one packet at a time through `discover13`. In the order printed, give a fresh agent
its own task and absolute path to `look`. Use trusted agents. This interface measures commands
cooperatively. It does not provide a sandbox. After the first 78 submissions, stage the revised
description and prepare four new sessions per packet with `--listing`.

```sh
python3 agent_discovery_report.py --collect "$ROOT" > "$ROOT/new-discovery.tsv"
python3 agent_discovery_run.py --root "$ROOT" --kast-checkout "$KAST_CHECKOUT" \
    --stage-listings "$KAST_CHECKOUT/agent-tools/skills/kast/SKILL.md" > "$ROOT/new-menus.tsv"
cmp agent-navigation/listing-assets.tsv "$ROOT/new-menus.tsv"
python3 agent_discovery_run.py --root "$ROOT" --kast-checkout "$KAST_CHECKOUT" --listing --prepare discover01
```

Once all 13 listing packets are complete, collect and report without overwriting earlier
observations.

```sh
python3 agent_discovery_report.py --listing --collect "$ROOT" > "$ROOT/new-listing.tsv"
python3 agent_discovery_report.py --checkout "$ROOT/kast-target" --records "$ROOT/new-discovery.tsv"
python3 agent_discovery_report.py --checkout "$ROOT/kast-target" --listing --records "$ROOT/new-listing.tsv"
```
