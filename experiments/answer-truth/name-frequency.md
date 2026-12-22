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

The run ended on 22 December 2026 UTC. All 192 sessions gave a result, and none ran again. [`name-frequency.tsv`](name-frequency.tsv)
records each session. Each session in the Kast arm used Kast.

**Kast cost less on all 24 cases for both models. For Sonnet 5.6, the saving increased with the number of lines that contain
a name, as registered. For Haiku 5.5, that pattern was not significant.** Neither model reached the limit for misleading lists.

| Registered measure | Haiku 5.5 | Sonnet 5.6 |
| --- | --- | --- |
| Primary 1: correlation of text lines and cost ratio, 18 cases | -0.37, p = 0.13: not shown | -0.76, p = 0.0007: holds |
| Primary 2: cases with fewer misleading lists, Kast against source | 5 against 0, p = 0.063: not shown | 1 against 0, p = 1.0: not shown |
| Secondary: cases where Kast cost less | 24 of 24, p = 1.2e-7 | 24 of 24, p = 1.2e-7 |

### Cost

The mean cost of one session at list price. The ratio is the geometric mean over the cases.

| Cases | Haiku source | Haiku Kast | Ratio | Sonnet source | Sonnet Kast | Ratio |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Rare names | $0.0075 | $0.0036 | 0.48 | $0.078 | $0.063 | 0.82 |
| Medium | $0.0152 | $0.0039 | 0.24 | $0.136 | $0.086 | 0.64 |
| Common names | $0.0193 | $0.0047 | 0.27 | $0.294 | $0.073 | 0.24 |
| Wide change sets | $0.0174 | $0.0085 | 0.52 | $0.263 | $0.132 | 0.53 |

From rare to common names, the Sonnet source cost increased 3.8 times. The Kast cost stayed between $0.063 and $0.086.
For Haiku, the saving is already large at medium frequency and does not increase after that.

### Confidence

| Lists | Haiku source | Haiku Kast | Sonnet source | Sonnet Kast |
| --- | ---: | ---: | ---: | ---: |
| Exact, and called complete | 365 of 495 | 475 of 495 | 162 of 165 | 165 of 165 |
| Exact, but not called complete | 47 | 0 | 0 | 0 |
| Wrong or unreadable, and not called complete | 73 | 19 | 2 | 0 |
| Wrong, but called complete | 10 | 1 | 1 | 0 |

- With source search, Haiku usually gave a warning when it was wrong. Thus, the difference is not mainly misleading
  lists. It is the number of lists that a person must check: 24% with source search and 4% with Kast.
- Sonnet has almost no room to improve on this measure.
- The one misleading Kast list added three callable references, which the question excludes.

### Checks after the run

These checks were not registered. They do not replace the registered results.

- **Format.** 34 Haiku lists and 2 Sonnet lists were unreadable, frequently because the function name was
  between the label and the claim. If those lists are read, Haiku has 369 trusted lists with source search and 491 with Kast.
  Both primary 2 results stay the same.
- **Compiler builds.** In three source sessions (`common-1`, `wide-http` and `wide-lensSpec`), Sonnet ran Gradle to make its
  own compiler check. A Java process was also stopped for lack of memory at that time. Without those cases, the pattern holds
  for Sonnet (-0.73, p = 0.0012), and Kast costs less on 21 of 21.
- **Prompt cache.** Without the tokens that the cache served, Kast used fewer tokens on 24 of 24 cases for both models.
- **Shared `/tmp`.** The sessions shared this directory, so the rule that no session can reach another was not enforced there.
  Five sessions wrote files in it. The traces show no command that reads a file from a different session.
- **Second reply.** One Haiku session with Kast (`common-2`) replied twice. The first reply was graded and all of its cost counts.

### Limits

- All cases come from one http4k module, which was also used to develop Kast.
- Sonnet has one session for each case and arm. Both models ran at low effort in one harness.
- The six wide change sets were used before, with a different prompt.
- The questions ask only for callers. They do not show the cost of a complete repair.
