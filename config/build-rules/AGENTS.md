---
type: Engineering Guide
title: "Build rule proofs"
description: "Read before changing a program, a gate record or an eval case here, or when either proof fails."
resource: "repo://config/build-rules"
tags: [kast, navigation]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: config/build-rules/check.sh
  - path: config/build-rules/evals.json
  - path: config/build-rules/gates.json
  - path: config/build-rules/rules.json
  - path: config/build-rules/run.sh
---

# Build rule proofs

## Scope

- `mise run ci:gate-ratchet` proves that a change makes no check weaker than it is on the base branch. `gates.json` records the first stage that catches each program in `kotlin/reject`. The build must accept `kotlin/accept`.
- `mise run ci:rule-evals` proves that the build rejects each prohibited change in `evals.json`. It reads the staged files, so stage your change first.

`Source validation` requires both tasks.

## Gate ratchet

| Problem | Repair |
| --- | --- |
| `MOVED_RIGHT` | Restore the check. A new record does not remove this problem. |
| `PROGRAM_CHANGED` | Restore the program. Put a new form in a new file. |
| `WRONG_RECORD` | Write the stage that the report gives. |
| `NOT_READ` | Move the file into a module, or add a gate for its source root. |
| `STALE_UNREAD` | Remove the entry from `unread`. |

- When a review or a defect shows a mistake that no check caught, add a program to `kotlin/reject` and `rules.json`. Record its stage, or `NEVER`. Give the message of the check as the `reason`.
- Never add an entry to `unread`. The list can only become shorter.
- The ratchet cannot see a module that changes the settings of `kast.kotlin-quality` or `kast.build-logic-rules`, or a change that affects only `build-logic/src/main`. Review these by hand.
- `Detekt` cannot resolve the receiver of a Gradle action such as `tasks.register { }`. It accepts a catch-all branch, `!!` or positional arguments on that receiver. Review these by hand too.

## Rule evals

| Result | Repair |
| --- | --- |
| `ACCEPTED` | Restore the check. The build passed with the defect. |
| `OTHER_REASON` | Run `check.sh` in a copy with the same edits, and read its output. |
| `REPORT_DIFFERS` | Remove the path, time or random order from the report. |
| `CONTROL_FAILED` | Add the missing file to `inputs`, or repair the build. |
| `INVALID_EVALS` | Correct the edit. It does not find its text. |

- Never delete a case or widen its `reason` to make the task pass.
- Put a prohibited file in `changes` only when an eval alone can reject it. Otherwise use `kotlin/reject`.
- A library with its own effect needs an entry in [AmbientJvmEffects.kt](../../build-logic/src/main/kotlin/support/architecture/policy/AmbientJvmEffects.kt) or [HostedReadForbiddenAuthority.kt](../../build-logic/src/main/kotlin/support/architecture/policy/HostedReadForbiddenAuthority.kt).
