# Build rules

Run `mise run ci:gate-ratchet`. The CI source job runs the same task.

No change may make the build catch a mistake later than it does now, or miss it.
Each file in `kotlin/reject` is one mistake. `gates.json` records the first stage that catches it, in production source,
in test source and in `build-logic`. The task adds each program to `:platform:root-syntax` or to the `build-logic` tests,
runs the stages, and compares the result with the base branch. The build must accept the programs in `kotlin/accept`.

## When the task fails

| Problem | Repair |
| --- | --- |
| `MOVED_RIGHT` | Restore the check. A new record does not remove this problem. |
| `PROGRAM_CHANGED` | Restore the program. Put a new form in a new file. |
| `WRONG_RECORD` | Write the stage that the report gives. |
| `NOT_READ` | Move the file into a module, or add a gate for its source root. |
| `STALE_UNREAD` | Remove the entry from `unread`. |

## Add a mistake

When a review or a defect shows a mistake that no check caught, add a program for it to `kotlin/reject` and
`rules.json`. Record its stage, or `NEVER` when no check catches it yet. Give the `reason` as the message of the check.

## Limits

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
- Compiler and `Detekt` settings, `verifyClosedFlow` and its scanners are covered. Spotless, file length, JSON
  contracts and the architecture check have no program yet.

`KotlinScanVerification.kt` excludes only `kotlin/reject` from the scans of the whole repository.
