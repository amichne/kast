# Review decisions for the long-task study

**The formatting pilot was interrupted.** Completion is unknown. The
[third review](#third-review-december-21-utc) closed this candidate.
There are no paired results at the requested scale.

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

## Second review, December 21 UTC

**Cleared one source-only Sol 6.2 low pilot of the formatting backport.**
The reviewer checked the revised plan and the executable kit. This decision
does not authorize a comparison. The pilot still has to establish the scale
of one complete task and leave evidence of both success and failure on
different new behaviors.

| Frozen material | SHA-256 |
| --- | --- |
| [Revised protocol](https://github.com/amichne/kast/blob/5cd6b49a3/experiments/answer-truth/agent-long-task-plan.md) | `fe0965d473f36fa0002ff1d56e9fb0429a4d7564735fe75a5ea23afa1487ebe3` |
| Input manifest including tools, compiler, starter, tests and prompts | `a7bb51054b8b92db17c03955f080de712867f5838be43a9a5ecd38248d627be3` |
| Combined reference grade | `e188fd546a286832eecf415f3a891a3ce582b59791e34a366fd34275b9b6bc94` |

The final reference overlay adds 59,847 production tokens in 32 files.
Removing blank and comment-leading lines leaves 32,387. The supplied
test changes and contract add 34,380 and 17,846 tokens respectively.
The participant can consult them on demand. None count as implementation.

The adjusted Kotlin 2.4.0 and JDK 21 build passed 110 parent tests. All
110 identities appear among the 236 public tests on the release overlay.
The three replacements change some assertions. The starter failed to
compile the new callers. The reference rebuilt from the submitted patch
passed all public checks, all 20 private cases under each of two locales,
its own regression, the five legacy entry points and five generated Kotlin
round trips. No tests were skipped. Common metadata compiled without JVM
dependencies and rejected a direct reference to `java.time`.

| Intentional error on the reference | Public suite | Held-back callers | Old binary |
| --- | --- | --- | --- |
| Delete a one-string parse overload | Pass | Pass | Fail |
| Cast every input to String | Pass | Two failures | Pass |
| Change the two-digit year window | One failure | One failure | Pass |
| Interpret noon incorrectly | One failure | One failure | Pass |
| Round fractional seconds | Two failures | One failure | Pass |

Each variant compiled. The mutation tests used the US English locale.
No reference or mutation is a participant. A human-readable review of
the submitted diffs is still needed to establish a substantive shared
implementation and regression. A generated-code compilation failure
cannot qualify even if the outer status calls it a test failure.

The Kast probe saw a declaration in common code, a JVM caller and its
edit and deletion. The first cold import timed out before the Host
became ready. A retry succeeded. The Host logged an error loading a
Kotlin scripting extension. The tested source navigation still resolved.
The pilot receives no Kast interface.

Two counters agreed on a synthetic 606,854-token replay with repeated
diagnostics. Just 2,645 survived the work filter. This is a counter test.
The requested-use instruction and listing add 44 tokens to the common
task text for the pilot identifier. Platform schemas and provider costs
remain unknown.

## Third review, December 21 UTC

The independent reviewer checked the interrupted session, the worktree
and the last two checks. **Close this candidate.** No replacement pilot
or comparison was approved. Leave the [plan](agent-long-task-plan.md)
and input manifest as reviewed.

One Sol 6.2 low participant worked without Kast on the formatting
backport. Before dispatch, both installed and loaded Kast reported
0.0.5696 at [the then-current main revision](https://github.com/amichne/kast/commit/eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d).
The session lost its compiler, token service and participant during
public test check 24. The frozen checkout contains an in-progress edit.
There is no reply for that check, submission receipt or verified grade.
Do not count the interruption as a failed repair, estimate the remaining
length or add the transcript to a second attempt.

| Recorded through action 23 | Visible tokens |
| --- | ---: |
| Assignment and task | 1,214 |
| Commands and edits | 15,236 |
| Shell output | 40,983 |
| Check requests | 2 |
| Compiler and test feedback | 2,516 |
| **Total, independently counted twice** | **59,951** |
| After removing known setup | 58,737 |
| After also removing 2,378 repeated block tokens, 2 repeated tokens and 164 wrapper tokens | 56,193 |

The [ledger](agent-navigation/long-p000.tsv) records each input and
displayed reply, including the six clipped replies. The final column
hashes that part's text. The two counts use o200k_base. The work
column is an upper bound before any additional manual exclusions.
No decision depends on a borderline count. The last complete event
has SHA-256 `26f505c35336e2941fce79095566358b1a91abd2dd00e44c65607a93fe0b01fa`.

At check 21 the production code, common metadata, four participant tests,
five old calls and five regenerated formats passed. Public tests could
not compile because two callers used the upstream internal name
`ISO_DATE`. At check 24 the changed sources and public tests compiled.
The test outcome is unknown. The new production code at that point
measured 11,724 filtered tokens, well below the 32,387-token reference.
The reference footprint alone is a weak basis for projecting task size.

The review found an additional test dependency on `isoOffset`,
`WhenToOutput` and `UtcOffsetFormat.build`. These are implementation
choices. Before any reuse, make both tests use public APIs, demonstrate
that a different implementation can satisfy them, repeat the controls
and seek independent review of the new inputs. The original controls
show that the suite detects some errors in the reference. They cannot
establish fairness to other implementations.
