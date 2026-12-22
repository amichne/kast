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

The run has not started.
