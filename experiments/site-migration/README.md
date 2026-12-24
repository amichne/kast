# Site-migration study

This study asks one question for [issue 1881](https://github.com/amichne/kast/issues/1881).
Does an agent leave fewer use sites unmigrated in a real multi-site Kotlin migration when Kast gives it the complete site list and it must account for each site?

The protocol is frozen at commit `25b1346f38ebf0da1d26cc7e12f68063ae98aad4` and the pilot has not run, so there is no result yet. The pilot runs in the Pi coding agent on the owner's machine.
[`RUNBOOK.md`](RUNBOOK.md) gives the commands. [`progress.md`](progress.md) is the log, newest entry first.

## Design

[`protocol.json`](protocol.json) holds each rule. In short:

- **Unit.** One real migration from public Git history, at the real parent commit, in the full repository.
  The instruction is: migrate every use of declaration X to Y, and keep the declaration of X unchanged.
  The kept declaration lets the compiler list, after the episode, each site that still binds to X.
- **Arms.** Arm `source` is the agent with the ordinary source tools of the harness.
  Arm `kast` is the same agent with Kast on its `PATH`, the `kast uses` command for X, the installed Kast skill text,
  and the instruction to write `site-account.json`: one row for each site, `changed` or `residue` with a reason.
- **Isolation.** The runner builds the `PATH`, the home and the environment of each episode. Arm `source` gets no `kast` and no Kast text.
  A Kast call in an arm `source` trace voids the episode.
  The runner is not a sandbox: the trace shows whether an agent read outside its checkout.
- **Oracle.** The Kotlin and Java compilers, never Kast. [`site_oracle.py`](site_oracle.py) marks X `@Deprecated`, compiles each module
  and reads the marked warnings. It reuses [`compiler_oracle.py`](../answer-truth/compiler_oracle.py).
- **Primary measure.** `still_bound`: the count of must-migrate sites that the compiler still binds to X after the episode's patch.
- **Secondary measures.** Wrong edits at migrated sites, tokens, and whether the account of arm `kast` equals the oracle site list.
  The compile result of the patched tree is recorded. It is not the result.
- **Test.** An exact two-sided sign test on the task pairs with a nonzero difference, alpha 0.05.
  With 10 pairs it needs 6 discordant pairs in one direction when no pair goes the other way.
- **Size.** 10 tasks, one episode for each arm, 20 episodes. One more task is the harness check: its 2 episodes are development evidence.
- **Harness and model.** Protocol parameters in `protocol.json`: Pi with `openai-codex/gpt-6.1-terra` at thinking level low.
  [`pilot.py`](pilot.py) drives the frozen study on Pi only. [`episode_runner.py`](episode_runner.py) takes the harness as an argument.
- **Freeze.** [`frozen.json`](frozen.json) holds the digest of each frozen file, and `pilot.py` stops when one differs.
  `protocol.json` states what may change after the harness check without a new freeze.

## Tasks

A task passes [`task_builder.py`](task_builder.py), which builds the real parent commit and the real change:

- 10 or more compiler sites in 3 or more files;
- 1 or more site of a kind that a text search for a call of the name can miss: the name is absent from the line
  (operator call, import alias, Java accessor), a callable reference, or a Java caller of the Kotlin declaration;
- 10 or more sites that the real change migrates;
- a Gradle Kotlin/JVM build that compiles offline after one online build, and a Kast workspace that is ready in 900 seconds;
- 2 tasks or fewer from one repository, and no repository that this repository's evaluations, fixtures or documents name.

No `kast uses` answer for a task declaration is read before the freeze, so the task list cannot depend on Kast's answers.

[`tasks.json`](tasks.json) holds each task: repository, commits, declaration, instruction, oracle site list, site kinds and must-migrate list.

| Task | Repository | Sites | Files | Name absent | Callable reference or Java |
| --- | --- | ---: | ---: | ---: | ---: |
| `activities-deallocate-now` | ministryofjustice/hmpps-activities-management-api | 13 | 6 | 0 | 2 |
| `approved-premises-decision` | ministryofjustice/hmpps-approved-premises-api | 38 | 12 | 12 | 0 |
| `approved-premises-summary` | ministryofjustice/hmpps-approved-premises-api | 15 | 3 | 2 | 0 |
| `hexagon-fields-get` | hexagontk/hexagon | 97 | 18 | 97 | 0 |
| `hexagon-map-get` | hexagontk/hexagon | 18 | 4 | 16 | 0 |
| `integration-api-risk` | ministryofjustice/hmpps-integration-api | 16 | 4 | 6 | 0 |
| `komapper-dialect-quote` | komapper/komapper | 31 | 12 | 0 | 24 |
| `kotlin-faker-config-create` | serpro69/kotlin-faker | 16 | 8 | 0 | 1 |
| `person-record-prison-alias` | ministryofjustice/hmpps-person-record | 42 | 11 | 1 | 0 |
| `tempest-ignore` | cashapp/tempest | 10 | 5 | 0 | 4 |

In each task the real change migrates each site, so the must-migrate count equals the site count.
Four tasks come from services of one organization, which use import aliases for classes with the same name.
`hexagon-fields-class` passed the rules and is not a pilot task: its repository already has 2 tasks with more sites of a listed kind.

The development task is `lincheck-actors-per-thread` (JetBrains/lincheck, 13 sites, 1 Java accessor). The first oracle found 9 of its sites,
so it became the harness check and episodes ran on it. It stays out of the pilot.

## Candidate screen

The screen read 383 public repositories with `git log` from clones over github.com.

- [`screen/history-screen.json`](screen/history-screen.json) lists each commit and repository that the history reading rejected, with its reason,
  and each commit that became a draft.
- [`screen/drafts`](screen/drafts) holds each draft, and [`screen/records`](screen/records) holds the builder's record for it:
  `ADMITTED`, `DEVELOPMENT_ONLY`, `REJECTED` with the reason, or `NOT_BUILT`.
  Of 25 drafts, 11 are admitted, 1 is the development task, 12 are rejected and 1 was not built.

The three most frequent rejection reasons are: no site of a listed kind, a build that needs a host that this machine refuses,
and fewer than 10 compiler sites.

## Keep the study current with Kast

The repositories are pinned, and Kast changes. [`kast_check.py`](kast_check.py) checks the installed Kast on the study's repositories.
It starts no agent, calls no model and needs no Pi. For each task it builds the base commit, lets Kast prepare a second checkout and asks one `kast uses`.

**The rule for the pilot tasks.** The protocol excludes repositories that were used to tune or test Kast.
Until the pilot has ended, Kast is thus never asked about the migrated declaration of a pilot task, and never compared with its site list:

| Check | Tasks until the pilot has ended | What it states |
| --- | --- | --- |
| `FULL` | The development task, and each draft in [`kast-check-drafts.json`](kast-check-drafts.json) whose repository has no pilot task | The sites of `kast uses` against the compiler's site list |
| `READINESS` | Each task of a repository with a pilot task | If the workspace becomes ready, and if Kast answers about an unrelated declaration. It prints no row of the answer |

The command derives the check from the commit. The pilot has ended when the commit holds `records/results.json`. All tasks then get `FULL`.
No option changes this. A readiness rejection of a pilot repository goes to the owner. It is not a reason to change Kast before the pilot.

**The control declaration.** `READINESS` asks about a declaration that this fixed rule selects.
Take the tracked Kotlin files under the `src` directory that holds the migrated declaration, in path order, without test directories.
Skip the declaration's own file and each file that holds its name as a word.
The control is the first class, interface or object that starts at column 1 of the first file that has one.
Kast proves for each relation query that each source root of the workspace is imported, so one answer covers the whole workspace.

**The unit.** A site is a distinct `path:line`, as in the oracle. Two uses on one line are one site.
Kast lists callable references apart from the other uses; the check joins the two lists.
Neither side lists imports. Kast counts documentation links and does not list them; the compiler reports none.

| Result | Meaning |
| --- | --- |
| `SAME_SITES`, `ANSWERED` | The best result of `FULL` and of `READINESS` |
| `EXTRA_SITES` | A complete answer with each compiler site and one that the compiler list does not hold |
| `NOT_COMPLETE`, `REJECTED` | Kast names the gap, or the reason and each source root that is not imported |
| `UNREADABLE_ANSWER`, `NOT_READY`, `NOT_PREPARED` | Kast gave no known answer, the workspace did not become ready, or the base did not build |
| `OMITS_SITES` | A complete answer that omits a compiler site. This is the worst result: a Kast defect |

[`kast-check-expectations.json`](kast-check-expectations.json) records the known result of each task and check. A worse result, or a new fact in the same result, fails the run.
A known problem stays in the table with its reason. A task without a record must give the best result.

**Known problem.** `hexagon-map-get` is `REJECTED` with Kast 0.0.5869 and with 0.0.5852, the build of the screen ([issue 1894](https://github.com/amichne/kast/issues/1894)).
Its workspace becomes ready, and Kast then rejects the query, because it finds no imported project for the module `hexagon.buildSrc`.
The screen measured only that the workspace became ready, so it did not show this.
The owner keeps the task in the pilot. Until the correction, arm `kast` gets no site list from Kast on this task.

```
python3 kast_check.py run --out RESULTS.json          # each task; add --task ID for one
python3 kast_check.py record RESULTS.json             # make these results the expectations
```

`run` needs `SITE_MIGRATION_STATE` and the `JAVA_HOME_` values of [`RUNBOOK.md`](RUNBOOK.md), and `git` and `kast` on `PATH`.
The workflow [`site-migration-kast.yml`](../../.github/workflows/site-migration-kast.yml) runs it on request with the newest published preview, one job for each task. Start it after a change of Kast that can change an answer.

## Run

[`RUNBOOK.md`](RUNBOOK.md) holds the pilot: prerequisites, harness check, episodes, grading, resume and results.
Each script takes its tools from `PATH` and its directories from arguments or environment variables, and stops with a named error for a missing value.

These commands made the task list:

```
python3 task_builder.py build --draft DRAFT.json --clone CLONE --work DIR --java-home JDK --kast "$(command -v kast)" --out RECORD.json
python3 task_builder.py collect --records screen/records --drafts screen/drafts --out tasks.json
```

The Gradle task `siteMigrationTest` runs the unit tests of these scripts. No agent runs in them.
