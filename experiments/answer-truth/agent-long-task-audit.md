# Review decisions for the long-task study

## First review, December 21 UTC

An independent reviewer inspected the [original plan](https://github.com/amichne/kast/blob/ff5a01fda00444b3a0f03957fb621b06c80dcff5/experiments/answer-truth/agent-long-task-plan.md),
the short-task records, Git objects and size calculations. The plan had SHA-256
`d5d274cf6d365a6dfda8b5a7714a15bab713e8e422d4392a46905e4f30082884`.
The reviewer cleared preparation of the formatting harness only. The decision
on any pilot or cohort was **hold**.

| Finding | Decision in the [revised plan](agent-long-task-plan.md) |
| --- | --- |
| Time-zone development included moves, tables and a missing JVM build target. | Defer. Diffing moved files against their predecessors drops the estimate from 16,980 to 12,443 filtered production tokens. |
| Formatting is one real upstream feature with 29,686 filtered tokens in the two new format directories. | Build controls first. Treat the historical exchange-to-patch ratio as a weak comparison. All ten short patches came from four issues, and all passed. |
| Older offset and instant tests enforce superseded behavior. | Account for each replaced test. Preserve the old JVM entry points and check a separately compiled consumer. |
| Internal parse trees and exact Kotlin string snapshots constrain the solution. | Check public Unicode inputs and outputs. Compile and exercise the emitted builder. |
| Partial work can disappear behind a single compile error. | Check groups independently where needed. Require a clean final build and a meaningful mixture of verified and missing behaviors for the pilot. |
| A large transcript can come from duplicated diagnostics, generated content or loading tools. | Require 200,000 tokens after explicit removals. Keep inclusive and adjusted counts, all exclusions and two recounts. Report unknown host costs. |
| Live edits, time limits, continuity and assignment need proof. | Rehearse each before submitting the runnable kit for independent review. Use matched, counterbalanced assignment with no shared participant state. |

A passing reference, failing parent, compiling incorrect examples and
verified evidence of live Kast updates are required before a pilot. A
second decision on the completed pilot is required before the comparison.
The first review supplies neither decision.
