---
type: Engineering Guide
title: "Host work"
description: "Read before you make or check a performance claim about the Kast Host."
resource: "repo://experiments/host-work"
tags: [kast, performance]
timestamp: "2026-12-31T23:50:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: experiments/host-work/host_work.py
  - path: experiments/host-work/records.py
  - path: experiments/host-work/scale.json
  - path: experiments/host-work/rulers.json
---

# Host work

This tool counts the work that a Host does for one fixed command, so two machines get the same number.

```shell
mise run host-work measure               # build the Host of this checkout and compare it with the kept record
mise run host-work measure --installed   # the same for the installed Kast
mise run host-work keep build/host-work/RULER/RECORD.json   # replace the kept record of the ruler
```

## Terms

- A **ruler** is a commit, an edit on top of it, and a command. Never edit one; add a new `id` in [rulers.json](rulers.json).
- A **step** is the unit of work. [scale.json](scale.json) gives each native operation a price in steps. The Host writes the counts in its [read receipts](../../guidance/host-reads.md#read-the-evidence).
- The **rate** is the clock time for one step. It describes the machine and its load.

## Read the result

| Output | Meaning |
| --- | --- |
| `LESS WORK` or `MORE WORK` | The steps differ by more than 1%. The lines below name the operations. |
| `SAME WORK` | A clock difference comes from the machine or from work that no count sees. |
| `ANSWER DIFFERS` | The builds gave different answers. Explain that first: a lost fact also removes work. |
| `CLOCK DISAGREES` | The clock moved by more than 25% and the steps did not follow. |

A price is an average and a count is exact, so the changed operations are stronger evidence than the total. One measurement is enough.

## Check a performance change

1. Rebase, then run `mise run fast`, `mise run closed-flow` and the focused tests of the module.
2. Commit, then run `mise run host-work measure`. The steps must fall and the answer must stay the same.
3. Keep the new record and commit it. `keep` refuses uncommitted code.

- `CONTRACT_MISMATCH` means that the installed CLI cannot use the Host of this checkout. Use `kast upgrade --commit SHA` with your base commit.
- On 16 GB of memory, run native fixtures with `--max-workers=2`. More workers fail for lack of memory.
- When you change a price, increase `version` in the scale. A faster operation keeps its price, and shows as a lower rate.
