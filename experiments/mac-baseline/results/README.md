# Results

Each directory with a number holds the evidence files of the workflow run with that number.

## Run 53041800903, 2026-12-31: the published baselines

[The run](https://github.com/amichne/kast/actions/runs/53041800903) restored the baselines that the reusable workflow published, with `kast workspace prepare --baseline required`. Producer and consumer used the published Kast build 0.0.6554 of b9a7ec60b93a374a3bd99e8e0777cb683ebde31f. Each of the four jobs had a new hosted `macos-15` runner with 3 processors and 7 GB of memory, and all checks of all jobs passed.

| One trial each | Kast, `cold` | Kast, `restored` | KotlinPoet, `cold` | KotlinPoet, `restored` |
| --- | --- | --- | --- | --- |
| First answer | 863.9 s | 343.8 s | 186.7 s | 104.3 s |
| Installation of Kast | 31.2 s | 31.1 s | 30.5 s | 27.7 s |
| Restore and preparation | 778.0 s | 284.6 s | 133.9 s | 59.3 s |
| Query | 54.2 s | 27.6 s | 22.0 s | 17.1 s |
| Library / JDK files queued in the checkout | 560,768 / 26,311 | 0 / 0 | 82,044 / 26,311 | 0 / 0 |
| Library / JDK files queued in the sibling | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 |
| Baseline to download | | 2.4 GB | | 0.6 GB |
| Disk that the job used | 9.8 GB | 10.9 GB | 4.1 GB | 6.6 GB |
| Peak memory | 4.0 GiB | 3.7 GiB | 3.5 GiB | 3.5 GiB |

- Both restored answers are equal to the cold ones, also after an edit, after a stop with the artifact hosts blocked, and in a sibling worktree.
- The import of KotlinPoet writes 263 library files into each checkout, and the Host indexes them. No baseline can hold them, so they count apart.
- The restored jobs also installed Kast in a second home, which refused the baseline. Their disk use contains it.
- One trial shows no reliable gain. The runners differ, and the download of the baseline is part of the restored time.

This run started no Gradle build of the project after the restore. The workflow does that without a network when it verifies a baseline. That verification passed for KotlinPoet on a hosted Mac. For Kast it has no result, because GitHub lost the runner of each attempt.

## Earlier runs

All runs below precede the baseline commands of Kast. They restored files that the experiment packed itself, and the five arms were:

| Arm | What the Mac restored |
| --- | --- |
| `cold` | Nothing |
| `index` | The Gradle distribution, modules, transforms and generated JARs, and the portable index |
| `model` | As `index`, with the private Gradle model |
| `project` | As `model`, with the other outputs of Gradle |
| `linux-gradle` | As `index`, with a Gradle home that a Linux runner produced |

The harness of [644580f5](https://github.com/amichne/kast/tree/644580f5a9ef9a5f6926daead8a2cb14219e7638/experiments/mac-baseline) reads these files.

## A developer's Mac, 2026-12-31

`developer-mac-2026-12-31` holds two KotlinPoet trials on a MacBook Pro: Apple M1 Max, 10 processors, 32 GB, macOS 26.5.2. Its account is not the account of the hosted Mac that produced the baseline in [run 53001798907](https://github.com/amichne/kast/actions/runs/53001798907). Producer and consumer used the published Kast build 0.0.6487. The developer's own Kast 0.0.6083 stayed installed, and its folders did not change.

Both first answers are complete and equal to the cold answer of run 52986629870. The answers after an edit, after a stop and in a sibling worktree pass too.

| Seconds | `index` | `model` |
| --- | --- | --- |
| Before the installation, mostly the download of the baseline | 38.3 | 34.8 |
| Installation of Kast | 46.7 | 47.2 |
| Restore of the index and the Gradle files | 4.2 | 4.3 |
| Preparation | 32.8 | 8.4 |
| Query | 9.0 | 6.5 |
| First answer | 131.2 | 101.3 |
| Library and JDK files queued again | 263 and 0 | 0 and 0 |

These are single observations, and no trial on this Mac started from nothing, so they show no gain. Only `index` imports the Gradle build and restores a complete KotlinPoet workspace. The import writes the 263 library files into the checkout. The `model` trial has the limit of [issue 2110](https://github.com/amichne/kast/issues/2110). The network was open, so no trial shows an offline restore. The recorded swap belongs to the whole computer.

## Run 53001798907, 2026-12-31

[The run](https://github.com/amichne/kast/actions/runs/53001798907) used the published Kast build 0.0.6487 of d1b2a2601dcadb6753424cae0ba7628f006e7005. Kast is pinned at ac5aadc142ed, the revision of the [first-answer harness](../../first-answer/README.md), so its times do not compare with run 52986629870. All jobs passed. Neither this run nor an earlier one asked the second question.

One trial for each row, on standard hosted `macos-15` runners. The clock and its content are those of run 52986629870.

| Subject | Arm | First answer | Before the installation | Preparation | Library / JDK files queued again |
| --- | --- | --- | --- | --- | --- |
| Kast | `cold` | 815.6 s | 0.2 s | 728.2 s | |
| Kast | `index` | 529.4 s | 205.7 s | 239.9 s | 0 / 0 |
| Kast | `model` | 298.4 s | 191.6 s | 42.0 s | 0 / 0 |
| Kast | `project` | 219.7 s | 104.2 s | 45.3 s | 0 / 53 |
| Kast | `linux-gradle` | 429.5 s | 60.7 s | 257.3 s | 0 / 0 |
| KotlinPoet | `cold` | 144.2 s | 0.1 s | 100.7 s | |
| KotlinPoet | `index` | 132.7 s | 9.9 s | 67.1 s | 263 / 0 |
| KotlinPoet | `model` | 75.4 s | 8.9 s | 18.0 s | 0 / 53 |
| KotlinPoet | `project` | 84.6 s | 9.5 s | 21.7 s | 0 / 53 |
| KotlinPoet | `linux-gradle` | 231.9 s | 100.3 s | 66.7 s | 263 / 0 |

What the run shows:

- Every answer is complete. The first answers and the answers after a stop and in a sibling worktree are equal to the cold answer of the subject.
- The time before the installation is mostly the download. For the same Kast baseline it was between 104 and 206 seconds, so one trial for each arm cannot show a gain.
- KotlinPoet's `index` arm, the only complete restore from one Mac, was 11.5 seconds faster than `cold`. The difference is smaller than the differences between runners.
- 5 of the 16 workspaces of the restored arms queued the 53 files of `jdkAnnotations.jar` again. [Pull request 2112](https://github.com/amichne/kast/pull/2112) gives the installed files one time. This build does not have it.
- A Gradle home from Linux costs a second indexing after the first stop: 247,039 library files for Kast and 82,307 for KotlinPoet. The answer after the stop then took 228.9 and 126.8 seconds, and at most 28.4 seconds in the other arms. The likely cause is the time of the files: in the two KotlinPoet archives, all 150 dependency archives have equal sizes and different times. An index and its Gradle files must come from the same producer.

## Run 52995153443, 2026-12-31

[The run](https://github.com/amichne/kast/actions/runs/52995153443) used the published Kast build 0.0.6487 of d1b2a2601dcadb6753424cae0ba7628f006e7005, the first one that gives its JDK copy fixed file times. The subjects are the same as in run 52986629870. A newer run stopped it after two consumer jobs.

| Kast, one trial each | JDK files queued before the fix | JDK files queued with the fix |
| --- | --- | --- |
| `model` | 26,258 | 53 |
| `project` | 26,258 | 53 |

The remaining 53 files belong to the runtime and not to the JDK copy. Both answers are complete and equal to the earlier ones. The times to the first answer, 253.1 and 296.9 seconds, contain more than 150 seconds before the installation, most of it the download of two baselines. They say nothing about the effect of the fix on the time.

## Run 52986629870, 2026-12-31

[The run](https://github.com/amichne/kast/actions/runs/52986629870) used the Kast build of a01b349599e95c07e9c862d3ace14433570b2052 on standard hosted `macos-15` runners with 3 processors and 7 GB of memory. The evidence files of this run do not name the build. Later runs record its commit and `kast --version`. Each row is **one trial on one runner**, so the times are observations and no comparison. Runners differ: the same refresh of all files took 1.9 seconds on one and 19.8 seconds on another.

The clock starts when the pinned checkout is complete. It stops at the first complete answer. It contains the download of the baseline, the installation of Kast, the restore, the preparation and the query. The restored jobs of both runs downloaded the Mac baseline and the Linux baseline together, so their download was larger than a user needs.

| Subject | Arm | Gradle files restored | First answer | Preparation | Uses |
| --- | --- | --- | --- | --- | --- |
| Kast | `cold` | No | 745.7 s | 672.3 s | 44 |
| Kast | `index` | Yes | 416.4 s | 262.5 s | 44 |
| Kast | `model` | Yes | 178.7 s | 66.1 s | 44 |
| Kast | `project` | Yes | 235.9 s | 41.1 s | 44 |
| Kast | `linux-gradle` | Yes, from Linux | 416.8 s | 246.4 s | 44 |
| KotlinPoet | `cold` | No | 208.7 s | 147.0 s | 548 |
| KotlinPoet | `index` | Yes | 149.9 s | 71.0 s | 548 |
| KotlinPoet | `model` | Yes | 121.4 s | 40.1 s | 548 |
| KotlinPoet | `project` | Yes | 152.2 s | 44.5 s | 548 |
| KotlinPoet | `linux-gradle` | Yes, from Linux | 181.6 s | 70.4 s | 548 |

What the run shows:

- Every first answer is complete and equal to the cold answer of its subject.
- Imports for another home, from Linux and with a damaged byte failed and wrote no seed.
- The artifact hosts were blocked before the restored workspaces were opened, so the contract's Gradle paths are sufficient for both subjects. The parts that only `project` restores are not necessary.
- A Gradle home from Linux gave correct first answers on a Mac at the same absolute path.

What failed or stays open:

- KotlinPoet's `model` and `project` workspaces are **not complete for common code**, although their answer to this question is. They lack five transformed libraries of `kotlin-stdlib` and `kotlin-test`, which the Gradle import writes into the checkout and no job restores. Kast refuses a question that needs them as partial. The sibling worktrees of all KotlinPoet jobs, `cold` included, have the same gap, so it does not come from the baseline. [Issue 2110](https://github.com/amichne/kast/issues/2110) has the cause. Until its correction, `index` and `linux-gradle` are the arms that restore a complete KotlinPoet workspace, because they run the import.
- In Kast's `linux-gradle` job, the first query after a stop ended with `DEADLINE_EXCEEDED`. [Issue 2101](https://github.com/amichne/kast/issues/2101) has the cause, which does not depend on the baseline. The job is red for this reason.
- The `model` and `project` jobs indexed 20,686 to 26,258 JDK files again. The build precedes [the fix](https://github.com/amichne/kast/pull/2098).
- The job "Compare with the cold answers" is green, although a check failed. Its step had no `pipefail`. The workflow now sets it.
