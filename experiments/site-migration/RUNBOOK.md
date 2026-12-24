# Run the site-migration pilot on Pi

This runbook starts 22 agent episodes on your Pi subscription: 2 for the harness check, then 20 for the pilot.
[`protocol.json`](protocol.json) holds the rules. [`pilot.py`](pilot.py) does each step, and you can stop it and start it again at any time.

One episode stops at 40 minutes or 20 million tokens. The episodes run one after the other, so the pilot agents use 13.4 hours at most.
Builds, Kast preparation and grading are extra.

## Prerequisites

- `git`, `python3` 3.11 or later, `pi` and `kast` on `PATH`. Install the latest build of Kast first with `kast upgrade --channel preview`,
  and do not change it before the pilot ends. The run record holds its version and `main` commit. The screen used 0.0.5852.
- Pi is signed in to the `openai-codex` provider, and that subscription serves `gpt-6.1-terra`.
  The access token must stay valid for 40 minutes from each episode start. If it does not, the run stops with `PI_CREDENTIAL_REFUSED`.
  Use Pi one time, so that it gets a new token, and start the command again. An episode gets the access token only, never the refresh token.
- JDK 8, 11, 17, 21 and 25. The builds download no JDK. `mise -C jdks install --locked java` installs them with recorded checksums, and
  `mise -C jdks where java@temurin-17` prints a home directory. Temurin has no JDK 8 for Apple silicon: supply that one yourself.
- Network access for the first `warm`: github.com, the Gradle distribution host, the plugin portal and Google's mirror of Maven Central.
- A state directory outside each repository, with about 40 GB free. Its path must not hold the word `kast`,
  and no parent directory may hold an `AGENTS.md` or a `CLAUDE.md`: an episode of arm `source` would read it.

Set these values one time for the shell. Each one is yours to supply; a missing value stops the command with its name.

```
export SITE_MIGRATION_STATE=   # the state directory
export PI_AUTH_FILE=           # the auth.json file of Pi's agent directory
export JAVA_HOME_8= JAVA_HOME_11= JAVA_HOME_17= JAVA_HOME_21= JAVA_HOME_25=   # the home directory of each JDK

kast install skill --output "$SITE_MIGRATION_STATE.skill"
export KAST_SKILL_FILE="$SITE_MIGRATION_STATE.skill/kast/SKILL.md"
```

Do all steps from this directory. `frozen.json` is the proof of the freeze, so a later commit is good when no frozen file changed.
A squash merge does not put the freeze commit on `main`. [`README.md`](README.md) names that commit, and this command gets it:
`git fetch origin refs/pull/1892/head`.
`pilot.py` proves that before each step: it stops with `FROZEN_FILE_CHANGED` if a frozen file differs.

## 1. Warm the builds

```
python3 pilot.py warm
```

This builds each base commit and proves that the compiler gives the frozen site list on this machine. No agent starts.
`ORACLE_DIFFERS` or `BASE_DOES_NOT_BUILD` names the task; its log is in `warm/` of the state directory. Do not continue with that task list.

## 2. Check your Kast

```
python3 kast_check.py run
```

This checks that your installed Kast becomes ready and answers on each repository of the study. No agent starts.
It asks nothing about the migrated declaration of a pilot task ([rule](README.md#keep-the-study-current-with-kast)). It uses the bases of step 1.
When the command stops with `WORSE_THAN_EXPECTED`, start no episode. The table gives the reason for each task that it names.
Report it to the owner of the study, who decides on it. Do not change a frozen file for it.
A known problem does not stop you. The table shows it with its issue: `hexagon-map-get` is `REJECTED` ([issue 1894](https://github.com/amichne/kast/issues/1894)).
Keep this Kast version until the last episode. `RUN_CHANGED` stops a set that continues with another version.

## 3. Harness check: 2 episodes

```
python3 pilot.py run --set development
python3 pilot.py grade --set development
python3 pilot.py report --set development
```

Read `records/development/` and confirm each point before the pilot:

1. Both `episode.json` files have `"end": "COMPLETED"` and `"void": null`.
2. Arm `source` has `"kast_tool_calls": 0`, and arm `kast` has 1 or more.
3. Both have a nonzero `total_tokens` and `tool_calls`.
4. Both `grade.json` files have `"patch_state": "COMPILED"`.
5. Arm `kast` has a `site-account.json`.

If the cause of a failed point is in a frozen file, correct it, write a new freeze (last section), and do the harness check again.
The number of missed sites is not a reason for a change: this check tests the tools, not the result.

## 4. Pilot: 20 episodes

```
python3 pilot.py run --set pilot
```

`run` stops with `HARNESS_CHECK_MISSING` until the harness check has its grades. After the first pilot episode, no frozen file may change.

## 5. Grade and report

```
python3 pilot.py grade --set pilot
python3 pilot.py report --set pilot
```

The grader compiles each patch and starts no agent. `report` writes these files for the commit:

| File | Content |
| --- | --- |
| `records/pilot/TASK.ARM/` | `episode.json`, `grade.json`, `patch.diff`, and `site-account.json` for arm `kast` |
| `records/results.json` | Missed sites for each arm and task, the paired differences, the sign test, cost and void episodes |
| `records/pilot-run.json` | Versions of Pi and Kast, the `main` commit of the Kast build, the model, and the digest of the freeze |
| `records/pilot-interrupted.json` | Each start that did not become an episode |

Raw traces, prompts and logs stay in the state directory. They are not published.
Read each patch and account before you commit it: an agent can write a path of your machine there.

## Resume after an interruption

Ctrl-C ends the driver and its agent. Start the same command again. `warm`, `run` and `grade` do only the work that has no result.

- An episode without a complete record moves to `interrupted/` in the state directory and starts again from the base commit.
- `HARNESS_STOPPED` means that Pi or its provider failed, for example at a usage limit. Read the two files that the message names,
  correct the cause, and start again. A failure before the first response starts that episode again.
  A failure after it makes the episode void, and the run continues with the next one.
- `RUN_CHANGED` means that Pi, Kast or the freeze changed after the set started. Restore the version that the message gives.
- If the driver itself was killed (`kill -9`, a crash of the machine), it cannot end its agent.
  Look for a `pi` process that still runs, and end it before you start again.
- `KAST_NOT_READY` means that Kast did not prepare the workspace. No agent started. The message names the log.

## Write a new freeze

Only before the first pilot episode. Change the file, add an entry with the reason to [`progress.md`](progress.md), then:

```
python3 pilot.py freeze
python3 -m unittest discover -s . -p "test_*.py"
```

Commit `frozen.json` with the change as one commit. Then use a new state directory and start at step 1:
each command stops with `STATE_OF_ANOTHER_FREEZE` when the directory holds a record of an old freeze.
You can move `gradle-home/` from the old directory to the new one. It holds only downloads and build caches.
