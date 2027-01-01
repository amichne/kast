# First answer

This harness measures the time from a fresh checkout to the first correct, complete Kast answer.
It asks one question on [Kast](https://github.com/amichne/kast) and one on [KotlinPoet](https://github.com/square/kotlinpoet), each at a pinned commit, on Linux x86-64 and on a Mac with an ARM64 processor.
A trial has a time only when its answer equals a key that the Kotlin compiler made. [`subjects/`](subjects/) holds the questions and the keys.

```shell
gh workflow run first-answer.yml                      # every Linux trial of design.json, on GitHub runners
gh workflow run first-answer.yml -f trials=1          # one trial of each row
python3 experiments/first-answer/first_answer.py --help
```

A trial needs a machine or a `HOME` without Kast, a Gradle home or a workspace store. It stops with `STORE_NOT_EMPTY` before the clock starts if one exists, and with `SETTINGS_NOT_NEUTRAL` if `GRADLE_USER_HOME` or a `KAST_` variable is set, because these can point to another store.

## The clock

| Part | In the time |
| --- | --- |
| Runner allocation, the checkout, the check of the empty stores | No |
| The programs that the build of the subject needs on `PATH`: a JDK, and `uv` for Kast | No |
| The phases of the arm in [`design.json`](design.json), such as the installation of Kast. On a Mac, Homebrew installs the command first | Yes |
| The first `kast uses`, which waits for the Gradle import and the index | Yes |
| The audit query, the controls, the build checks, the logs | No |

The clock stops when the first `kast uses` ends. Another verdict than `MATCHED` makes the trial a failure without a time, and the harness never tries again.
Outside the clock, it repeats a question only when Kast says that it is indexing, and the record has the number of such refusals.

The phases of the arm and `answer` follow each other, so their times add up. The report has the sum of the phases as `Before the question`. The Gradle import and the indexing come from the Host log. They are inside `answer` and can overlap.
Memory, disk and network values are for the whole machine. On a Mac the manifest says `NOT_MEASURED`.

## Verdicts

An exit code of 0, `COMPLETE` and `exhaustive: true` do not prove that every row arrived: `kast query` puts them on each page.
After the clock stops, the harness asks the same question with `kast query`, follows every page of rows and of supporting evidence, and checks these facts in this order.

| Verdict | Meaning |
| --- | --- |
| `REJECTED` | Kast refused the question, or the saved result was gone |
| `UNREADABLE` | A reply has a shape that the harness does not know |
| `PARTIAL` | Kast says that rows can be absent |
| `TRUNCATED` | Kast has more rows or more supporting evidence than the replies hold |
| `WRONG_SCOPE` | The search did not cover all production and test sources, or it had another target |
| `WRONG_ROOT` | Another checkout gave the answer |
| `MOVED_DURING_READ` | The sources or the content of the Host changed between two pages |
| `STALE` | The rows are the correct rows of the other revision |
| `KNOWN_USE_MISSING` | The reviewed use outside the file of the target is absent |
| `MISMATCH` | The rows differ from the key; the manifest lists each difference |
| `MATCHED` | Each row equals the key, in file, line, column and category |

The answer about the target can match while a restore has lost a library, because the target is a class of the subject. So KotlinPoet has a second question after the clock stops:
each call of `kotlin.collections.joinToString`, in the common and the JVM source sets. Common code reads the Kotlin library from files that Gradle writes into the checkout.
When these files are absent, the answer about `ClassName` stays complete with all of its rows, and only the second question fails. Its verdicts are the same, and the detail names the function.

`controls` asks a live Host for a truncated, a narrow, a stale and a partial answer, and requires the right verdict for each. For KotlinPoet it also damages the libraries of common code. Kast writes absent ones again, so their absence would prove nothing. `builds` compiles the subject.
For Kast it then asks the Control that this build made, through the `kast uses` script of the same checkout, and requires `MATCHED`.
The tests do the same on recorded replies, and also remove one row consistently from both questions.

## The two revisions

`base` is the pinned commit. `edit` adds `source-only.patch`, which removes one use and adds another.
**The number of rows stays the same**, so a comparison of counts would accept the stale answer.

## The answer keys

[`oracle.py`](oracle.py) makes a key without Kast. It marks the target class with `@Deprecated` and compiles. kotlinc and javac then report each use, with its line.
Import lines and documentation links come from the source text. The compiler cannot report a few rows; `reviewed` in `subject.json` gives each one with its reason.
The calls of the library function come from the compiled classes, where `javap` gives the line of each call. The sources must have the name at the same lines and at no other.
The workflow compiles both subjects again and fails when a key differs.

`knownGaps` lists the rows that Kast omits because of a reported defect. An answer can have such a row or not. Remove the entry when the defect is corrected.

## Records of a trial

| File | Content |
| --- | --- |
| `manifest.json` | Commits, builds, the harness, the JDK of the Host and of the shell, wrapper, machine, paths, empty stores, commands, clock, stages, resources and outcome |
| `answer.json` | The rows with their counts, scope and verdict, without tokens that differ between equal answers |
| `controls.json` | The required and the real verdict of each control |
| `evidence.json` | The unchanged replies; `first_answer.py judge` judges them again |
| `builds.json` | The build checks and the answer of the Control that the build made |
| `commands/`, `host-log/` | Output of each command, and the Host log |

## The report

`report` gives each time, the median and the range. It is a full result only when each planned trial is `MATCHED` and none of these problems exists:

- The trials differ in design, harness or Kast build, or those of one platform in runner image, `kast` command, number of cores or by more than 5% in memory, or those of one subject and revision in sources or key. The report then gives each time and no median.
- A trial is absent, or it comes from a second attempt of the run.
- The Host did not start from the index that the arm names in `startsFrom`. The verdict is `WRONG_START`, so a restore that fell back to a cold start has no time.
- A control, a build check or the check of the keys failed or has no result.

For each trial, the report also shows the processor, the kernel, the memory, the receipt of the restore, and whether a command or a log shows that a server slowed a download with HTTP 429.
A pull request that changes the harness runs one trial of each row on Linux. Its report says that it is not the measurement.

[`records/`](records/README.md) keeps the measurements that an issue or a decision uses.

## Compare arms

`comparison` in [`design.json`](design.json) names the claim: the arm `candidate` is faster than the arm `control`. A change of the claim or its numbers is committed before the first trial that it judges.
Each platform and each subject has its own result. The report tests the claim two times. The first control is the whole time of the control arm. The second is the time of the same trials after the installation of Kast, which is a start with only the tools installed. The candidate keeps its whole time, with the installation.

The result is `FASTER` only when all of these are true. Everything else is `NOT_SHOWN`, which is not evidence that there is no gain.

- The median of the candidate is lower for each revision.
- For each revision, the candidate is lower in more than half of the pairs of trials that ran on machines of one kind. A median alone can be lower because more trials of one arm ran on a fast processor.
- Chance alone gives an order like this one too rarely to explain it. `rank_test.py` compares the trials of one revision only on machines of one kind, which is a processor of one cloud, and gives the exact probability `p`. Nobody can select the processor of a hosted runner, and two of them can differ by 40 %.
- Each planned trial is valid, both arms have exactly the number of trials of the design, and no command or log of these trials shows HTTP 429. Kast tries its own downloads again without a message, so such a delay stays in the time.

The report prints the limit of `p`. All claims together may be wrong by chance in one of `oneFalseClaimIn` measurements, and each platform and subject has an equal part of it. So the limit is 1 of 160, also when a run selects only one platform or subject.

The number of trials comes from `power.py`, which simulates this rule with the variation of the [measured trials](records/README.md): about 6 % inside one processor type on Linux and 19 % on a Mac. With 8 trials for each revision and arm, the test finds each of these effects in about 97 of 100 measurements:

- on Linux, a restored start that takes 20 % less time than one with the tools installed
- on a Mac, one that takes 30 % less time

A smaller effect can stay hidden. With 6 trials, the test would find the Linux effect in about 75 of 100 measurements, because the trials divide over several processors.

- Do not replace a trial that is not valid. Run all trials of all arms again, and keep the first run.
- Do not add trials to a result that is `NOT_SHOWN`. A run with more trials than the design gives no `FASTER`.
- The report gives the times of another arm, and makes no claim about it.

The records of 2026-12-31 used an earlier rule, which their reports state: each time of an arm had to be below each time of the control.

## Add an arm

An arm is one entry in `design.json`: `phases` has, for each platform, the commands that run in the checkout and the subjects that each is for, with `{repository}` for this repository and `{build}` for the Kast commit.
An arm has no trials on a platform that `phases` does not name, and the control arm must have trials on each platform of another arm.
`startsFrom` is the result that Kast must record for the index of the workspace, such as `SNAPSHOT_SEEDED` for a restored one.

If a phase restores a baseline, it names it as `{baseline}`. `baselines` then has, for that platform, `kastBuild`, the build that made them, and for each subject that the arm runs a pinned reference and the name of its file in `policies/`.
The trial commits that file as `kast-baseline.json` before the clock starts. It must have the bytes that the producer had, because Kast uses a Gradle model only in a checkout with the same files. The policy can also set the heap of the Host. Give the control arm the same heap, or the heap is a second difference.
Kast uses a restored index only with the same build. So the arm has trials only in a run of that build, together with the control arm. The report of another run names the arm that it left out.
The report shows what the Host decided about the Gradle model. `CURRENT` starts no import. A trial in which the Host refuses the model still counts, because a user would wait for that import too.
The harness does not read a baseline. `baseline` in the manifest keeps the receipt, with the decision for each component, and the record of the snapshot that the workspace started from.
A change of `design.json` changes its digest, so new trials cannot join old ones.

`without_index.py` made the Gradle-files-only baselines of [`2026-12-31-linux-arms`](records/2026-12-31-linux-arms/report.md), because Kast has no option to restore some components. An arm that uses one starts from `NO_ELIGIBLE_DONOR`. Its difference from the full baseline is the value of the index.

A platform is one kind of hosted runner. `home` is the `HOME` of its trials, or `RUNNER` for the one of the machine. A Mac baseline is bound to the path of its home, so each arm on a Mac uses the same fixed path.
The workflow runs the Mac rows only when a request selects `macos-arm64`, or `every` while the repository variable `KAST_MACOS_CHECKS` is `true`. The arms are compared inside one platform and one subject, so each of them can have its own run. A report names each platform and subject that its run did not include.

## Limits

- The recorded controls come from Kast 0.0.6470. Their workspace path is replaced with `/workspace`.
- KotlinPoet generates Kotlin source only inside its KSP tests. The build check runs those tests; the timed question excludes generated sources, as `kast uses` does by default.
- The restored cloud session of [#2077](https://github.com/amichne/kast/pull/2077) is another flow. `cloud-session.yml` measures it, and this harness does not repeat it.
- An empty store is not a cold machine. The harness does not clear the page cache of the system, and does not look for a Gradle daemon or a Host that runs with another `HOME`.
- Kast has no second question, because each of its source sets is for the JVM.
- One timed question for each repository does not measure other queries.
