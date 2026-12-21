# A separate check on larger Kotlin changes

> **Enrollment stopped on December 21.** The [release-sized study](agent-long-task-plan.md)
> supersedes further short runs. Preserve this plan for the record. The
> repair study received 300 main submissions, including two rounds of the
> extension task. The fresh repeats, wording and feedback comparisons and
> new project screens below did not run.

On December 20 the first six [repair issues](agent-repair-plan.md) left no
room for Sol to improve. Its source-only group verified all 18 attempts on
http4k. None of the 36 agents with optional access asked Kast a question.
A request to use Kast changed query uptake, but also gave that group more
guidance on how to search. Can we separate the effect of a search strategy
from the effect of adding Kast to that strategy?

This is a new exploratory sample. The plan precedes participant assignment
on this project. It leaves the earlier selection and four main tests intact.

## Use a third project and exact parents

Take first-parent changes to [kotlinx-datetime](https://github.com/Kotlin/kotlinx-datetime)
after `0f0473b8` through `dfac3d60`. This covers the introduction of ISO
week dates through the addition of time zone context parameters. Look for
at least 80 lines added or removed in common and JVM production source
combined, and at least 80 in the corresponding tests. Count both sides of a
replacement using Git's line counts. The selection is deliberate. Diff size
includes documentation and cannot establish difficulty on its own.

| Candidate | Upstream change | Production lines | Test lines |
| --- | --- | ---: | ---: |
| ISO week dates | [603](https://github.com/Kotlin/kotlinx-datetime/commit/6affe1adf5a80e79d50daa501c5b18ce3332f273) | 368 | 223 |
| Non-throwing construction | [509](https://github.com/Kotlin/kotlinx-datetime/commit/913b0f874ae4ab9b99ff55bbc9f8c76376e0669f) | 362 | 301 |
| Non-throwing parsing | [508](https://github.com/Kotlin/kotlinx-datetime/commit/a47cd0c0b80c4ae663dd280893f9d21793776617) | 487 | 323 |
| Arithmetic at clock changes | [534](https://github.com/Kotlin/kotlinx-datetime/commit/c5ecf5151f36cb59360fc8d625ef8f807f5162c5) | 83 | 111 |
| Transition handlers | [626](https://github.com/Kotlin/kotlinx-datetime/commit/4ea2f792db3d7d084972c884a78650a1ec8f2134) | 972 | 196 |
| Injectable time zones | [610](https://github.com/Kotlin/kotlinx-datetime/commit/3328473cde3069c144490046c4194f535f5805ed) | 1,582 | 269 |
| Context parameter overloads | [638](https://github.com/Kotlin/kotlinx-datetime/commit/dfac3d6036650ec2ea022b83760bfa879d320d48) | 393 | 238 |

Use the parent of each change. Verify the Git tree IDs of `core/common`,
`core/jvm` and the shared test helpers when present. Build only the JVM
target of the multiplatform project with common settings across revisions.
Pin Gradle 9.6.1, Kotlin 2.4.0 and the serialization library at 1.6.2.
An initial feasibility build passed 561 tests with one skip.

Three upstream stress tests each sample random dates for five minutes.
Use 10,000 pairs in each instead, with fixed seeds 88731, 88732 and 88733.
Keep the ranges, time zone and assertions intact. Apply those changes
consistently to all grading builds that contain the tests. Preserve
the other regression tests, which may use their own random inputs.

Require a passing build of the parent, a failure from the issue checks on the
parent and a passing build of the reference. A missing API can cause a test
compilation failure. Confirm the diagnostic before accepting it. Include
shared test helpers introduced by a change in the withheld tests. Record any
other adjustments, additional behavioral checks and failed controls. Freeze
each request and its controls before enrollment. Keep the original numbering
when a candidate cannot qualify.

## Select on source attempts and compare new ones

Use Sol 6.2 low and Luna 6 high, three fresh attempts per runner with source
tools alone on each qualified issue. Whenever Sol misses any of its three
attempts, run both models on that issue again for three new rounds.

| New condition | What the agent receives |
| --- | --- |
| Source | The task with normal source tools. |
| Checklist | The same task and tools, plus a reminder to follow declarations, implementations and tests across common and JVM sources. |
| Kast | The same checklist and tools, plus a request to query Kast before checking the edit and an example of a scoped query. |

Rotate each condition through the three positions within each runner. Give
the other runner the reverse initial sequence and alternate the runner that
starts. Keep failures, non-use and rejected queries. Each session starts from
the unmodified parent source. Queries see that original source and the shell
sees the agent's edits. No session sees other attempts, reference edits or
grading feedback.

Retain the [repair budgets and token measure](agent-repair-plan.md#participants-and-tools).
The optional public checks here compile production only. A separate build
must pass every required JVM test identity and preserve only pre-existing
skips. Investigate infrastructure problems on the same submission.

The comparison of interest is **Kast with the checklist against the
checklist alone**. The other two comparisons show how much changed with
the checklist and the combined intervention. Show completion counts, the
geometric mean paired token ratio, the subset with two passing patches,
total tokens per verified patch including failed work, and how many issues
improve on both measures. Report by runner. No screening result can serve
as a comparison baseline. Keep these observations separate from the two
earlier projects. Neither this design nor short text on failures can
establish provider cost or success on other projects.

## Checks added before assignment

The original JVM settings built the first six parents. The seventh requires
the return value checker and unnamed locals. Rebuild all seven with
`-Xreturn-value-checker=full` and `-XXLanguage:+UnnamedLocalVariables`.
The three stress loops are marked `@Ignore` upstream. Enable just those
three tests when replacing the time limits with fixed sample counts. With
these settings, the seven parent suites passed 542, 561, 574, 586, 593, 596
and 602 cases respectively. Each has one skip.

Use additional JVM checks to cover gaps in the upstream changes.

| Issue | Added behavior |
| --- | --- |
| ISO weeks | Round trips through Java across year boundaries, equality and malformed dates |
| Construction | Valid leap days, named arguments, subsecond precision, mixed signs and range limits |
| Parsing | Non-string inputs, normalized periods and incomplete components |
| Arithmetic | Intermediate calendar gaps, nanosecond boundaries and whole hours |
| Transition handlers | Policy selection for gaps, overlaps and ordinary times, including offset validation |
| Injectable zones | Changing the current ID and using an in-memory transition table for an ID unknown to Java |
| Context parameters | Passing transition policies and explicit offsets through the overloads |

The first ISO week control rejected the reference for throwing
`IllegalArgumentException` on weekday 8. The upstream contract allows that
exception. Accept it on this input and keep the narrower format checks on
the other examples. Retain both sets of controls.

The context parameter change added a sample marked `@Ignore` with a
comment about Windows. Its reference build passed with two skips, one
more than the parent. On this Linux JVM enable the new
`atStartOfDayWithContextParameter` case, which checks a date without
midnight. Preserve the existing skip and repeat both controls before
assignment. Retain the earlier reports as well.

## Preflight results

All seven candidates qualified before any assignments. The six changes
that introduce APIs failed to compile the tests on the original code.
The arithmetic suite compiled and failed five tests. It found a period
with mixed signs, an incorrect count of whole days and errors when a
calendar adjustment passed through a gap.

| Change | Active tests passed by the reference | Skipped |
| --- | ---: | ---: |
| ISO week dates | 558 | 1 |
| Non-throwing construction | 576 | 1 |
| Non-throwing parsing | 588 | 1 |
| Arithmetic at clock changes | 595 | 1 |
| Transition handlers | 599 | 1 |
| Injectable time zones | 598 | 1 |
| Context parameter overloads | 617 | 1 |

Each skip matches the one on that parent. Record exact test and skip
identities for each submission. Keep the screens and fresh comparisons
separate.
