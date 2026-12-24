# Progress log

The newest entry is first. Times are UTC.

## 2026-12-24 09:30: admission rule follows the issue's list

- The first admission rule was stricter than the issue: a site counted only when its line did not hold the declaration's name.
  With that rule, 133 repositories gave 3 admitted tasks, all from one repository.
- The issue's list also names callable references and Java callers. The rule now counts three kinds: name absent, callable reference, Java caller.
  `task_builder.py` records each kind for each task, so a reader can separate the strict tasks.
- This change came before the freeze and before any episode. No Kast answer for a task declaration was read.

## 2026-12-24 08:00: build mirror

- Maven Central limits this machine's requests (HTTP 429). The plugin portal and jcenter redirect jar requests to Maven Central.
  A Gradle init script in the study's Gradle home, outside the repository, puts Google's mirror of Maven Central first in each repository list.
- Seven candidates had failed their base build for this cause. They were screened again after the change.

## 2026-12-24 05:30: oracle repeat-probe defect, found and corrected

- A second probe of one checkout returned 0 sites: Gradle saw its tasks as up to date after the first marked build.
- `site_oracle.py` now adds `--rerun-tasks`. Two probes in sequence give the same 9 sites on the development task.
- Each task record made before the correction was built again.

## 2026-12-24 03:00: harness

- The Pi coding agent is not on this machine and the proxy refuses its provider's hosts. Checked once.
- A subagent of the session sees Kast on its `PATH` and the Kast skill, so it cannot be arm source.
- The harness is a headless Claude Code process for each episode, with a `PATH` and an environment that the runner builds.
  `episode_runner.py` takes the harness as a parameter and has a Pi adapter.
