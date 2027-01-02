---
type: Engineering Guide
title: "First answer"
description: "Read before you change, run or record the measurement of the time from a fresh checkout to the first complete answer."
resource: "repo://experiments/first-answer"
tags: [kast, performance, evidence]
timestamp: "2027-01-01T05:00:00Z"
source_revision: ad511ba3cbd0e9dffc9d50ae1677be1c90cbe0fe
code_sources:
  - path: experiments/first-answer/first_answer.py
  - path: experiments/first-answer/trial.py
  - path: experiments/first-answer/design.json
  - path: experiments/first-answer/answer.py
x-slopsentral-claims: |
  claim first-answer-full-only "Only a full result of each planned trial becomes a record."
    in experiments/first-answer/AGENTS.md#replace-the-record
    pins symbol experiments/first-answer/first_answer.py::observations
---

# First answer

This harness measures the time from a fresh checkout to the first correct, complete Kast answer, on Kast and on KotlinPoet.
Its record is `evidence/first-answer`. [Experiments](../AGENTS.md) has the rules for each record.

```shell
gh workflow run first-answer.yml               # every Linux trial of design.json, on GitHub runners
gh workflow run first-answer.yml -f trials=1   # one trial of each row, which proves only the harness
python3 experiments/first-answer/first_answer.py --help
```

## The clock

The clock starts before the first phase of the arm in [design.json](design.json), such as the installation of Kast. It stops when the first `kast uses` ends.
The checkout, the JDK, the second question, the controls and the build checks are outside it.

A trial needs a machine or a `HOME` without Kast, a Gradle home or an index. It stops with `STORE_NOT_EMPTY` or `SETTINGS_NOT_NEUTRAL` before the clock starts.

## What a valid trial proves

- **The answer is right.** Each row equals a key that kotlinc and javac made. `knownGaps` in `subject.json` names the rows that a reported defect omits; remove an entry when the defect is corrected.
- **The list is whole.** Exit code 0 and `COMPLETE` do not prove that each row arrived, so the harness reads every page again after the clock stops.
- **The source is current.** The `edit` revision removes one use and adds another. The count stays equal, so a stale answer fails.
- **The libraries are there.** KotlinPoet has a second question about `joinToString`. A restore that loses the library files of common code fails only that question.
- **The start was the planned one.** `WRONG_START` means that a restore fell back to a cold start.

`controls` requires the right refusal for a truncated, a narrow, a stale and a partial answer. Verdicts are in [answer.py](answer.py).

## Replace the record

Only a full result of each planned trial becomes a record.

1. Commit `design.json` before the run. It holds the arms, the number of trials, the comparison and the limit of p.
2. When one trial fails, do not replace that trial. Run all trials of that project again, and state it in `limits`.
3. Download the trials of the run, then write the rows and accept them:

   ```shell
   python3 experiments/first-answer/first_answer.py report --keys success --platforms linux-x64 \
     --out report.md --observations ROWS.tsv TRIALS/*
   mise run evidence accept first-answer --observations ROWS.tsv --date DATE --kast VERSION \
     --commit SHA --harness SHA --plan SHA
   ```

Hosted runners with one label have several processors, so the test compares only trials with the same processor and cloud.
[power.py](power.py) gives the number of trials that a design needs. Measure a Mac apart from Linux: a record of one says nothing about the other.
