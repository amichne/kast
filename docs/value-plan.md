# Value plan: diff impact and an answer-truth evaluation

Status: proposed on December 7, 2026. The owner has not recorded a decision on it, but work followed the success path.
Gates A, B and D passed; [the suite results](../experiments/answer-truth/README.md#results) record each run. Gate C has no recorded run.
A [skill listing study](../experiments/answer-truth/corpus.md#findings-to-keep) tested optional use on 13 tasks. Gate C requires 20 questions with instructions to use Kast.
The [evaluation corpus](../experiments/answer-truth/corpus.md) states which agent studies were removed and how to admit a new one.
Steps 1 and 5 of [the success path](#if-it-succeeds) shipped: the typed `kast affected` command and the README figures. Steps 2, 3 and 4 are not complete.
Every threshold and time estimate in this file is a proposal for the owner to change.
The probes ran against revision `ec05d72704` with Kast `0.0.5209`.

## Proposal

1. Replace agent-uplift evaluation as the iteration instrument with an answer-truth suite that runs without a model.
2. Build one new capability on the existing `TRACE` operation: `kast recipe affected`, which reads a Git diff and lists the unchanged code that uses what the diff changed.
3. Test that capability's value in one placement where no model has to choose Kast: a code review that receives the affected report as input.

Dead-code detection is deferred. The reasons are in [What the probes showed](#what-the-probes-showed).

## Why the earlier evaluations could not guide iteration

Each point cites a recorded run. The natural-task records are in `experiments/natural-tasks/protocol.json`.

- **Adoption decided the outcome.** The 12-episode development smoke ran zero Kast queries. In the earlier E10 baseline, one model answered 14 of 18 trials correctly without a Kast call. These runs measured whether a model reaches for a tool, not whether the tool is right or usable.
- **The comparison was against a baseline at its ceiling.** The Kast arm used 1.15 to 1.4 times the source arm's tokens or cost in every campaign that compared them. The hidden tests passed with one-file repairs, so a complete list of uses never affected the result.
- **One data point cost minutes.** A repair episode clones, builds, runs an agent and grades. The confirmation design needed about 56 tasks, three runs, two arms and two models: about 670 episodes.
- **Cases could not be supplied.** Automated mining qualified no navigation case. Hand selection qualified about one commit in eight.

The common cause is the unit of measurement. A whole repair task mixes tool correctness, interface friction, adoption and task difficulty into one number.
This plan measures each of those separately, cheapest first.

## What the probes showed

Each probe ran once, on this repository only, against a warm Host.

| Probe | Command | Result |
| --- | --- | --- |
| Uses of two changed functions | `kast find registerManagedJbr prepareProjectJbr --fields ref,lines` | Complete, 5.2 s |
| Affected uses of one changed function | `kast recipe collect --ref REF --terminal trace` | Complete, 4 rows, 0.6 s |
| Everything the workspace calls | `kast recipe collect --all --relation callees` | Rejected with `COMPLETION_UNPROVEN` after 42 s |
| Declarations in `kernel` | `kast recipe collect --all --in kernel --source-set main` | Complete, 332 declarations, 1.4 s |
| References to those declarations | the same command with `--relation references --output occurrences` | No answer after 33 minutes; stopped |

Findings:

- Diff impact is close. The gaps are an input that accepts a diff, rows that name the enclosing function instead of a local variable (the trace returned `jbr` and `prepared`), use lines, and a production and test split.
- Unused-declaration detection is far. Enumerating every use of every declaration does not finish at module scale. It needs a new operation that stops at the first use, and a policy for entry points that static resolution cannot see: reflection, dependency injection and published API.
- `kast find` reported each function's own declaration line under `text_only`. This is recorded here as an observation to check, not a confirmed defect.

## Proposed value

For any diff in a Gradle workspace, Kast states which unchanged declarations and files use the changed declarations.
It marks that list complete, or names what it could not prove.

- **Who benefits.** A reviewer, human or agent, whose input is the diff. The diff shows what changed and omits the code that depends on it.
- **Why Kast.** Text search can show some uses. It cannot say that the list is complete, and it cannot tell same-named declarations apart.
- **Eligibility.** Nothing beyond what Kast needs today: a Gradle workspace and Git. Every change has a diff, so no task has to be of a special kind.
- **No adoption problem.** The report is produced by a step, not by a model's tool choice.

This plan makes no claim about token or cost reduction on repair tasks.

## Steps

Each step has one exit criterion. A step that misses its estimate by a factor of two stops and reports.

### Step 1: answer-truth suite (estimate: two days)

A suite that asks Kast fixed questions and compares each answer with expected values that never came from Kast.

- **Workspaces.** One pinned external Kotlin workspace first: http4k at `3200e87303028fd098792f49eca11711aa678037`, which already qualified for natural tasks. Add a pinned checkout of this repository second. Java workspaces wait until the bytecode oracle is shown to cover Java declarations.
- **Questions.** Call sites of one function, through `kast recipe call-sites`.
- **Expected values.** `experiments/natural-tasks/callsite_oracle.py`, which reads `javap` output of one build of the pinned revision.
- **Case list.** Drawn from the bytecode, never from Kast, with a fixed seed. Three strata: no call sites, one to five, six or more. A fourth stratum holds names shared by three or more declarations. About 200 cases, frozen in one JSON file.
- **Outcome per case.** One of a closed set: `EXACT_COMPLETE`, `EXACT_QUALIFIED`, `WRONG_COMPLETE`, `WRONG_QUALIFIED`, or `REJECTED` with its reason.
- **Reported numbers.** The count of each outcome, rejections by reason, latency at the median and the 95th percentile, and bytes returned.

Exit criterion (gate A): the suite runs in 10 minutes or less on a warm Host and reports a baseline.
The bar for the capability is zero `WRONG_COMPLETE` and at least 95% `EXACT_COMPLETE`.
The last comparable figure is 397 of 428 (92.8%) from the E9 gate on Kast `0.0.4990`.

### Step 2: `kast recipe affected` (estimate: two days)

```sh
kast recipe affected --base REVISION [RELATION_SCOPE_FLAGS...]
```

1. Read changed line ranges with `git diff --no-ext-diff -U0`.
2. Map each range to the smallest non-local declaration that contains it. Count ranges that map to no declaration, and report that count.
3. Run `TRACE` for each changed declaration.
4. Print one JSON document:
   - the changed declarations;
   - the completeness of each;
   - the use sites outside the diff as `file:line`, split into production and test files;
   - one overall `complete` that is true only when every part is complete.

The recipe starts in `agent-tools/skills/kast/scripts/kast-recipe`, where iteration is cheapest.
A typed public command comes only after gate D.

Its cases need no real history. Insert one comment line into the body of a case-list function.
The change leaves the bytecode unchanged, so the build from step 1 supplies every expected value.
The expected declaration comes from the `javap` line table, and the expected sites from the oracle.

Exit criterion (gate B): on 30 such diffs, zero `WRONG_COMPLETE`, at least 90% `EXACT_COMPLETE`, and 10 s or less for a diff that changes 20 declarations.

### Step 3: interface friction (estimate: half a day)

Twenty questions from the case list, one cheap model through Codex, instructed to use Kast.
This is not a comparison with text search. It measures the command line itself.

- Calls and ingested bytes until a correct answer.
- The share of first calls that succeed.

Exit criterion (gate C): 80% of first calls succeed and the median is two calls or fewer.
Run it again only when command output or the skill text changes.

### Step 4: review placement (estimate: one day)

The first test of value. Each case is built mechanically from the case list:

1. Take a function with at least three call sites in at least two files, whose name at least three declarations share.
2. Swap two parameters of the same type in the declaration. The compiler accepts every existing call.
3. Update every call site except one in another file.

The diff shows the declaration and the updated calls. The omitted site is the one correct finding.

- **Arms.** A review of the diff with ordinary tools, against the same review with the affected report included in its input.
- **Outcome.** Whether the review names the omitted `file:line`.
- **Size.** 20 cases, two arms, one model, one run: 40 episodes with no build and no hidden test.

Exit criterion (gate D): the report arm finds the omitted site at least 30 points more often, with an exact McNemar test below 0.05.

## If it succeeds

In order:

1. **Make it a product command.** Promote the recipe to a typed `kast affected` operation with contract tests, and document it in the skill and the public reference.
2. **Deliver it where diffs exist.** Offer it through each agent's own plugin command and as a pull-request check that posts the report. Hooks stay passive.
3. **Select tests.** Use the affected test files to choose Gradle test tasks. Measure on this repository's history whether the selection contained every test that failed.
4. **Return to unused declarations.** Add the stop-at-first-use operation and the entry-point policy. The answer-truth suite already scores absence, through its stratum with no call sites.
5. **Publish the numbers.** State the exact-and-complete rate on named public workspaces in the README, with the suite as its source.
6. **Keep the suite as the gate.** Every later change to a query runs it. The natural-task protocol stays as an occasional confirmation, without its 0.8 cost goal.

## If it fails

Each gate fails for a different reason, and each reason has its own next step.

| Gate | Failure | Next step |
| --- | --- | --- |
| A | A `WRONG_COMPLETE` answer | Stop feature work. Each one becomes a fixture and a fix. This is the most useful result the plan can produce. |
| A | Rejections above 20% | Work the reasons in order of count. A reason that survives two attempts becomes a documented limit, and the claim narrows to exclude it. |
| B | Wrong mapping from diff to declaration | Fix the recipe. The fault is outside the compiler. |
| B | `TRACE` lacks the needed rows or lines | Change the `TRACE` output. Do not work around it in the recipe. |
| B | Too slow | Drop the second caller layer and report direct uses only. |
| C | First calls fail | Rewrite the output or the error text. Each attempt costs about ten minutes. |
| D | The plain review already finds the site | Stop pursuing agent review as the value. Keep the recipe, which costs little to maintain. Move to consumers that need completeness and have no model: test selection, and boundary proofs in CI. |
| D | The review ignores the report | Change how the report is presented, once. A second miss counts as the row above. |
| D | The report was wrong | Return to gate A. |

If the review placement fails and test selection also shows no gain, the evidence says that new analyses are not the constraint.
The next investment is then reach: Maven workspaces, which Kast rejects today with `INVALID_WORKSPACE`.

## Not in this plan

- Any comparison of repair-task cost between a Kast arm and a source arm.
- Unused-declaration detection, until step 4 of the success path.
- Reflection, dependency injection and other uses outside static resolution. The report names them as outside its claim.
- Changes to the protocol in [natural tasks](../experiments/natural-tasks/README.md). That study measures whole repair tasks separately.

## Owner decisions

1. Accept, change or reject the proposal as a whole.
2. Confirm the thresholds at gates A to D.
3. Confirm the first workspace, and whether the second is this repository.
4. Confirm the review model for step 4. Participants stay on Codex.
