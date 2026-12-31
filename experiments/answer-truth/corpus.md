# Evaluation corpus: what it can show

**Keep a task only when a capable agent with source tools can fail it.** The audit of 21 December 2026 removed 172
tasks. With source tools alone, Sol 6.2 low passed 200 of 205 attempts on them. With Kast it also passed 200 of 205.
Those tasks cannot show an improvement for that agent, whatever Kast does.

Read this document before you add a case or start an agent run.

## What each instrument can show

The table is in order of the evidence that it can give now.

| Instrument | Claim that it supports | Room to improve | State |
| --- | --- | --- | --- |
| Name frequency on [http4k](name-frequency.md) and [Konsist](name-frequency-konsist.md): 24 cases in each | A complete caller list costs less with Kast for Sonnet. For Haiku, fewer lists need a check | Cost: lower on 47 of 48 cases for Sonnet and 42 of 48 for Haiku. Lists: large for Haiku. For Sonnet, two runs on Konsist show no clear gain. | Keep as the headline, to measure cost and lists to check. |
| [Gate D](README.md#gate-d): find the call that a diff breaks | An affected report makes a review find more defects | Terra alone found 23 and 24 of 44. With the report and the request to check it, 44 of 44. Haiku alone found 39, and 44 with the report. | Keep for Terra. Haiku leaves too little room. Sol has no run on it. |
| [Compiler oracle](compiler-oracle.md): 676 declarations | Kast answers are correct, and it states when they are complete | 0 wrong answers. Kast declined 2 scoped and 14 unscoped questions. | Keep. It guards correctness without a model. |
| [Wide change sets](#wide-change-sets): 6 files, 75 functions | An agent finds every caller across a large change | Correctness: little for Haiku. Cost: Haiku with Kast cost 0.43 times source, and 0.96 times on [Kast 1.0.2](name-frequency.md#cost) with another prompt. | Keep to measure cost. Sol has no run on it. |
| [Gates A and B](README.md#results) | The same as the compiler oracle, on 200 functions and 30 diffs | 7 declined questions | Keep. Gate D uses the same recipe. |
| [Tool suites](tool-suites.md): 32 cases on http4k, Konsist and a generated project | Each newest command makes a complete list correct or cheaper | 20 cases of three suites on Sonnet: source alone gave 14 trusted lists, and Kast 20 for 0.55 times the cost. | Run once on `type-facts`, `untested-functions` and `rule-baseline`. `library-uses` is only screened. Do not run `call-replacement`: source solved all 6. |
| [Outside use](outside-use.md): a screen of 24 cases on six repositories | Kast helps where names are shared, or where many modules are in scope | Not known. Without Kast, search and read tools gave 4 of 6 trusted answers for shared names in a wide scope, and 6 of 6 in each other stratum. | Ask for approval of the comparison. It can have 37 cases in each stratum from ten repositories. |
| [List retrieval](navigation.md) | The first list from Kast needs fewer corrections than a text search | Kast is near its limit | Keep the retrieval. Do not run the agent stage again. |

The agent stage of list retrieval is closed. Terra was exact on 196 of 200 cases when it started from the source list, so at
most four cases can improve. Its code stays because the retrieval report uses it.

## Admit a task

These rules have an order. Each step needs the result of the step before it.

1. **Exceed the solved size.** Sol already solved caller tasks with 4 functions, and others with 56 call sites. A new
   caller task must exceed both numbers. `SOLVED` in [`change_sets.py`](change_sets.py) applies the rule.
2. **Screen the family, not the task.** Give a sample of the family to Sol with source tools alone. Admit or reject the
   whole family. Do not keep only the tasks that failed, because a second run of those tasks improves by chance.
3. **Calculate the number of cases.** An exact two-sided McNemar test needs at least 6 pairs that Kast wins, with no
   pair that it loses, to reach p < 0.05. Divide 6 by the miss rate from the screen. The result is the smallest useful
   number of cases, because it assumes that Kast corrects every miss. If the screen has no miss, reject the family.
4. **Discard the screen runs.** Run both arms again, in fresh sessions, for the comparison.
5. **Name the mechanism.** State which Kast answer changes the result. A repair that depends on one local rule has no
   such answer, and a more difficult repair of that type does not help.

Do not use these properties as a reason to admit a task:

- An output limit that only the experiment applies. It makes source search fail for a reason that users do not have.
- A failure of a weak agent only. Luna improved from 127 to 160 of 204 attempts on the removed tasks. Sol has
  no such gap on the same tasks, so the gain does not transfer to a more capable agent.
- A decrease in tool output when both arms pass. Measure the total cost of the session instead.

## Next runs

1. **Run the name-frequency cases with Sol.** This shows if the saving also occurs in Codex. It needs a renewed sign-in.
   Measure cost. Do not expect a gain in reliable lists: with [clear rules](name-frequency-konsist.md#results-of-the-second-run), Sonnet with
   source search alone gave 167 trusted lists of 172.
2. **Leave out delegated functions when cases are selected again.** If an object implements an interface with `by`, its callers
   can be counted for the interface function or not. That made four Konsist cases unclear.
3. **Screen gate D with Sol, at low priority.** Use `cases/review-http4k-core-d6.json`, which `run` accepts, with only the
   `plain` condition. A paired run needs at least 6 misses in 44 cases. Haiku missed 5 in [run d6](README.md#gate-d), and
   at that rate a gain needs at least 53 cases. If Sol misses fewer than 6, gate D supports a claim for Terra only.

Use the compiler oracle for each query change. [#1708](https://github.com/amichne/kast/issues/1708) puts it in CI.

## Wide change sets

One case is one production file. The question asks for every call site of each function that the oracle covers in that
file. The expected lines come from [the frozen compiler oracle](cases/compiler-http4k-core.json), so a case needs no new
build and no agent decides the answer.

| Case | Functions | Call sites | Lines that contain a name | Functions that a text search answers exactly |
| --- | ---: | ---: | ---: | ---: |
| `core/Uri` | 18 | 246 | 1,097 | 7 |
| `core/cookie/CookieExtensions` | 10 | 65 | 784 | 3 |
| `core/http` | 6 | 188 | 699 | 0 |
| `filter/Gzip` | 10 | 73 | 147 | 5 |
| `lens/lensSpec` | 26 | 137 | 1,515 | 0 |
| `routing/static` | 5 | 82 | 125 | 3 |
| Total | 75 | 791 | 4,367 | 18 |

A case leaves out every override. A call through the overridden declaration can run the override, but the oracle counts
only calls that the compiler binds to the override itself. An agent that lists both kinds would be marked wrong.

On 21 December 2026, Kast 0.0.5729 answered all 75 functions exactly and stated that each answer was complete. Kast can
thus supply the correct answer for every case.

The question is larger than the solved size, but it is the same type of question. The largest solved task had 2,145
lines that contain a target name. No case here exceeds that number. A script that filters text search may solve these
cases, so the screen decides whether the family stays.

```sh
python3 change_sets.py plan --checkout HTTP4K
python3 change_sets.py prompt --checkout HTTP4K --case core/Uri > PROMPT.txt
python3 change_sets.py grade --checkout HTTP4K --case core/Uri --answer ANSWER.txt
```

`HTTP4K` is a clean checkout of the [recorded revision](README.md#workspace). There is no agent runner in this
directory: give the prompt to the agent and grade its answer. An answer solves a case only when every list is exact.
Hide the repository, the expected answers and, for the source arm, Kast from the agent.

### First comparison, 21 December 2026

**Kast decreased the cost of each case for Haiku 5.5 low. It did not show a significant increase in correctness.** Each
arm had three fresh sessions for each case. The source arm could not reach Kast. The Kast arm had the command and the
shipped skill text, and its use was optional. [`change-sets-haiku.tsv`](change-sets-haiku.tsv) records the 36 episodes.

| Measure | Source | Kast | Test over 6 cases |
| --- | ---: | ---: | --- |
| Exact functions in all runs (primary, by case) | 214 of 225 | 223 of 225 | Kast better on 4, worse on 2, p = 0.69 |
| Runs with every list exact | 11 of 18 | 16 of 18 | Not tested |
| Cost at list price | $0.501 | $0.159 | Kast lower on 6 of 6, p = 0.031 |

- **Cost.** The geometric mean of the six cost ratios is 0.43. The p-value is for a secondary measure, without a
  correction for more than one test. The ratios go from 0.13 for `lens/lensSpec` to 0.85 for `routing/static`.
- **Correctness.** Source search missed or added a few sites in most failures. Only `core/http` failed in all three source
  runs, because calls to a function with the same name on another type were included. Kast solved it three times.
- **Kast arm failures.** One run did not use Kast and missed a call. One run wrote a line number that does not exist.
- **Grading.** The grade uses the full paths on the lines of each label. Text around the answer does not fail a run. Two
  Kast runs wrote a short remark after the answer. The first reply is graded, and the cost includes the remark.
- **Limits.** The sample is one module, one Kast build (0.0.5729) and one small agent. An earlier screen of seven cases
  led to the removal of overrides. Its runs and 15 started comparison episodes do not count. The result does not apply to
  Sol.

## Findings to keep

These results stay valid at their revision. Do not run the studies again to repeat them.

- **The skill description controls the first query.** With the command for a known declaration in the description, both
  agents started with a successful direct lookup on 12 of 13 tasks, up from 0 (adjusted p = 0.00098). The product
  includes that description. The number of verified edits did not change. This measure has no more room.
- **Kast returns less text for caller work.** With equal results, Sol received less tool output on 16 of 17 labelled
  reviews, 27 of 34 reviews in Kast and 16 of 18 renames. This is tool output, not total tokens or cost.
- **A request for Kast adds tokens to short repairs.** Paired visible tokens increased 3.8% for Sol and 5.7% for Luna.
  Without a request, no agent used Kast in 96 sessions.
- **A caller list does not select tests.** On `admits`, no test called the function directly, but 41 test files failed.

## Not part of this corpus

[`natural-tasks`](../natural-tasks/README.md) holds an owner-approved protocol for real repairs, so this audit did not
change it. Its tasks have the same problem. Only two of the six qualified tasks have a Sol run, and Sol verified both in
both arms. In the last local rounds, Terra verified 16 of 20 episodes with source tools and 23 of 30 with a Kast arm.
Screen the other four tasks with Sol, source tools only, before any confirmation run. If Sol verifies them, retire the set.

Haiku 5.5 low ran those four tasks on 21 December 2026, with source tools only and three fresh sessions for each task. It
verified 9 of 12:

| Task | Verified | Cost of the three sessions at list price |
| --- | ---: | --- |
| `http4k-http-body-roundtrip` | 3 of 3 | $0.025, $0.023, $0.023 |
| `spring-direct-field-collection-limit` | 3 of 3 | $0.012, $0.014, $0.009 |
| `kestra-webhook-part-ownership` | 3 of 3 | $0.300, $0.482, $0.026 |
| `javalin-etag-response-semantics` | 0 of 3 | $0.006, $0.010, $0.018 |

- The first three tasks leave no room for a gain in completion, because a small agent repairs them without Kast.
- Javalin failed the same two hidden tests each time. Haiku let status 201 and 204 become 304. That is an error about HTTP,
  not a missing search result. Javalin is also a Maven project, which Kast does not support.
- There was no Kast arm, so these runs do not compare cost. The machine ran out of memory during one Kestra session, so do
  not use the Kestra costs for a comparison.
