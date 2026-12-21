# Passing every customer test left the port incomplete

Sol 6.2 low submitted a working mixed-language version of OkHttp. The
[assignment](agent-okhttp-plan.md) required a Kotlin library. Of the
original 25,804 Java lines, 13,833 remained in 41 unchanged files,
including caching, connections, HTTP/2, WebSocket and TLS code.

This single source-only pilot tested whether to run a paired study.
**We stopped.** Its full exchange was too short, the port was incomplete,
and there was no mix of passing and failing new customer cases. The
[reviewer](agent-long-task-audit.md#okhttp-submission-review-december-21-utc)
verified all three findings. There was no Kast arm. We cannot infer an
effect on cost or completion from this pilot.

## What ran on the submission?

The grader applied the sealed patch in a new checkout. It compiled 61
Kotlin and 41 Java production files. Eighteen of 19 stages passed. The
one failure was the requirement to complete the conversion.

| Customer group | Passed | Failed | Ignored | Unreached |
| --- | ---: | ---: | ---: | ---: |
| Existing Java binaries | 521 | 0 | 3 | 0 |
| Public Java | 4 | 0 | 0 | 0 |
| Held-out Java | 7 | 0 | 0 | 0 |
| Public Kotlin | 3 | 0 | 0 | 0 |
| Held-out Kotlin | 3 | 0 | 0 | 0 |
| **Supplied cases** | **538** | **0** | **3** | **0** |

All 734 checked JVM entries matched. The customer sources compiled. The
50 compile-only examples and four migration diagnostic groups passed.
Three new Java regressions also passed, covering URL parameters, ordered
headers and body byte ranges. They are outside the supplied case count.
The three historical ignores matched the baseline.

The tests checked the behavior of the mixed library. The original Java
code still handled important cases. The review screened for shortcuts but
did not certify every line of the conversion or full protocol parity.

## How much text did the runner exchange?

The [ledger](agent-navigation/long-q000.tsv) records the assignment, 64
commands and replies, and the acknowledgment. Eleven replies were clipped.
The two counters used the text the participant saw. Each row includes
the digest, visible tokens, retained tokens and non-overlapping exclusions.
The recorded clock measured 2,715.64 seconds of active time, including
1,574.46 seconds in checks. It recorded 0.011 seconds of additional queue time.

| Counting rule | Tokens |
| --- | ---: |
| Entire visible exchange | **109,845** |
| Remove only the 1,048 tokens of setup (0.95%) | 108,797 |
| Apply all automatic exclusions including setup | 102,173 |
| Also apply manual exclusions | **49,196** |

We rendered [both instruction sets](agent-navigation/long-prompts.tsv)
with the same task ID. Both token counters agree. The assignment cost
407 tokens and opening the issue took one. With Kast the issue text
would grow from 640 to 684 tokens. The instructions and command listing
add **44 tokens**, or 0.022% of a 200,000-token exchange. This calculation
excludes queries, replies and any hidden provider overhead. Only the
source version went to a participant.

| Text | Visible | Retained |
| --- | ---: | ---: |
| Assignment and issue | 1,048 | 0 |
| Shell commands and edits | 23,962 | 23,787 |
| Shell replies | 69,100 | 17,111 |
| Check requests | 15 | 4 |
| Build and test feedback | 15,569 | 8,154 |
| Handoff, receipt and acknowledgment | 151 | 140 |

The automatic pass removes repeated material, formatting, the receipt
and the acknowledgment. The reviewer also excluded boilerplate, bulk,
replayed and irrelevant text. Another 46,154 tokens were uncertain.
For example, searches mixed generated code with edits. Some of these
replies could have helped with debugging. The retained count tests the
conservative eligibility rule. The visible count measures the exchange.
Neither measures provider billing or private reasoning.

Steps 8 and 9 used 8,612 input tokens to build a Java syntax tree converter.
The runner could transform many files without reading or writing every
line through the interface. This is why the historical size of the port
was a weak predictor of actual usage.

## A defect in development feedback

At step 48 the warm compiler rewrote both occurrences of `/src` in
`/src/src/test/kotlin/…`. It reported 82 existing inputs missing, including
the Kotlin regression. The runner switched to Java tests at step 53.
We cannot determine what it would have submitted with correct feedback.
The independent grade used a fresh compiler on the actual submission.

The original ledger excludes repeated diagnostics. Dropping the remaining
32 tokens on lines 46 and 47 of `48:out` would give 49,164 retained tokens.
We reproduced the path error separately. Remapping the root only made
the three Kotlin regression tests pass on the submitted library with
both a warm and a fresh compiler. A mixed Java and Kotlin check passed
all four cases each way. These checks did not change the submission.

## Revisions

The pilot used [the main revision](https://github.com/amichne/kast/commit/eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d)
with Kast 0.0.5696 installed. The source arm had no Kast commands.

| Record | Identifier |
| --- | --- |
| Starter commit | `265a0305b5483bedd4135599d9ec3f4e7a9e9539` |
| Frozen evaluator | `67aea0ca93babcac2b7e55e694ec52434025feec2c7711bee3829e3b28e54e10` |
| Event chain | `5d03e0a99eae1d022f45472896b68354437195e118a14d75ee7d1bcd9fb0dd2e` |
| Submitted patch | `29f0b318445096517b69edf9c1dca1abf115e7cd9dc4780db13eedbd28aee4c5` |
