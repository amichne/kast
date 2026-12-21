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
