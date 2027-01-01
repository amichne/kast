# Records of first answers

GitHub removes the artifacts of a run after 30 days, the limit of this repository. This directory keeps the measurements that an issue or a decision uses.

| Record | What it measures | Kast build | Harness | Run |
| --- | --- | --- | --- | --- |
| [`2026-12-31-linux-cold`](2026-12-31-linux-cold/report.md) | Six cold trials of each project and revision, on Linux | `d1b2a260` | `196ec5dd` | [52998563832](https://github.com/amichne/kast/actions/runs/52998563832) |
| [`2026-12-31-linux-arms`](2026-12-31-linux-arms/report.md) | Six trials each of a cold start, the Gradle files only, and the full baseline, on Linux | `b9a7ec60` | `44bccbb4` | [53032890093](https://github.com/amichne/kast/actions/runs/53032890093) |
| [`2026-12-31-mac-kotlinpoet`](2026-12-31-mac-kotlinpoet/report.md) | Six trials each of a cold start and the full baseline for KotlinPoet, on a Mac | `b9a7ec60` | `3013c5bd` | [53035864875](https://github.com/amichne/kast/actions/runs/53035864875) |
| [`2027-01-01-linux-model`](2027-01-01-linux-model/report.md) | Eight trials each of a cold start, a baseline without the Gradle model, and a baseline with it, on Linux. [Its rows for Kast](2027-01-01-linux-model/report-kast.md) decide about Kast | `37433bb7` | `3ff571db` | [53071749272](https://github.com/amichne/kast/actions/runs/53071749272) |
| [`2027-01-01-linux-model-kotlinpoet`](2027-01-01-linux-model-kotlinpoet/report.md) | The KotlinPoet trials of the same design again, all 48. They decide about KotlinPoet | `37433bb7` | `3ff571db` | [53072554432](https://github.com/amichne/kast/actions/runs/53072554432) |

There is no record for Kast on a Mac. [Run 53036896853](https://github.com/amichne/kast/actions/runs/53036896853) was stopped before one of its 24 trials ended, because the baseline was not verified.

In `2027-01-01-linux-model`, one of the 96 trials has no answer: in `kotlinpoet-edit-cold-6`, Gradle could not download a plugin from its plugin repositories. The rule then says: do not replace the trial, run all trials of all arms again, and keep the first run. The rule gives each project its own result, but it does not say what a failure of one project does to the other. These two decisions came after the failure:

- All 48 KotlinPoet trials ran again in a second run, which decides about KotlinPoet. The first run cannot: with seven valid trials in one arm its result is `NOT_SHOWN`. Its KotlinPoet times point the same way.
- The Kast trials did not run again, and the 48 Kast trials of the first run decide about Kast. All of them are valid. The report of the first run covers both projects, so it says `NOT_SHOWN` for Kast too. `report-kast.md` is the report of the Kast trials alone.

The second run started at 01:57:57 UTC, and [the comment with both decisions](https://github.com/amichne/kast/issues/2083#issuecomment-8270629313) followed 28 seconds later. At that time 50 of the 96 trials had ended. The author had read only the failed trial, and no record can prove that.

To make `report-kast.md` again:

```shell
git fetch origin 3ff571db9db55c5fe12ec0e9ecff5bfdf754ba62
git worktree add ../first-answer-record 3ff571db9db55c5fe12ec0e9ecff5bfdf754ba62
python3 ../first-answer-record/experiments/first-answer/first_answer.py report --keys success \
  --platforms linux-x64 --subjects kast --out report-kast.md \
  experiments/first-answer/records/2027-01-01-linux-model/trials/kast-*
```

Each record has these files:

- `report.md` is the unchanged report of the run.
- `stages.md`, in `2026-12-31-linux-arms` and `2027-01-01-linux-model`, divides the time of a restored start into its stages.
- `trials/` has the unchanged `manifest.json` of each trial, and the results of the controls and the builds where they ran.
- `host-logs/` has the Host log of the first trial of each project on `base`, for the arms that the record adds, compressed with `gzip`. `2027-01-01-linux-model` has the logs for Kast and for its failed trial, and `2027-01-01-linux-model-kotlinpoet` has those for KotlinPoet.

The run also has the replies of Kast to each question. They are too large to keep here. The answer of each `MATCHED` trial equals the key in [`subjects/`](../subjects/), except for a row that the subject lists in `knownGaps`. KotlinPoet has one, a documentation link ([issue 2097](https://github.com/amichne/kast/issues/2097)), and it is absent in all arms.

The clock and its commands are the same in later harnesses. The library question of KotlinPoet and its control came after `2026-12-31-linux-cold`, and both run after the clock stops, so its times stay comparable. A comparison still uses only the cold trials of its own run, because the Kast build must be the same.

A record belongs to the harness that made it, because a later harness can require other fields. To make a report again, use that commit:

```shell
git worktree add ../first-answer-record 196ec5dd2bb156ef0ffc13117968e3d537bb5897
python3 ../first-answer-record/experiments/first-answer/first_answer.py report --keys success --out report.md \
  experiments/first-answer/records/2026-12-31-linux-cold/trials/*
```
