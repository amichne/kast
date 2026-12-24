# Progress log

The newest entry is first. A time is UTC and comes from `date -u` when the entry was written.
An entry without a time was written before this rule: its order is correct and its time was not measured.

## 2026-12-24 13:33: fifth freeze, before any episode

- The driver and the grader used the operator's own Git settings. With `diff.noprefix`, an external diff tool, `core.autocrlf` or a global ignore file,
  a patch could be damaged, and a test shows a migrated site that was counted as missed. `clean_git.py` now runs Git without those settings
  and keeps the exact bytes of a patch. I found this in my own check of the driver, not in a review.
- A start that reached the time limit with no model response was kept as an episode with each site missed. The protocol says that it is not an episode.
  It is now set aside and starts again.
- A known limit: the runner is not a sandbox. An agent that reads outside its checkout could find the other arm's record. The trace of each episode shows it.
- Commit `25b1346f38ebf0da1d26cc7e12f68063ae98aad4` is the fifth freeze.
- The four earlier freezes must not be run. No episode of any freeze ran. No site list changed.
- The branch contains `main` with pull request 1891.

## 2026-12-24 13:28: fourth freeze, before any episode

- The run record held the Kast version and not its `main` commit, which `experiments/AGENTS.md` requires with each result.
  `pilot.py` now reads both commits from `kast status --json`, and stops with `KAST_BUILD_UNKNOWN` when they are absent.
- The protocol called a Kast build newer than the screen's a deviation. The same guide requires the latest build, so that sentence is corrected.
- Commit `27274202f57344c002f1af636d6cd08d29e66506` is the fourth freeze.
- The three earlier freezes must not be run. No episode of any freeze ran. No site list changed.

## 2026-12-24 13:24: third freeze, before any episode

- An account row whose status is a list or an object stopped the grader, so one bad file could block the report. It is now `MALFORMED`.
- The driver accepted a harness check that ran under an older freeze. Each command now stops with `STATE_OF_ANOTHER_FREEZE`
  when the state directory holds a record of another freeze.
- A review comment asked to reject repeated account rows. The study does not: one line can hold two uses, and `kast uses` lists such a line twice.
  The grade now records the number of repeated rows, and the protocol states the rule.
- Commit `9ce661633aa669fbc6b3151e3c23325886eb5957` is the third freeze.
- The first and the second freeze must not be run. No episode of either ran. No site list changed.
- Rule for later work, from the owner's side: until the pilot results are committed, no check queries `kast uses` for a declaration of a pilot task.

## 2026-12-24 13:20: second freeze, after two review findings and before any episode

- Finding 1: after Ctrl-C the driver stopped, but the agent continued without a time limit. The driver now ends the agent and its child processes
  at an interrupt, a termination, a closed terminal, an error and each limit. A process that ignores the stop signal is killed after 10 seconds.
- Finding 2: the probe put a deprecation suppression back in the declaration's own file, so a use there was not a site.
  No declaration file of the 11 tasks holds such a suppression, so no frozen site list changes. A patch that adds one is now graded correctly.
- Both have a test that failed before the correction. They change `episode_runner.py`, `pilot.py` and `site_oracle.py`, so `frozen.json` is new.
  Commit `32a94a615275d259a44667dd4f8ea3577769b761` is the second freeze and replaces the first.
  No episode of the first freeze ran.
- Facts for later work on these tasks: `pilot.py warm` took 17 minutes for 11 tasks with a Gradle home that already held the dependencies.
  The 11 checkouts take 544 MB. The only `kast uses` answer read so far is for the development task with Kast 0.0.5852:
  complete, 15 uses on 13 distinct lines, equal to the 13 frozen sites. No answer for a pilot task was read.

## 2026-12-24 13:12: freeze for Pi

- `frozen.json` holds the digest of each frozen file. Commit `4e6f4974b6a79914c47ec099113f7b26c97aafb6` adds it and is the freeze. No episode of the frozen protocol has run.
- `pilot.py warm` passed for all 11 tasks in the cloud session with JDK 8, 11, 17, 21 and 25: each base builds, and the compiler gives the frozen site list.
- A rehearsal ran `run`, `grade` and `report` on the development task with real Kast, real builds and a shell stand-in for `pi` that calls no model.
  Arm `source` had no `kast` on its `PATH`. Arm `kast` got a ready workspace and an answer from Kast in its empty home.
  Both empty patches graded as 13 of 13 sites still bound. The rehearsal is not evidence about an agent, and its records are not published.
- Not tested: the real Pi command with its provider. The harness check on the owner's machine tests it.

## 2026-12-24 12:51: records built again, and a warm run that found a checkout defect

- All 11 admitted records were built again with the corrected oracle. Each count is the same as before. Only the development task changed, from 9 to 13 sites.
- `komapper-dialect-quote` and `kotlin-faker-config-create` first failed: they name the plugin portal before Maven Central, and the portal redirects there.
  `repositories.gradle` now puts the mirror first in each plugin list. Both then passed.
- The two patches of the cloud harness check were graded again against 13 sites. Both compile, both leave 0 of 13 sites bound,
  and the account of arm `kast` equals the site list. This stays development evidence.
- A run of `pilot.py warm` on the real repositories stopped at `kotlin-faker-config-create`: its version plugin reads the parent commit,
  and `prepare` made a one-commit checkout. `prepare` now keeps the history before the base commit, without tags and without a later commit.

## 2026-12-24 12:14: the pilot moves to Pi, and a unit test started real agents by mistake

- Decision of the owner, received through another session: the pilot runs on Pi on the owner's machine. No episode runs in the cloud session.
  The harness check runs there too. The two Claude Code episodes of the earlier check stay development evidence.
- Mistake. The first version of `test_pilot.py` started real headless Claude Code agents after that decision. No permission covered it.
  Cause: the test copied `protocol.json`, which still named `claude-code`, and kept the real `PATH`.
- Extent: 5 starts have a trace, 3 finished and 2 cut. The order of the tests implies 2 more, whose temporary directory was removed.
  The 3 finished runs report 0.44 USD in total. Each agent worked on the 4-file toy repository of the tests in a temporary directory.
  The traces show no change outside it. No study task was used, and nothing from these runs is evidence.
- Correction: `pilot.py` refuses each harness other than Pi, and `test_pilot.py` sees only stand-ins and the system directories.
- The Pi adapter now gives an episode its own home, agent directory and session directory, and a copy of the access token without the refresh token.
  A last response that ends in an error is a harness error. An instruction file above the workspace, and a workspace that Kast cannot prepare, stop the run before an agent starts.
- The threshold text of the sign test was wrong for 9 discordant pairs. 8 of 9 gives p = 0.039, so it is enough. The script was right.

## 2026-12-24 11:53: harness check ran; it found two defects in the study's own tools

- The owner allowed the one command that starts the two harness-check episodes. Both ran on the development task
  `lincheck-actors-per-thread` with harness `claude-code` 2.1.358 and model `claude-fable-5-2`. They are development evidence.
- Both episodes ended `COMPLETED` and neither is void. The arm `source` trace holds no Kast call. Arm `source`: 220 seconds, 8 tool calls.
  Arm `kast`: 67 seconds, 3 tool calls, 1 Kast call, and an account file.
- Defect 1, token count. The runner read the usage on Claude Code's `assistant` lines, which is the usage at the start of a response:
  it gave 27 output tokens for arm `source`. The whole usage is on the `message_delta` line of each response.
  The runner now reads that line: 4,554 output tokens, equal to the harness's own `result` line.
- Defect 2, oracle. The account of arm `kast` held 4 sites that the oracle did not hold. Each is a real use that the compiler did not report:
  1 in a file with `@file:Suppress("DEPRECATION")`, and 3 in a test source set compiled with `-Xwarning-level=DEPRECATION:disabled`.
  The probe now replaces each deprecation suppression in the sources for the time of its compile, and `site-oracle.gradle` removes
  compiler arguments that hide the warning. The development task now has 13 sites, equal to the 13 distinct sites of that account.
- Each task record is built again with the corrected oracle before the freeze.
- This is not a Kast defect: Kast listed sites that the first oracle missed.

## 2026-12-24 10:15: the harness command was denied two times

- The session's permission check denied the command that starts the two harness-check episodes, two times: once when it was first sent,
  and once when it was sent again after the task list was complete. No episode started, and no trace or record exists.
- The command is not sent again in this session. The harness decision is with the owner.
- The runner's Pi adapter and its tests are in `episode_runner.py` and `test_episode_runner.py`, so the protocol can run on Pi with `--harness pi`.

## 2026-12-24 10:14: 10 pilot tasks

- 11 drafts pass the admission rules, from 8 repositories. `tasks.json` holds 10 pilot tasks and the development task.
- The repository limit is now 2 tasks, with a fixed rule for the choice (`protocol.json`, `repository_limit_rule`).
  It removes `hexagon-fields-class`. The change came before the freeze and before any episode, and it reads no Kast answer.
- The oracle now reads javac's warning form for a class or an annotation (`Name in package has been deprecated`).
  Without it, `tempest-ignore` had 6 of its 10 sites.
- Build setup, outside the repository: JDK 18 and 19 for two toolchains, and the plugin portal as a fallback for plugin lists only.
- `person-record-name` was not built: its checkout failed when the disk allowance was full, and the task list was complete.
- No episode has run. The harness decision is with the owner.

## 2026-12-24 09:23: correction of the log's times, and the harness is blocked

- The four older entries carried times that were estimates, and one was before the session started. The times are removed.
  The order of the entries is correct.
- The session's permission check denied the start of the two harness-check episodes. No episode has run.
  The harness decision is with the owner. Work that needs no harness continues.
- State: 6 admitted tasks and 1 development task in `tasks.json`. The protocol is not frozen.

## admission rule follows the issue's list

- The first admission rule was stricter than the issue: a site counted only when its line did not hold the declaration's name.
  With that rule, 133 repositories gave 3 admitted tasks, all from one repository.
- The issue's list also names callable references and Java callers. The rule now counts three kinds: name absent, callable reference, Java caller.
  `task_builder.py` records each kind for each task, so a reader can separate the strict tasks.
- This change came before the freeze and before any episode. No Kast answer for a task declaration was read.

## build mirror

- Maven Central limits this machine's requests (HTTP 429). The plugin portal and jcenter redirect jar requests to Maven Central.
  A Gradle init script in the study's Gradle home, outside the repository, puts Google's mirror of Maven Central first in each repository list.
- Seven candidates had failed their base build for this cause. They were screened again after the change.

## oracle repeat-probe defect, found and corrected

- A second probe of one checkout returned 0 sites: Gradle saw its tasks as up to date after the first marked build.
- `site_oracle.py` now adds `--rerun-tasks`. Two probes in sequence give the same 9 sites on the development task.
- Each task record made before the correction was built again.

## harness

- The Pi coding agent is not on this machine and the proxy refuses its provider's hosts. Checked once.
- A subagent of the session sees Kast on its `PATH` and the Kast skill, so it cannot be arm source.
- The harness is a headless Claude Code process for each episode, with a `PATH` and an environment that the runner builds.
  `episode_runner.py` takes the harness as a parameter and has a Pi adapter.
