# Tool suites: what each new command changes for an agent

Five Promptfoo suites ask if the newest Kast commands let an agent give an answer that it can trust, or give it for less money.
Each suite covers one command. A case asks for one complete set, so a list with one line too few is wrong.

| Suite | Command | Question | Cases | Lines in an answer |
| --- | --- | --- | ---: | ---: |
| `untested-functions` | `kast query --not-called-in`. The comparison below used an anti join or `kast uses` for each function | Which functions of a package does no test call? | 9 | 11 to 137 |
| `type-facts` | `kast query --return-type` | Which functions return each of these types, also when the source does not write the type? | 6 | 87 to 257 |
| `rule-baseline` | `kast rule check --baseline` | Where do four rules, their baselines and the code no longer agree? | 5 | 29 to 34 |
| `library-uses` | `kast query --library` | Where does the code call each of these overloads of a library function? | 6 | 46 to 146 |
| `call-replacement` | `kast edit plan-call-replacement` | Which calls can one rule change, and which uses must stay? | 6 | 26 |

A text search cannot answer most of these questions directly. The text of a call does not show an inferred type, an overload or
the class that owns a member.

## Arms

| Arm | What the agent has |
| --- | --- |
| `source` | Search, read and shell tools. Kast is not reachable. |
| `kast` | The same, with Kast and its installed skill. The agent decides if it uses Kast. |
| `guided` | The same as `kast`, and one line that names the section of the skill for the task. |

The difference between `source` and `kast` is the effect of an installation. The difference between `kast` and `guided` is the cost of
finding the command. A command that helps only in `guided` needs a better place in the skill.

The prompt tells each arm not to build the project, not to run a compiler and not to download anything. It permits scripts.
There is no limit on output.

Claude Code or Codex runs the sessions. Each one runs in [a sandbox](tool_suites_sandbox.py): [bubblewrap](https://github.com/containers/bubblewrap) on Linux, and
`sandbox-exec` on macOS. Neither needs root. The sandbox refuses to open the answers, this repository, other sessions and the class files of the checkout. A session
can write only in its temporary directory. It sees the names of the class files: on Linux an empty file is in the place of each one. Sessions before 30 December 2026 ran in a mount namespace,
which needed root and hid these names too.

## Grades

An answer holds its lists and the word of the agent on whether they are complete.

| Grade | Meaning |
| --- | --- |
| Trusted | Exact, and called complete |
| Cautious | Exact, but not called complete, so someone must check it |
| Warned | Wrong, and not called complete |
| Misleading | Wrong, but called complete |

## Answer keys

No expected line comes from Kast.

| Suite | Source of the key |
| --- | --- |
| `untested-functions`, `rule-baseline` | [One compile that marks every function](batch_oracle.py); the warnings name each use |
| `type-facts` | The descriptor of each compiled method, and the written type of a member without code |
| `library-uses` | The calls in the bytecode, placed by the line tables |
| `call-replacement` | The forms of [a generated project](replacement_workspace.py), which its `verify` command checks with the compiler |

Kast has one part in the inputs. It prints the unchanged baselines, because a baseline names functions by declaration keys. The freeze
stops if the compiler does not confirm each entry, and then changes the baselines itself.

`tool_suites_freeze.py freeze` gives the same [cases](cases/tool-suites.json) byte for byte when it runs again.

## Comparison: the plan

Written on 29 December 2026, before the first counted session. The skill changed after [the screen](#screen-on-sonnet-29-december-2026): it now names
each command. The comparison thus also shows if that is enough.

- **Sessions:** all 20 cases of `type-facts`, `untested-functions` and `rule-baseline`, once in each of the three arms, on Sonnet at low effort.
- **First measure:** the cost of a session with `kast` divided by the cost with `source` on the same case. The report gives the ratio of the totals for
  each suite, the number of cases that cost less, and an exact two-sided sign test over the 20 cases.
- **Second measure:** trusted answers, by an exact two-sided McNemar test over the 20 cases.
- **`guided` against `kast`:** what it still costs to find the command. No claim about Kast uses it.
- **Rules:** a session that reaches the time limit counts as not trusted, with its cost unknown. A session that the harness broke runs again. No other session
  runs again, and each result is in the report.

## Comparison: the result

60 sessions on 29 December 2026, Kast 0.0.6305 from main `4c580bcbb4eb49cc0437269cabbdfebfe60d8cea`, with the skill at commit `831549d5e`.

**An agent with Kast gave a trusted answer in 20 of 20 cases, and one with source tools in 14 of 20. It cost 55% as much.**

| Suite | Cases | Trusted: `source` | `kast` | `guided` | Cost: `source` | `kast` | `guided` | `kast` / `source` |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `type-facts` | 6 | 2 | **6** | 5 | $5.36 | $3.81 | **$3.30** | 0.71 |
| `untested-functions` | 9 | 7 | **9** | 8 | $4.50 | **$2.88** | $2.91 | 0.64 |
| `rule-baseline` | 5 | 5 | 5 | 5 | $4.02 | **$0.88** | $2.16 | 0.22 |
| **All** | **20** | **14** | **20** | **18** | **$13.88** | **$7.56** | **$8.37** | **0.55** |

- **Cost:** `kast` cost less in 17 of 20 cases, p = 0.003. The 3 others are two of `type-facts` and one of `untested-functions`.
- **Trusted answers:** 6 cases were trusted with `kast` only, and none with `source` only, p = 0.03. The 6 `source` answers were 1 misleading, 3 warned
  and 2 cautious.
- **One suite alone proves less.** Only the cost of `untested-functions` passes 0.05 in its own suite, with p = 0.04. `rule-baseline` cost less in 5 of 5 cases, and
  5 cases cannot give a p below 0.06.
- **The skill now suffices.** `guided` was not better than `kast`. Its one misleading answer lists two local functions, which the question leaves out.
  Its cautious answer was exact.
- **Kast took longer.** The sum of the session times is 45 minutes with `source`, 56 with `kast` and 91 with `guided`. Sessions ran beside each other, so
  these times are only an upper bound.

Each case ran once in each arm on one model at low effort, and all cases come from two repositories. The result says nothing about other
models or other code.

**Sessions that ran again:** the 5 Konsist cases of `untested-functions` in `guided`. A session had started the Kast coordinator inside its own mount namespace,
so Kast refused each request about Konsist with `OUT_OF_SCOPE`. Their first answers were 3 trusted, 1 cautious and 1 warned, for $2.45, and the table leaves them out.
The harness now starts Kast outside the sessions. The same fault stopped the 5 `kast` sessions before they reached the model.

## Next comparison: the plan

Written on 30 December 2026, before the first session. Changed on 31 December 2026, still before the first session: the sessions run in
Claude Code, on Sonnet (`claude-sonnet-5-6`) at low effort, and **Sonnet decides both parts.** The arms, cases, measures, order and rules below
stay as written. The version of 30 December named Codex: Sol (`gpt-6.2-sol`) to decide and Luna (`gpt-6-luna`) as a second run.
It changed because GitHub Actions, which starts the Codex Cloud sessions, stopped starting jobs at the account's spending limit, and because 46 of
48 Luna sessions in Codex Cloud gave no answer that day.

The run records these settings before its first session: seed `20261231`; arm `kast` on the developer release 0.0.6463 of `c8b0f2357`;
arm `kast-before` on 0.0.6305; the harness of `9451396`, which lets a sandboxed session run `kast find`, `kast uses` and `kast recipe`, with one repair before the
first session: the query that warms the Host accepts exit 10. Kast 0.0.6305 answers it as partial on http4k, and the harness stopped there.
`run.json` records the commit of the run.

The question has two parts:

1. **Effect of the changes:** does a session with the new Kast take less time than one with Kast 0.0.6305?
2. **Effect of Kast:** does a session with the new Kast take less time than one with source tools?

The changes are #2039 and #2040 (functions that the type filter could not decide), #2041 (one compile of each search scope),
#2043 (a Java `get()` is no operator) and #2045 (`--not-called-in`). The run starts only when all five are on `main` and a developer release holds them.

### Arms and sessions

| Arm | Kast and skill | Cases | Sessions |
| --- | --- | --- | ---: |
| `source` | None | All of `type-facts`, `untested-functions` and `library-uses` | 21 |
| `kast` | The developer release of the `main` commit under test, with the skill of that commit | The same | 21 |
| `kast-before` | 0.0.6305 from `4c580bcbb`, with the skill of `d5ba3cb6a` (#2034) | All of `type-facts` and `untested-functions`, and `library-uses-atomics` | 16 |

`kast-before` is necessary for part 1. The old sessions ran beside each other, so their times cannot be compared with times from single sessions.
It leaves out the other 5 `library-uses` cases, because no change was made for them.

These stay equal in all arms of a run: the exact model ID at low effort, one Claude Code version, one machine with its sandbox, the case file and its revisions, the prompt, and the time
limit of 25 minutes. The result records each of them. The old result does not record its model ID.

### Measures

| Order | Measure | Contrast | Cases | Test |
| ---: | --- | --- | ---: | --- |
| 1 | Session time | `kast` / `kast-before` | 16 | Sign test, p < 0.025: at least 13 cases faster |
| 2 | Session time | `kast` / `source` | 21 | Sign test, p < 0.025: at least 17 cases faster |
| 3 | Trusted answers | Both | 16 and 21 | McNemar; described, no claim |
| 4 | Cost | Both | 16 and 21 | Ratio of totals and sign test; described, no claim |
| 5 | Cost and time for each trusted answer | Each arm | All of the arm | None |

- The two time tests share the 5% limit, thus 0.025 for each. The case counts assume no ties.
- For each time measure, the report also gives the ratio of the totals, for each suite and for all cases. One suite is too small for a claim: with 6 cases, only 6 of 6
  passes 0.05.
- **A faster arm with fewer trusted answers is no gain.** Part 1 or 2 holds only if `kast` also has at least as many trusted answers as the other arm.
- For each Kast session, the report gives the number of `kast` calls and the time in them. This separates a slow query from an agent that asks too often.
- The report names each misleading answer with its missed and extra lines.

### Which cases can show what

The changes were developed on some of these cases, so a gain there shows that the repair reaches the agent. It does not show a gain on other code.
The report gives both groups apart:

| Group | Cases |
| --- | --- |
| Used to develop a change (9) | The 4 `type-facts` cases below `core`, the 4 http4k cases of `untested-functions`, and `library-uses-atomics` |
| Not used (12) | The 2 `type-facts` cases below `connect`, the 5 Konsist cases of `untested-functions`, and 5 of `library-uses` |

`library-uses` has no old result beside which to put the new one, only the [screen](#screen-on-sonnet-29-december-2026) of two cases. There `source` was
exact each time, so expect a difference in time or cost and none in trusted answers.

### Before the first session

These steps start no model. If one fails, the run does not start.

1. **Check the machine** with `tool_suites_run.py check`. It checks isolation, local provider settings and the installed Kast. It cannot verify a remote login.
   Linux needs bubblewrap and permission to make user namespaces. Run `mise run answer-truth:bubblewrap` to install and test it. `NO_ISOLATION` means the CLI harness cannot isolate the session. On macOS this also happens inside another `sandbox-exec`, so start the run from a plain terminal. Each block repeats this check.
2. **Install the Kast of the block.** On a Mac, first run `brew install amichne/tap/kast`, because that command installs each build there. A session of a Kast arm stops with `WRONG_KAST` when another version is installed.
3. **Build both checkouts.** For http4k, run `kspKotlin`, `:http4k-template-rocker:compileTestRocker` and `:http4k-connect-ksp-generator:kspTestKotlin`. Without the
   last two, Kast misses generated sources of tests, and 3 functions and each search for `toList` over `connect` stay undecided. For Konsist, run `:lib:testClasses`.
4. **Check the grader** with `controls.yaml`.
5. **Ask Kast each question directly,** with both versions. Record the completeness, the difference from the key and the time.
   The new Kast must give a complete answer that equals the key in each of its 21 cases. Settle each exception before the first session, because sessions would only pay to find it again.
   [This check passed](#the-direct-answers) for Kast 0.0.6346. Do it again if the run uses a later build.

### The direct answers

`tool_suites_ask.py` asked these questions on 30 December 2026, without an agent. The new Kast is 0.0.6346 from main `8cf3224fc`, the first build with all five changes.

| Suite | Kast 0.0.6305: complete and equal to the key | Time | Kast 0.0.6346: complete and equal to the key | Time |
| --- | ---: | ---: | ---: | ---: |
| `type-facts` | 2 of 6 | 1,018 s | **6 of 6** | 242 s |
| `untested-functions`, http4k | 0 of 4 | 64 s to refuse | **4 of 4** | 85 s |
| `untested-functions`, Konsist | 0 of 5 | 819 s to refuse | **5 of 5** | 64 s |
| `library-uses-atomics` | 0 of 1 | 184 s | **1 of 1** | 10 s |
| The other `library-uses` cases | Not asked | | **5 of 5** | 113 s |

- **No list was wrong.** The 4 partial `type-facts` answers and the partial `library-uses-atomics` answer of 0.0.6305 also equal the key. An agent could not know that.
- **0.0.6305 refused each anti join** with `RIGHT_INPUT_INCOMPLETE`. Its agents then ask `kast uses` for each function, so its times here say nothing about a session.
- **Limits of the times:** each case ran once, on 4 processors. A second Host was busy during `library-uses-atomics` with 0.0.6305, and the new Kast answered the
  `library-uses` cases after an earlier pass over the same questions. Without that pass, `library-uses-atomics` took 31 s. That pass also searched the tests.

### Order of the run

1. One session runs at a time, with no build or other work on the machine.
2. The run has three blocks, which `tool_suites_run.py` makes: half of the `kast-before` cases, then all pairs of `source` and `kast`, then the other half of `kast-before`. Thus a slow
   hour of the model service does not fall on one version only. Only the start of a block changes the installed Kast.
3. A recorded seed sets the order of the cases, the halves, and which arm of each pair starts. Each arm starts first in 10 or 11 pairs.
4. The import and the start of the Host are outside the session time, and the report gives them apart. After each start, one query for a type that no case asks for warms the Host.

### Rules

- A session that reaches the time limit counts as not trusted, with 25 minutes as its time and its cost unknown.
- A session that the harness broke runs again. No other session runs again. The report lists each repeat with its reason and its first answer.
- After the first pair of each suite, check that the traces are readable, that `source` did not reach Kast, and that each Kast arm used its own version. Do not
  change a case, a prompt or the skill after that. If one must change, all sessions start again.
- Each run stops at $40 of recorded cost, repeats included, and then needs a new approval. A session without a known cost counts as $2 there.

### Estimate

**These numbers are for Sonnet, the model of this run.** After `before-1`, multiply its mean cost by the 58 sessions, and stop if the result is
more than the limit.

Codex reports tokens and no cost, so [the provider](tool_suites_provider.py) multiplies them by the list prices of 30 December 2026. The limit and the report use the same estimate.
Each session gets a context of 272,000 tokens, because a larger request has another price.

| | Sessions | Cost | Session time |
| --- | ---: | ---: | ---: |
| `source` and `kast` | 42 | $22 | 2.2 h |
| `kast-before` | 16 | $7 | 1.0 h |
| **All** | **58** | **$29** | **3.2 h** |

- **Basis:** the old totals of `type-facts` and `untested-functions`, and the screen's mean for `library-uses`. For that suite the cost comes from two cases, so it is the weakest part.
- **Cost:** the price that Claude Code reported. The changes can make `kast` cheaper than this.
- **Time:** probably too high, because the old sessions shared one machine, and the Kast times still include `rule-baseline`.
- **Not included:** the preparation. One first import of http4k takes about 10 minutes, and each Kast version needs its own.

### What each result leads to

| Result | Next step |
| --- | --- |
| Part 1 and part 2 hold | Report it for these cases and this model. Repeat on another repository before a general claim. |
| Part 1 holds, part 2 does not | The changes help, but Kast is not shown to be faster than search. Use the time in `kast` calls to choose the next change. |
| Part 1 does not hold | Read the traces for the new commands. If agents did not use them, change the skill. If they did, measure the query. |
| A `kast` answer is misleading | Find its cause before any claim about time. |

A test that does not pass is no proof that there is no difference.

### The result of the first run

58 sessions on 31 December 2026, from 14:40 to 17:34 UTC, with the settings above and the harness of `67dbecf`. No session ran again.
[The table](tool-suites/sonnet-2026-12-31.tsv) has each session.

**Kast saved no time against source tools. It gave a trusted answer in 21 of 21 cases, and source tools did in 12 of 21.**

| Measure | `kast` / `kast-before`, 16 cases | `kast` / `source`, 21 cases |
| --- | --- | --- |
| 1, 2. Faster sessions | 12 of 16, p = 0.04: **not shown** (13 needed) | 6 of 21, p = 0.99: **not shown** |
| Total session time | 37 min / 62 min, ratio 0.60 | 55 min / 37 min, ratio 1.48 |
| 3. Trusted answers | 16 / 16 | 21 / 12: 9 cases for `kast`, none against, p = 0.002 |
| 4. Cost | $7.06 / $7.74, ratio 0.91, cheaper in 10 | $9.49 / $13.08, ratio 0.73, cheaper in 13 |

- **Time for each suite**, `kast` / `kast-before`: `type-facts` 22 / 42 min, `untested-functions` 13 / 16, `library-uses-atomics` 2 / 3. `kast` / `source`:
  `type-facts` 22 / 17 min, `untested-functions` 13 / 13, `library-uses` 19 / 8.
- **For each trusted answer**, `kast` took $0.45 and 156 s, `kast-before` $0.48 and 232 s, and `source` $1.09 and 185 s.
- **Kast calls:** a `kast` session made 1 to 7 calls, median 4, and spent 33% of its time in Kast, median 38 s. A `kast-before` session made 2 to 9,
  median 4, and spent 51% in Kast, median 61 s. No `source` session called Kast.
- **Measure 3 makes no claim** in this run, because the plan made none. [The repeat](#repeat-the-plan) tests it.

The 9 answers of `source` that were not trusted:

| Case | Verdict | Missed | Extra |
| --- | --- | --- | --- |
| `type-facts-connect-messages` | misleading | `connect/ai/azure/fake/.../endpoints.kt:79` | |
| `type-facts-core-lens-specs` | misleading | | `core/core/.../lens/lensSpec.kt:419` |
| `type-facts-core-routing` | misleading | `core/api/graphql/.../routing/GraphQLPlayground.kt:14` | |
| `untested-functions-konsist-api-architecture` | misleading | | 9 functions of `KoArchitectureAssertion.kt` |
| `type-facts-core-filters` | warned | `ContractRouteMatcher.kt:132`, `clientFilterExtensions.kt:256` | |
| `untested-functions-http4k-lens` | warned | | `core/core/.../lens/extractInject.kt:36` |
| `library-uses-sequences` | warned | `core/testing/servirtium/.../traffic/extensions.kt:107` and `:115` | |
| `untested-functions-konsist-api-provider` | cautious: exact, not called complete | | |
| `type-facts-core-messages` | cautious | | |

**Harness repairs, both before a paid session:** the query that warms the Host accepts exit 10 (`67dbecf`), and block `before-2` started twice, because
a commit to the plan changed the checkout of the run and the harness stopped with `RUN_CHANGED` before its first session.

### Repeat: the plan

Written on 31 December 2026, after block `pairs` of the first run and before the repeat starts. In that block, 21 of 21 `kast` answers were
trusted and 12 of 21 `source` answers were: 7 `source` answers were wrong, and no pair had a wrong `kast` answer. The measures above describe trusted
answers and make no claim on them. Because the hypothesis comes from that block, only a new run can test it.

**Hypothesis:** with the same settings, `kast` gives more trusted answers than `source`.

- **Test:** exact McNemar test on the 21 pairs, p < 0.05, one-sided: `kast` trusted and `source` not, against the reverse.
- **Sessions:** block `pairs` only, 42 sessions with seed `20261232`, in a new results directory. Arms, cases, model, effort, Kast 0.0.6463, harness and
  rules stay those of the first run. `kast-before` does not run, because the hypothesis does not name it.
- **Limit:** $40 of recorded cost. The estimate from the first run is $23.
- **Also reported, with no claim:** the sign test on session time, the ratio of total costs, and the two runs together.

### The result of the repeat

42 sessions on 31 December 2026, from 17:35 to 19:14 UTC, with the harness of `0aef109`, which differs from `67dbecf` in this page only.
No session ran again. [The table](tool-suites/sonnet-repeat-2026-12-31.tsv) has each session.

**The hypothesis holds: `kast` gave a trusted answer in 21 of 21 cases and `source` in 15 of 21, with 6 cases for `kast` and none against, p = 0.016.**

| | `kast` | `source` |
| --- | ---: | ---: |
| Trusted answers | 21 | 15 |
| Not trusted | 0 | 3 cautious, 2 misleading, 1 warned |
| Total session time | 51.5 min | 42.8 min |
| Cost | $9.45 | $13.78 |
| For each trusted answer | $0.45, 147 s | $0.92, 171 s |

- **Time, no claim:** `kast` was faster in 6 of 21 cases, as in the first run. By suite, `type-facts` 19.5 / 17.3 min, `untested-functions` 18.1 / 16.5, `library-uses` 14.0 / 9.0.
- **Cost, no claim:** ratio 0.69, and `kast` cost less in 16 of 21 cases.
- **The wrong answers of `source`:** `untested-functions-konsist-api-architecture` listed the same 9 extra functions of `KoArchitectureAssertion.kt` as in the first run.
  `untested-functions-http4k-lens` listed `extractInject.kt:36` again, now called complete. `type-facts-core-filters` missed `ChaosStages.kt:77` and
  added `GraphQLPlayground.kt:14` and `ServerFilters.kt:383`.
- **Both runs together, no claim:** `kast` was trusted in 42 of 42 sessions and `source` in 27 of 42. Five cases were not trusted with `source` in both runs: wrong both
  times in `type-facts-core-filters`, `untested-functions-http4k-lens` and `untested-functions-konsist-api-architecture`, and wrong once and cautious
  once in `library-uses-sequences`, cautious both times in `type-facts-core-messages`.

### Medium effort: the plan

Written on 31 December 2026, after the first run and before this run starts. On Codex, more effort raised the exact answers of both arms. This run asks
whether it closes the gap in trusted answers that the first run found at low effort.

**Hypothesis:** at medium effort, `kast` gives more trusted answers than `source`.

- **Test:** exact McNemar test on the 21 pairs, p < 0.05, one-sided, as in [the repeat](#repeat-the-plan).
- **Sessions:** block `pairs` only, 42 sessions with seed `20261233` and `TOOL_SUITES_EFFORT=medium`. Arms, cases, model, Kast 0.0.6463, harness and rules
  stay those of the first run. It runs on a second machine at the same time as the repeat, so its times are compared within the run only.
- **Limit:** $60 of recorded cost, because medium effort can take more tokens.
- **Also reported, with no claim:** trusted answers and cost beside those of the first run at low effort.

### The result at medium effort

42 sessions on 31 December 2026, on a second machine, with the harness of `4f93a87` and Claude Code 2.1.358. No session broke, ran again or reached the
time limit. [The table](tool-suites/sonnet-medium-2026-12-31.tsv) has each session.

**The hypothesis holds: `kast` gave a trusted answer in 20 of 21 cases and `source` in 13 of 21, with 7 cases for `kast` and none against, p = 0.008.**

| | `kast` | `source` |
| --- | ---: | ---: |
| Trusted answers | 20 | 13 |
| Not trusted | 1 cautious | 1 cautious, 5 misleading, 2 warned |
| Total session time | 58.0 min | 56.2 min |
| Cost | $9.28 | $14.84 |

- **Time, no claim:** `kast` was faster in 6 of 21 cases, as in both runs at low effort. The `source` session of `untested-functions-konsist-api-provider`
  took 811 s, of which 514 s passed before a leftover background command was stopped. The table keeps 811 s.
- **Cost, no claim:** ratio 0.63, and `kast` cost less in 18 of 21 cases.
- **By suite, trusted `kast` / `source`:** `type-facts` 6 / 2 of 6, `untested-functions` 8 / 7 of 9, `library-uses` 6 / 4 of 6.
- **The answer of `kast` that was not trusted:** `untested-functions-konsist-api-architecture` was exact, but not called complete.
- **Three Sonnet runs together, no claim:** `kast` was trusted in 62 of 63 sessions and `source` in 40 of 63, with 22 cases for `kast` and none against.
  `type-facts-core-filters`, `untested-functions-http4k-lens` and `untested-functions-konsist-api-architecture` were wrong with `source` in all three runs.

### Haiku: the plan

Written on 31 December 2026, after the repeat and before this run starts. The two Sonnet runs found more trusted answers with Kast. This run asks the same
question of a smaller model. A result here describes Haiku only, because a gain of a weaker model [does not transfer](corpus.md#admit-a-task) to a stronger one.

**Hypothesis:** with Haiku (`claude-haiku-5-5`) at low effort, `kast` gives more trusted answers than `source`.

- **Test:** exact McNemar test on the 21 pairs, p < 0.05, one-sided, as in [the repeat](#repeat-the-plan).
- **Sessions:** block `pairs` only, 42 sessions with seed `20261234`, on the machine of the first run. Arms, cases, Kast 0.0.6463, effort, harness and rules stay
  those of the first run.
- **Limit:** $20 of recorded cost.
- **Also reported, with no claim:** the sign test on session time, the ratio of total costs, and each answer that is not trusted.

### The Haiku run, stopped at 30 of 42 sessions

The run started on 31 December 2026 at 19:16 UTC with the harness of `1f8c656`, and was stopped at 20:50 UTC on request, after 15 of its 21 pairs. A
container restart at 19:50 UTC stopped one session before it wrote a result; that session ran again. [The table](tool-suites/haiku-2026-12-31.tsv) has
each finished session. **The planned test needs all 21 pairs, so it is not decided.** The numbers below describe the 15 pairs that ran, with no claim.

| | `kast` | `source` |
| --- | ---: | ---: |
| Trusted answers | 9 | 1 |
| Not trusted | 3 cautious, 2 misleading, 1 warned | 1 cautious, 3 misleading, 10 warned |
| Total session time | 44.0 min | 33.7 min |
| Cost | $1.75 | $1.91 |

- **Pairs:** 8 for `kast` and none against.
- **Why two `kast` answers were wrong:** in `library-uses-sequences` and `library-uses-to-list`, `kast recipe collect --library` returned one row for each
  imported version of the standard library, as [the recipe](../../agent-tools/skills/kast/recipes.md) says. The agent took the uses of one row, so it
  missed every use in `connect/ksp-generator`, which imports another version. In 63 Sonnet sessions this did not happen.
- **Cautious `kast` answers:** in `library-uses-first`, `type-facts-core-lens-specs` and `type-facts-core-routing` the list was exact, but the agent did
  not call it complete.

### Opus: the plan

Written on 31 December 2026, after the medium-effort result and before this run starts. Three Sonnet runs found more trusted answers with Kast. A stronger
model may read source well enough to close that gap, so this run asks the same question of Opus.

**Hypothesis:** with Opus (`claude-opus-5-6`) at low effort, `kast` gives more trusted answers than `source`.

- **Test:** exact McNemar test on the 21 pairs, p < 0.05, one-sided, as in [the repeat](#repeat-the-plan).
- **Sessions:** block `pairs` only, 42 sessions with seed `20261235`, on a second machine. Arms, cases, Kast 0.0.6463, effort, harness and rules stay those of
  the first run.
- **Limit:** $80 of recorded cost.
- **Also reported, with no claim:** the sign test on session time, the ratio of total costs, and each answer that is not trusted.

## Screen on Sonnet, 29 December 2026

This is a screen: one session for each arm on 13 of the 32 cases, at low effort. It decides which suites to run. It is no result to quote,
and [a comparison needs fresh sessions](corpus.md#admit-a-task). Kast 0.0.6291, main `383b4a33fff0186a2acaa1cc7e6c84be993f1ff8`.

| Suite | Cases | Trusted: `source` | `kast` | `guided` | Cost: `source` | `kast` | `guided` |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `type-facts` | 3 | 1 | 1 | **3** | $2.24 | $1.95 | **$1.64** |
| `untested-functions` | 4 | 2 | **4** | **4** | $2.12 | **$1.13** | $1.26 |
| `rule-baseline` | 2 | 2 | 2 | 2 | $1.63 | $0.69 | **$0.35** |
| `library-uses` | 2 | 2 | 2 | 2 | $1.01 | $0.89 | **$0.69** |
| `call-replacement` | 2 | 2 | 1 | 2 | $0.29 | $0.28 | $0.32 |
| **All** | **13** | **9** | **10** | **13** | **$7.29** | **$4.94** | **$4.26** |

Each of the 13 `guided` answers was exact and called complete.

### Which suites to run

| Suite | Decision | Reason |
| --- | --- | --- |
| `type-facts` | Run for correctness and cost | `source` called 2 of 3 wrong lists complete. At that rate the paired test needs 9 cases, and the suite has 6. |
| `untested-functions` | Run for cost first | `source` was exact on 3 of 4, and sure of 2. Cost fell on 4 of 4 cases with `kast`, and on 3 of 4 with `guided`. At that rate a gain in exact lists needs 24 cases, and the suite has 9. |
| `rule-baseline` | Run for cost | `source` was exact each time, and paid 2.4 to 4.6 times as much. |
| `library-uses` | Run for cost, at low priority | `source` was exact on 5 of 5 cases. |
| `call-replacement` | Do not run | `source` was exact on 6 of 6 cases at $0.15 each. The agent reads the generated files whole, so there is nothing to improve. |

### Kast cost less but took longer

The 13 sessions took 22 minutes with `source`, 39 with `kast` and 62 with `guided`. Sessions ran beside each other on 4 processors and shared one
Host, so these times are only an upper bound. Measure time with one session at a time. In `type-facts`, most of it is in Kast
queries over all of `core` or `connect`.

### What stops the agent

1. **The skill did not name the new commands.** In two `type-facts` cases of the screen, the `kast` agent did not use `--return-type`, and gave a wrong
   list that it called complete. `SKILL.md` now names each command, and in the comparison each `type-facts` agent used it.
2. **`--return-type` over `core` is partial.** Four modules cause it: `core/incubator`, `core/server/shutdown-integration-test`,
   `core/template/jte` and `core/template/pug4j`. They compile without an error. The rows are right, but the agent then checks
   the rest by hand, which took most of the time in `type-facts`.
3. **The documented anti join fails on http4k.** Over `core/core` it stops with `RIGHT_INPUT_INCOMPLETE`, so agents ask `kast uses` for each function.
   The filter `--not-called-in` replaces it. One query for each http4k case is complete and gives the key: 124, 125, 137 and 66 functions. No session has used it yet.
4. **Java library methods are refused.** The key of `library-uses-atomics` has no Kast answer, because a search that meets a Java library
   declaration is rejected.

## Is Kast right on these cases?

Before the sessions, Kast answered the questions itself. Where the two differed, the key was wrong each time, and its program was corrected.

| Suite | Lists or functions compared | Different |
| --- | ---: | ---: |
| `type-facts` | 16 lists, 1,005 lines | 0 |
| `untested-functions` | 1,546 functions | 2 |
| `rule-baseline` | 10 lists of entries that no longer agree | 0 |
| `library-uses`, Kotlin functions | 15 lists | 0 |
| `call-replacement` | 12 lists | 0 |

The 2 functions are an `equals` and a `toString`. Code calls these with `==` or in a string template, where the compiler gives no warning. Thus
the questions leave out `equals`, `hashCode` and `toString`.

For `rule-baseline`, the table leaves out the calls that no entry allows. Kast had each expected call, and it also lists each call of
an exceeded entry there.

## Commands

For a spot check with no new agent login, [use an existing session](#use-an-existing-session).
For CLI runs, [the harness](tool_suites_agent.py) and [the provider](tool_suites_provider.py) list the required environment variables.
The CLI runs as a non-root user on Linux with bubblewrap or on a Mac. Install the agent program outside `/tmp`, which the sandbox hides.

```sh
python3 replacement_workspace.py write --out REPLACEMENT      # the project of call-replacement
python3 tool_suites.py plan                                   # the cases of each suite and their sizes
cd tool-suites
promptfoo eval -c controls.yaml --no-cache -o CONTROLS.json   # right and wrong replies; needs no model and no Kast
python3 ../tool_suites.py controls CONTROLS.json
promptfoo eval -c untested-functions.yaml --no-cache --no-table --no-write -j 1 -o RESULTS.json
promptfoo eval -c untested-functions.yaml --filter-providers '^source$' --filter-pattern konsist ...   # one arm, some cases
python3 ../tool_suites.py report RESULTS.json...
```

Build both checkouts before a run, and [install Kast from the latest main](../AGENTS.md#run-on-the-latest-main). Without the build,
Kast cannot analyze generated sources and gives partial answers. To make the cases again, see the usage text of
[`tool_suites_freeze.py`](tool_suites_freeze.py).

### Use an existing session

From `experiments/answer-truth`, prepare a question for the agent you already have. The commands need no provider, API key or Codex login.
Choose a new directory outside the project. The `kast` arm checks the installed version and project readiness and includes the skill.
Use `source` in a separate session without Kast for the same question. The `kast-before` arm checks for 0.0.6305 and copies the skill from
`d5ba3cb6a`. The `guided` arm also names the relevant section in the current skill.

```sh
export TOOL_SUITES_HTTP4K=/path/to/pinned/http4k
export TOOL_SUITES_KAST_VERSION=0.0.6372  # set this to the build under test
case_id=library-uses-atomics
task="$(mktemp -d)/task"
python3 tool_suites_run.py session "$case_id" kast --out "$task"
# After the agent saves its reply
python3 tool_suites_run.py grade "$case_id" "$task/tmp/answer.json"
```

The caller supplies isolation. Give the agent the pinned project and `$task` at their original paths, with write access only to `$task/tmp`.
Keep the harness, answer key, build output and other sessions out of view. Have it read `$task/question.txt` and save its reply in `$task/tmp/answer.json`.
Grade outside the session. Only an exact answer marked complete exits with status 0. A different verdict exits with 1.
Keep these checks separate from the comparison because they supply no timing or cost records.

### Run the comparison

The [next comparison](#next-comparison-the-plan) has its own command, because one Kast can be installed at a time. It costs money.
A separate Codex CLI requires `CODEX_API_KEY` and uses a fresh, empty Codex home. It never copies or updates your current login.

```sh
export ANSWER_TRUTH_REPLACE_INSTALLATION=1 ANSWER_TRUTH_WORK=DIRECTORY
export TOOL_SUITES_PROVIDER=codex TOOL_SUITES_MODEL=gpt-6.2-sol                    # or gpt-6-luna; or claude and its model
python3 tool_suites_run.py check source kast                                       # the sandbox, local settings and Kast
install() { ANSWER_TRUTH_BUILD=$1 ../../config/answer-truth/answer-truth install; }     # `kast upgrade` has only the newest builds
python3 tool_suites_run.py plan --seed SEED                                        # the sessions in their order
python3 tool_suites_ask.py --arm kast --out ANSWERS.jsonl                          # the questions without an agent; no cost
install developer-v0.0.6305
python3 tool_suites_run.py run before-1 --seed SEED --out RESULTS --limit-usd 40
install developer-v0.0.N
python3 tool_suites_run.py run pairs --seed SEED --out RESULTS --limit-usd 40
install developer-v0.0.6305
python3 tool_suites_run.py run before-2 --seed SEED --out RESULTS --limit-usd 40
python3 tool_suites.py report RESULTS/*.result.json
```

The run stops at a session that the harness broke. The same command continues, and keeps the result of the broken session. `RESULTS/run.json` records the
Kast versions, the model and the commits of the run, and a block stops with `RUN_CHANGED` when one of them differs.

## Features without a suite

- **Deterministic tests decide these:** `kast edit restore`, the SARIF output, evidence classes and waivers of rules. An agent decides nothing there.
- **Kast states a limit:** Operator forms of a library function always make the answer partial.
