# Records of first answers

GitHub removes the artifacts of a run after 90 days. This directory keeps the measurements that an issue or a decision uses.

| Record | What it measures | Kast build | Harness | Run |
| --- | --- | --- | --- | --- |
| [`2026-12-31-linux-cold`](2026-12-31-linux-cold/report.md) | Six cold trials of each project and revision, on Linux | `d1b2a260` | `196ec5dd` | [52998563832](https://github.com/amichne/kast/actions/runs/52998563832) |
| [`2026-12-31-linux-arms`](2026-12-31-linux-arms/report.md) | Six trials each of a cold start, the Gradle files only, and the full baseline, on Linux | `b9a7ec60` | `44bccbb4` | [53032890093](https://github.com/amichne/kast/actions/runs/53032890093) |
| [`2026-12-31-mac-kotlinpoet`](2026-12-31-mac-kotlinpoet/report.md) | Six trials each of a cold start and the full baseline for KotlinPoet, on a Mac | `b9a7ec60` | `3013c5bd` | [53035864875](https://github.com/amichne/kast/actions/runs/53035864875) |

There is no record for Kast on a Mac. [Run 53036896853](https://github.com/amichne/kast/actions/runs/53036896853) was stopped before one of its 24 trials ended, because the baseline was not verified.

Each record has these files:

- `report.md` is the unchanged report of the run.
- `stages.md`, in `2026-12-31-linux-arms`, divides the time of a restored start into its stages.
- `trials/` has the unchanged `manifest.json` of each trial, and the results of the controls and the builds where they ran.
- `host-logs/` has the Host log of the first trial of each project on `base`, for the arms that the record adds, compressed with `gzip`.

The run also has the replies of Kast to each question. They are too large to keep here. The answer of each `MATCHED` trial equals the key in [`subjects/`](../subjects/).

The clock and its commands are the same in later harnesses. The library question of KotlinPoet and its control came after `2026-12-31-linux-cold`, and both run after the clock stops, so its times stay comparable. A comparison still uses only the cold trials of its own run, because the Kast build must be the same.

A record belongs to the harness that made it, because a later harness can require other fields. To make a report again, use that commit:

```shell
git worktree add ../first-answer-record 196ec5dd2bb156ef0ffc13117968e3d537bb5897
python3 ../first-answer-record/experiments/first-answer/first_answer.py report --keys success --out report.md \
  experiments/first-answer/records/2026-12-31-linux-cold/trials/*
```
