# Build rules

Two proofs use this directory. Each has a CI job that `Source validation` requires.

| Task | What it proves |
| --- | --- |
| `mise run ci:gate-ratchet` | A change does not make a check weaker than it is on the base branch. |
| `mise run ci:rule-evals` | The build rejects a change that breaks one of the 12 build-time rules. |

## Gate ratchet

No change may make the build catch a mistake later than it does now, or miss it.
Each file in `kotlin/reject` is one mistake. `gates.json` records the first stage that catches it, in production source,
in test source and in `build-logic`. The task adds each program to `:platform:root-syntax` or to the `build-logic` tests,
runs the stages, and compares the result with the base branch. The build must accept the programs in `kotlin/accept`.

### When the ratchet fails

| Problem | Repair |
| --- | --- |
| `MOVED_RIGHT` | Restore the check. A new record does not remove this problem. |
| `PROGRAM_CHANGED` | Restore the program. Put a new form in a new file. |
| `WRONG_RECORD` | Write the stage that the report gives. |
| `NOT_READ` | Move the file into a module, or add a gate for its source root. |
| `STALE_UNREAD` | Remove the entry from `unread`. |

### Add a mistake

When a review or a defect shows a mistake that no check caught, add a program for it to `kotlin/reject` and
`rules.json`. Record its stage, or `NEVER` when no check catches it yet. Give the `reason` as the message of the check.

### Limits of the ratchet

- One module stands for all others. `same_build` names them, because each module gets its settings from
  `kast.kotlin-quality`, and each `build-logic` project from `kast.build-logic-rules`. A module that changes those settings itself is not detected.
- The `build-logic` gate uses test source. A program in `build-logic/src/main` becomes part of the plugin that runs the
  check, so its result depends on what Gradle compiled before. The gate does not detect a change that affects only
  `build-logic/src/main`.
- `Detekt` does not load the compiler plugin that gives a Gradle action its receiver. In a lambda such as
  `tasks.register { }` it cannot resolve a member of that receiver, so it accepts a catch-all branch, `!!` or positional
  arguments on that member. The compiler rules still apply there. No program records this gap, because the programs
  also run in modules without the Gradle API.
- `unread` lists the Kotlin files that no gate reads. The list can only become shorter.
- Compiler and `Detekt` settings, `verifyClosedFlow` and its scanners are covered. The rule evals cover file length,
  JSON contracts and the architecture check. Spotless has no program.

`KotlinScanVerification.kt` excludes only `kotlin/reject` and `changes` from the scans of the whole repository.

## Rule evals

`evals.json` has one or more prohibited changes for each rule. The task copies the staged files to a new directory for
each change, makes the change there and runs `check.sh`. The run must fail, and its output must match the `reason`.
A `reason` with more than one part, `(?=.*first)(?=.*second)`, must find all of them.

A change adds a program from `kotlin/reject`, or a file from `changes` when only an eval can reject it.

The unchanged files must pass first, in two directories and two time zones, with the same report. The copy has only
the `inputs` of `evals.json`, so a check that reads another file fails.

| Rule | What the build must reject |
| --- | --- |
| `check-can-fail` | A check that reads no source, and a violation in a source set of its own |
| `declared-inputs` | An input that is not in `inputs`, or a report that changes with the directory or the time zone |
| `debt-decreases` | A new violation, and a repair that leaves its row, in each of the 5 baselines |
| `one-way-in` | A value that its parser did not create, a cast, a not-null assertion and a suppression |
| `distinct-meanings` | One meaning in the place of another |
| `failure-in-type` | A failure that the caller does not handle |
| `every-case` | A case that no code names, a branch that hides a later case, and a fallback that claims certainty |
| `no-dropped-outcome` | An outcome that nobody uses, and one that code discards |
| `effects-at-edges` | A clock, a random value, the environment, a file or the network in a service module |
| `inward-dependencies` | A service module that depends on an adapter, and a policy that permits it |
| `one-author` | A generated schema that a person edits, and a JSON shape that a person writes in Kotlin |
| `closed-expression` | A jump out of a lambda or an expression, and a failure that loses its reason |

### When the evals fail

| Result | Repair |
| --- | --- |
| `ACCEPTED` | The build passed with the defect. Restore the check. |
| `OTHER_REASON` | The build failed, but not for this rule. Run `check.sh` in a copy with the same edits, and read its output. |
| `REPORT_DIFFERS` | Remove the path, time or random order from the report. |
| `CONTROL_FAILED` | Add the missing file to `inputs`, or repair the build. |
| `INVALID_EVALS` | An edit does not find its text. Correct the edit. |

Never delete a case or widen its reason to make the task pass.

### Limits of the evals

- `check.sh` runs `Detekt` only in the four modules that a case changes. Each module gets its settings from
  `kast.kotlin-quality`, and the source job runs `Detekt` in all modules.
- The compiler and `Detekt` results of the unchanged modules can come from the build cache.
- The check does not run tests or Spotless. Tests in `frontendTest` compare the Go copy of the contracts, and no eval
  proves that comparison.
- File length covers `main` and `test` only, not other source sets.
- The effect check names the usual functions of the JDK and the Kotlin standard library. A library that has its own
  effect needs its own entry in `AmbientJvmEffects.kt` or `HostedReadForbiddenAuthority.kt`.
