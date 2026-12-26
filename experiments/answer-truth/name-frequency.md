# Name frequency and stated confidence

## Pre-registration

Written on 21 December 2026 UTC, before any counted session. The sections up to [the results](#results) do not change after
the first counted session starts.

### Questions

1. **Cost.** The [first run of the wide change sets](corpus.md#wide-change-sets) suggested that Kast saves more when more
   lines contain the names of the functions. That pattern was seen after the run, on six cases of different sizes. Does it
   occur on new cases of equal size?
2. **Confidence.** How often does an agent give a wrong list and call it complete? Earlier prompts allowed no such statement.

### Cases

[`name_frequency.py`](name_frequency.py) makes 24 cases for http4k `3200e87303028fd098792f49eca11711aa678037`. The expected
lines come from [the frozen compiler oracle](cases/compiler-http4k-core.json), never from Kast.

- **18 frequency cases,** six in each band. Each has five functions with different names. No function is in a wide change set.
- **6 wide change sets,** in the same prompt form. Only the confidence measure and the total cost use them.

| Band | Lines that contain a name, for each function | Calls in a case | Lines that contain a name, in a case |
| --- | --- | --- | --- |
| Rare | 1 to 19 | 20 to 30 | 35 to 43 |
| Medium | 20 to 99 | 23 to 35 | 191 to 317 |
| Common | 100 or more | 30 to 35 | 1,039 to 1,942 |

The frequency cases are smaller than the solved size in [the admission rules](corpus.md#admit-a-task). They
can support a claim about cost and confidence. They cannot support a claim that Kast finds more calls.

### Sessions

- Haiku 5.5 runs each case three times in each arm: 144 sessions. Sonnet 5.6 runs each case once in each arm: 48 sessions.
  Both use low effort in Claude Code print mode, with the `Bash`, `Read`, `Grep` and `Glob` tools.
- The source arm cannot reach Kast. The Kast arm has Kast 0.0.5729 and the shipped skill text. Its use is optional, and the
  skill text counts in the cost.
- No session can reach this repository, the expected lines or another session.
- A session that ends without a result because of the harness runs again. In a session that uses its 25 minutes, each
  list counts as unreadable. Its case leaves the cost measures if no other session gives a cost.
- If a session replies more than once, the first reply is graded and the total cost counts.
- Six smoke sessions on `common-3` checked the runner and the price. They do not count. `common-3` runs again.

### Analysis

`python name_frequency.py report --ledger LEDGER.tsv` prints each measure. Each model is analyzed separately.
Costs are the list prices that Claude Code reports. A cost ratio is the mean Kast cost divided by the mean source cost of a case.

- **Primary 1, cost pattern.** The rank correlation between the lines that contain a name and the cost ratio, over the 18
  frequency cases, with a two-sided permutation test. The pattern holds if the correlation is negative and p < 0.025.
- **Primary 2, misleading lists.** A misleading list is wrong but called `complete`. For each of the 24 cases, compare the mean
  number in each arm with an exact two-sided sign test. Kast is better if it has fewer and p < 0.025.
- **Secondary.** The cost over all cases, the cost ratio for each band, and the number of lists of each kind.

If agents make few errors, primary 2 cannot reach its limit. Then the result is that the suite has no room to show a
difference in confidence, and not that the arms are equal.

## Results

The run on Kast 0.0.5933 ended on 25 December 2026 UTC. The 1.0.0 candidate, Kast 0.0.5999, gives the same uses in `core/core` for
each function of these cases. The run uses the registered cases, prompt, models and
effort. Each session had its own temporary directory. All 192 sessions gave a result. [`name-frequency.tsv`](name-frequency.tsv)
records each session. One Sonnet source session (`wide-lensSpec`) ran again, because its commands contained the word `kast`.

**With Kast, Sonnet 5.6 made each of its 165 caller lists exact, at 41% of the cost of source search. Haiku 5.5 made 450 of 495
lists exact and called them complete, against 285 with source search, at 90% of the cost.**

| Registered measure | Haiku 5.5 | Sonnet 5.6 |
| --- | --- | --- |
| Primary 1: correlation of text lines and cost ratio, 18 cases | -0.14, p = 0.59: not shown | -0.67, p = 0.004: holds |
| Primary 2: cases with fewer misleading lists, Kast against source | 8 against 0, p = 0.008: holds | 5 against 0, p = 0.063: not shown |
| Secondary: cases where Kast cost less | 14 of 24, p = 0.54 | 23 of 24, p = 3.0e-6 |

### Cost

The mean cost of one session at list price. The ratio is the geometric mean over the cases.

| Cases | Haiku source | Haiku Kast | Ratio | Sonnet source | Sonnet Kast | Ratio |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Rare names | $0.0067 | $0.0064 | 0.94 | $0.081 | $0.064 | 0.78 |
| Medium | $0.0157 | $0.0092 | 0.58 | $0.154 | $0.086 | 0.55 |
| Common names | $0.0124 | $0.0099 | 0.91 | $0.315 | $0.058 | 0.19 |
| Wide change sets | $0.0135 | $0.0181 | 1.21 | $0.278 | $0.131 | 0.51 |
| **All sessions, total** | **$0.87** | **$0.79** | | **$4.97** | **$2.04** | |

- From rare to common names, the Sonnet source cost increased 3.9 times. The Kast cost did not increase.
- Haiku frequently used text search to check a complete Kast answer, and that adds cost. In 12 of its 72 Kast sessions it did
  not use Kast at all. Each Sonnet session in the Kast arm used Kast.

### Confidence

| Lists | Haiku source | Haiku Kast | Sonnet source | Sonnet Kast |
| --- | ---: | ---: | ---: | ---: |
| Exact, and called complete | 285 of 495 | 450 of 495 | 158 of 165 | 165 of 165 |
| Exact, but not called complete | 113 | 0 | 0 | 0 |
| Wrong or unreadable, and not called complete | 85 | 44 | 0 | 0 |
| Wrong, but called complete | 12 | 1 | 7 | 0 |

- A person must check 42% of the Haiku lists with source search, and 9% with Kast.
- All 44 Haiku lists in the third row of the Kast arm are unreadable: their format is wrong. In the source arm, 28 are unreadable.

### Limits

- All cases come from one http4k module, which was also used to develop Kast.
- Sonnet has one session for each case and arm. Both models ran at low effort in one harness.
- The six wide change sets were used before, with a different prompt.
- The questions ask only for callers. They do not show the cost of a complete repair.
