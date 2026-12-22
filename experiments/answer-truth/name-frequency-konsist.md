# Name frequency on Konsist

## Pre-registration

Written on 22 December 2026 UTC, before any counted session. The sections up to [the results](#results) do not change after
the first counted session starts.

### Question

[The first run](name-frequency.md) used http4k, which was also used to develop Kast. Do its results occur in a repository
that Kast development did not use?

### Repository

[Konsist](https://github.com/LemonAppDev/konsist) `d292a43d7bc25b6558a692bd4bf8a8b2e4042cda`, module `lib`. It has 1,511 Kotlin
files and no Java file. This repository did not mention it before this test. The choice used only the source text. No
Kast answer had a part in it. The test needs one large JVM module that holds its own tests and has functions in each band.

| Candidate module | Functions with rare, medium and common names | Different common names |
| --- | --- | ---: |
| **Konsist `lib`** | 1,277, 340 and 227 | 90 |
| Exposed `exposed-core` | 773, 229 and 52 | 16 |
| Misk `misk` | 332, 69 and 47 | 15 |
| ktlint `ktlint-ruleset-standard` | 760, 8 and 1 | not counted |

### Answer key

The expected lines come from the Kotlin compiler, never from Kast. [`batch_oracle.py`](batch_oracle.py) marks all 2,480
functions of the module, overrides included, and compiles the module and its five test source sets once.

- On http4k, this method gave the same Kotlin lines as [the frozen oracle](cases/compiler-http4k-core.json), which marked one function
  in each compile. All 504 functions that both methods cover agree.
- On Konsist, two full compiles gave the same uses for all 2,480 functions.
- The key and the cases were frozen before the first Kast query on Konsist: [the key](cases/compiler-konsist-lib.json) and
  [the cases](cases/name-frequency-konsist-lib.tsv).

### Cases

The bands, the number of functions and the matching rule are those of the first run. A fixed seed selects the functions.

| Group | Cases | Functions in a case | Calls in a case | Lines that contain a name, in a case |
| --- | ---: | --- | --- | --- |
| Rare | 6 | 5 | 33 or 34 | 63 to 69 |
| Medium | 6 | 5 | 33 or 34 | 143 to 285 |
| Common | 6 | 5 | 33 or 34 | 1,658 to 10,912 |
| Whole files | 6 | 5 to 25 | 69 to 193 | 236 to 583 |

- A function can have at most 19 calls in a frequency case, against 40 in the first run. A rare name is on at most 19 lines, so
  a function with more calls has no equal in that band.
- The common cases are not independent. They use 14 names, and each one has a function `getInstance`.

### Sessions

- Haiku 5.5 runs each case three times in each arm: 144 sessions. Sonnet 5.6 runs each case once in each arm: 48 sessions.
  The effort, the tools, the prompt form, Kast 0.0.5729 and the skill text are those of the first run.
- Each session has an empty `/tmp` of its own. It cannot reach this repository, the key or another session. The source arm
  cannot reach Kast.
- The first run counted a list as unreadable if the function name was between the label and the confidence. Here that list is read.
- The rules for a session without a result, for 25 minutes and for a second reply are those of the first run.
- Smoke sessions on `common-3` and `wide-ModuleUtil` checked the runner. They do not count. Those cases run again.

### Analysis

`python name_frequency.py report --ledger LEDGER.tsv` prints each measure. Each model is analyzed separately. There are three
primary measures, and each one has the limit p < 0.0167.

- **Primary 1, cost.** The cases where the mean Kast cost is lower, over all 24 cases, with an exact two-sided sign test.
- **Primary 2, cost pattern.** The rank correlation between the lines that contain a name and the cost ratio, over the 18
  frequency cases, with a two-sided permutation test. The pattern holds if the correlation is negative.
- **Primary 3, lists to check.** The cases where Kast gives fewer lists that are not both exact and called complete, over all 24
  cases, with an exact two-sided sign test.
- **Secondary.** Misleading lists, the cost ratio of each group, and the number of lists of each kind.

The results are reported whether they agree with the first run or not.

## Amendment

Written on 22 December 2026 UTC, after the first run of all 192 sessions and before the Kast arm ran again. The text above did
not change.

**The Kast arm of the first run is void.** Kast rejected the first query in all 96 sessions of that arm with
`CONFIGURATION_CONFLICT`. The operator had started the Kast Host without `GRADLE_USER_HOME`, but the shell of each session sets it.
Thus, the sessions did not test the question. Haiku 5.5 got no Kast answer in any of its 72 sessions. Sonnet 5.6 found
a correct environment in 22 of 24 sessions.

- All 96 sessions of the Kast arm run again, for both models. The Host now has the environment of the sessions.
- The 96 source sessions stay. They do not use Kast, so the fault did not touch them. They do not run again.
- The runner stops if a session meets this conflict again.
- [`name-frequency-konsist-void.tsv`](name-frequency-konsist-void.tsv) keeps the void sessions. The decision to repeat them came
  after their results were seen: Haiku had 33 trusted lists of 516, and Sonnet had 168 of 172.
- The cases, the measures and their limits stay the same.

## Results

The run ended on 22 December 2026 UTC. [`name-frequency-konsist.tsv`](name-frequency-konsist.tsv) records the 192 counted
sessions: the 96 source sessions of the first run and the 96 repeated Kast sessions. Each one gave a result. Each session in the
repeated Kast arm got answers from Kast.

**Kast cost less for both models, as on http4k. Haiku 5.5 also gave many more lists that need no check. For Sonnet 5.6, that
advantage comes from rules that the prompt did not state clearly.** The cost pattern was not significant for either model.

| Registered measure, limit p < 0.0167 | Haiku 5.5 | Sonnet 5.6 |
| --- | --- | --- |
| Primary 1: cases where Kast cost less | 22 of 24, p = 0.00004: holds | 23 of 24, p = 0.000003: holds |
| Primary 2: correlation of text lines and cost ratio, 18 cases | -0.30, p = 0.22: not shown | -0.48, p = 0.048: not shown |
| Primary 3: cases with fewer lists to check, Kast against source | 22 against 0, p = 0.0000005: holds | 11 against 0, p = 0.001: holds, but see [the check](#what-the-sonnet-difference-means) |
| Secondary: cases with fewer misleading lists, Kast against source | 11 against 1, p = 0.006 | 7 against 0, p = 0.016 |

### Cost

The mean cost of one session at list price. The ratio is the geometric mean over the cases.

| Cases | Haiku source | Haiku Kast | Ratio | Sonnet source | Sonnet Kast | Ratio |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Rare names | $0.0126 | $0.0061 | 0.49 | $0.129 | $0.080 | 0.65 |
| Medium | $0.0208 | $0.0113 | 0.53 | $0.270 | $0.139 | 0.52 |
| Common names | $0.0329 | $0.0067 | 0.30 | $0.328 | $0.134 | 0.42 |
| Whole files | $0.0183 | $0.0134 | 0.72 | $0.235 | $0.165 | 0.72 |

Common names have the lowest ratio for both models, which is the direction of the first run. The evidence for a steady pattern is
too weak for the registered limit. Source cost less on `common-1` and `medium-1` for Haiku, and on `wide-KoScopeCreatorCore` for Sonnet.

### Lists

| Lists | Haiku source | Haiku Kast | Sonnet source | Sonnet Kast |
| --- | ---: | ---: | ---: | ---: |
| Exact, and called complete | 272 of 516 | 499 of 516 | 140 of 172 | 170 of 172 |
| Exact, but not called complete | 73 | 5 | 0 | 0 |
| Wrong or unreadable, and not called complete | 144 | 9 | 15 | 2 |
| Wrong, but called complete | 27 | 3 | 17 | 0 |

### What the Sonnet difference means

This check was not registered. It looked at each list that Sonnet got wrong with source search. Almost all of them had
one of three causes, and none of these is a missed call:

- **Calls to an override.** The class that implements an interface calls its own override. The compiler selects the
  override there, and the key follows the compiler. Sonnet counted those lines for the interface function.
- **Documentation files.** `testsnippet` also has 10 `.ktdoc` files. The prompt excludes documentation but does not name those files.
- **Short paths.** Two sessions left out `lib/src/`.

The same change to the grading of both arms gives these counts of trusted lists:

| Grading | Haiku source | Haiku Kast | Sonnet source | Sonnet Kast |
| --- | ---: | ---: | ---: | ---: |
| Registered | 272 | 499 | 140 | 170 |
| Calls to an override accepted | 290 | 504 | 156 | 170 |
| All three accepted | 299 | 505 | 171 | 171 |

With all three accepted, primary 3 still holds for Haiku (22 against 0), but Sonnet has no difference (1 against 1). Then
misleading lists show no significant difference for either model (Haiku 9 against 2, p = 0.065). Use this run
to claim a lower cost for both models and fewer lists to check for Haiku. Do not use it to claim more reliable lists for Sonnet.

### Other checks

- No session ran a Gradle build. No session read a file of another session.
- Without the tokens that the prompt cache served, Kast used fewer tokens on 23 of 24 cases for both models.
- The three misleading Kast lists are from Haiku. Two have extra lines, and one has a wrong file name.

### Finding from the void run

One difference in the environment stopped Haiku completely. Kast rejected each query because `GRADLE_USER_HOME` was set in the session
but not when the Host started, although both used the same directory. In 60 of 72 sessions, Haiku tried `kast stop`, as the
recovery text says, and still got no answer. The isolation of the sessions can be the cause of the failed stop. The conflict itself also
occurs without isolation, when only one of the two shells sets the variable. Kast 0.0.5729 has this fault. Later source compares
the directories: a request that states the recorded Gradle home reuses the running Host, and any other home is rejected by name.

### Limits

- The Kast arm ran after the source arm, and the decision to repeat it came after the first results were seen.
- The six common cases use only 14 names. The whole-file cases have fewer calls than the largest http4k change sets.
- Sonnet has one session for each case and arm. Both models ran at low effort in one harness.
- The questions ask only for callers. They do not show the cost of a complete repair.

## Second Sonnet run, with clear rules

### Registration of the second run

Written on 22 December 2026 UTC, before any session of this run. This part does not change after the first session starts.

**Question.** The first run could not show if Kast makes the lists of Sonnet 5.6 more reliable, because most errors came from
rules that the prompt did not state. Is there a difference when the prompt states them?

**Changes to the prompt.** Both arms get the same text. It now says that:

- a call for which the compiler selects an override is not a call to the function that it overrides;
- only `.kt` and `.java` files count, and `.ktdoc` files are documentation;
- each path starts with `lib/src/`.

A list with a line from another kind of file now counts as wrong and not as unreadable. The rest of the grading is that of the first run.

**Sessions.** Sonnet 5.6 runs each of the 24 cases once in each arm: 48 new sessions. Both arms run at the same time, on the same
Kast 0.0.5729, which is still the latest `main`. No earlier session counts. The other rules are those of the first run. The runner
stops if a Kast session meets the configuration conflict.

**Analysis.** Each measure compares the arms with an exact two-sided sign test over the 24 cases.

- **Primary, lists to check.** The cases where Kast gives fewer lists that are not both exact and called complete. Kast is
  better if p < 0.05.
- **Secondary.** Misleading lists, the cost over all cases, the cost pattern and the cost ratio of each group.

With the first run graded by similar rules, both arms had 171 trusted lists of 172. Thus, a result without a
difference is likely, and it would show that Sonnet leaves no room on this measure. It would not show that the arms are equal.

**Limit.** The cases are those of the first run, so this run is no independent test of the cost.

### Results of the second run

The run ended on 22 December 2026 UTC. All 48 sessions gave a result, and none ran again.
[`name-frequency-konsist-clear-rules.tsv`](name-frequency-konsist-clear-rules.tsv) records them. No session met the
configuration conflict or ran a Gradle build.

**No difference in reliability is shown for Sonnet 5.6. Kast cost less again.**

| Registered measure | Result |
| --- | --- |
| Primary: cases with fewer lists to check, Kast against source | 5 against 0, p = 0.0625: not shown |
| Secondary: cases with fewer misleading lists | 3 against 0, p = 0.25 |
| Secondary: cases where Kast cost less | 23 of 24, p = 0.000003 |
| Secondary: correlation of text lines and cost ratio, 18 cases | -0.51, p = 0.028 |

| Lists | Source | Kast |
| --- | ---: | ---: |
| Exact, and called complete | 167 of 172 | 172 of 172 |
| Exact, but not called complete | 1 | 0 |
| Unreadable | 1 | 0 |
| Wrong, but called complete | 3 | 0 |

The 24 source sessions cost $5.59 and the 24 Kast sessions cost $3.42. The cost ratio was 0.67 for rare names, 0.52 for medium,
0.56 for common names and 0.76 for whole files.

**The five cases are weaker evidence than their number suggests.** This check was not registered.

- Four of them have the same cause: a function `assertArchitecture` of `KoArchitectureAssertion`. Its callers use
  `KoArchitectureCreator`, an object that implements the interface by delegation. The key counts those calls for the interface
  function. The new rule about overrides can also be read to exclude them. Two source lists did so and gave no call, one was
  exact but not proven, and one had a second line for its label.
- The other one is a clear error. In `rare-2`, Sonnet gave the calls of one overload to the other and called the list complete.

Without those four functions, only one case differs. Thus, Sonnet leaves almost no room on this measure, and more
sessions on these cases cannot support a claim about reliability. Use name frequency to claim cost for a capable agent.
