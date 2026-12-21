# Review decisions for the long-task study

**No task has qualified for comparison.** A service interruption ended
the formatting pilot without a submission. The [third review](#third-review-december-21-utc)
closed that candidate. An [OkHttp pilot](agent-okhttp-result.md) finished
with a partial port. The [post-submission review](#okhttp-submission-review-december-21-utc)
closed the migration with no comparison. The
[next screen](#seven-other-changes-december-21-utc) reviewed seven real
changes without dispatching a participant.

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

## OkHttp design review, December 21 UTC

The reviewer cleared technical preparation only. The initial proposal
had SHA-256 `1fda24af006b96e9b6a58230e6d91fc9261d871a14e5745a96b5be7ef43e2ca5`.
[The revised task](agent-okhttp-plan.md) records what changed.

| Reviewer concern | Check before enrollment |
| --- | --- |
| The first estimate included large fixed tables and an Android adapter. | Recount the actual starter and an adjusted reference, deduplicate, show compact and scripted estimates, and inspect intermediate changes in the release history. |
| Upstream compared against 3.14.1. The guide covers other artifacts. | Generate the public JVM contract from 3.14.2, exclude unpublished implementations such as RealCall, identify the final accessors and constrain the brief to core. |
| Internal names can reject valid ports. Compile-only examples do not test behavior. | Compile callers externally, run old binaries and new Kotlin clients separately, and demonstrate a passing patch with different internal names and logic. |
| A façade could appear to work on a few value objects. | Require all production sources in Kotlin, review the actual implementation and exercise loopback protocols and error paths, including a hidden case that a public-only implementation misses. |
| Kast starts on Java sources. A slow or stale index could invalidate the comparison. | Use the installed main release on the actual checkout and verify a known caller, edits, language transition, deletion and restoration. Time the development loop and rehearse loss of service. |

The starter commit was `265a0305b5483bedd4135599d9ec3f4e7a9e9539`.
Rebuilding it reproduced all 52 customer class files and both Java drivers
byte for byte. The canonical evaluator manifest hashed to
`67aea0ca93babcac2b7e55e694ec52434025feec2c7711bee3829e3b28e54e10`.

On [eb0d30c4c](https://github.com/amichne/kast/commit/eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d)
both installed and loaded Kast reported 0.0.5696. The first cold request
failed during launch after 89 seconds. The Host continued to initialize.
The next request took 838 seconds. With the index ready, all eight live
checks passed on their first query. The first stop timed out. A second stop
succeeded. The practice exchange through the participant interface resolved
the old Java caller at line 262 of RetryAndFollowUpInterceptor. It rejected
an attempt to override the workspace. Source sessions could run the same
shell searches, and their request for the query was rejected.

These are technical checks. The setup and cold import timings belong in
the deployment record. They do not enter the participant exchange.

## OkHttp runnable review, December 21 UTC

**One fresh Sol 6.2 low pilot with source alone was approved.** The reviewer
verified the frozen manifest, Git objects and customer case inventories.
They reproduced the point of divergence, 178 changes on the integration
branch and three files changed on the maintenance branch. They checked
the scenario arithmetic and concluded that a close port was plausible.
The evidence does not establish that it needs 200,000 tokens.

The reviewer considered the compile budget demanding. The first full build
of the 99-file example on a fresh compiler after warming the parent took
488.596 seconds. Ten builds at that rate would leave 9,514 seconds for
other activity. The follow-up build after a single edit took 279.747 seconds.

The decision requires checking current main, the installed and loaded release,
the manifest, checkout, compiler, token counter and available capacity.
Use a fresh participant with only the generated assignment and no size hint.
Do not continue an interrupted attempt. Preserve all exclusions for review.

The reviewer withheld approval for paired runs. Any later decision must
inspect the exact submitted patch, new passing and failing behaviors,
complete test inventory and use of the recorded tools. Investigate possible
network timing failures and count only undisputed work. Recheck live edits,
the editor and compiler differences, cold startup and capacity before any
comparison.

## OkHttp submission review, December 21 UTC

**Stop.** The independent reviewer verified the frozen evaluator, the
assignment, the 64 recorded actions and the reconstructed patch. Both
tokenizers agreed on all 130 parts. The reviewer reproduced each of the
[four totals](agent-okhttp-result.md#how-much-text-did-the-runner-exchange)
and checked the clean grade against individual test records.

Three findings each preclude a comparison.

1. The full exchange fell 90,155 tokens below the threshold even before
   any exclusions.
2. The submitted code left 41 Java sources byte-for-byte intact.
3. All active consumer tests passed. No failing new behavior identifies
   headroom in this sample.

The reviewer also identified a path error in the development compiler.
Removing the remaining 32 tokens of the false diagnostic cannot change
the decision. Preserve the original ledger, show the sensitivity calculation
and require a new frozen evaluator before future use.

Rendering the same setup with the extra Kast command cost 1,092 tokens
against the pilot's 1,048. This template check ran without a participant.
It corroborates the 44-token difference in the earlier rehearsal.

For any future proposal, measure the work remaining after a feasible
scripted change. Show how a compact implementation and selective reading
would affect that estimate. Require consequential new behavior, checks
that reject a partially working solution, a feasible development loop
and a fresh independent review. A large historical diff alone provided
little evidence about the size of the agent's exchange.

## Seven other changes, December 21 UTC

**Hold all seven.** The independent reviewer checked the 14 source trees,
2,170 changed Kotlin paths, the three Kast parent revisions and eight
measurement controls. They reproduced all 136 production records for the
snapshot change. These are counts of historical source text. No participant
received any of these tasks.

| Change | Added production tokens | After the four-line filter | Reason to hold |
| --- | ---: | ---: | --- |
| [Apollo compiler](https://github.com/apollographql/apollo-kotlin/pull/2701) | 33,536 | 15,631 | Examples and tests add 158,135 tokens, including generated output. |
| [Exposed R2DBC DAO](https://github.com/JetBrains/Exposed/pull/2831) | 27,256 | 17,065 | The existing JDBC implementation offers a starting point. |
| [Ktor I/O](https://github.com/ktorio/ktor/pull/4032) | 16,791 | 14,601 | Deleting 101,182 tokens does not require reading each line. |
| [Okio file system](https://github.com/lysine-dev/okio/compare/parent-2.10.0...parent-3.0.0) | 40,224 | 18,353 | The release includes reused code and other features. |
| [Kast IDE reads](https://github.com/amichne/kast/pull/641) | 73,813 | 57,773 | Over half a million added tokens sit outside production and tests, largely in build logic. |
| [Kast snapshots](https://github.com/amichne/kast/pull/633) | 119,503 | 84,477 | The historical acceptance test requires an Apple silicon Mac. |
| [Kast native protocol](https://github.com/amichne/kast/pull/609) | 152,756 | 118,054 | A narrower route through the verified declaration addition changes the estimate substantially. |

The [source pins](agent-navigation/long-sources.tsv) identify both sides of
each comparison. The [totals](agent-navigation/long-screen.tsv) separate
the production scope from tests, examples and other files. We counted
JVM and shared Kotlin sources for Ktor and Okio, including the fake file
system. The other scopes cover Apollo's compiler, Exposed production
modules and Kast production modules outside build logic. A first pass
misclassified `ByteString.kt` as a test. Checking directories instead
of filenames fixed that error before review.

For each path, compare lines with Python SequenceMatcher and autojunk
disabled. Exclude blank lines and lines beginning with a comment marker.
For the filtered columns also omit imports, package lines and lines without
a word character. Count each added line once unless it belongs to a matching
window of consecutive code lines in the original production tree or an
earlier window in the additions. Collapse whitespace for matching. Normalize
R2DBC to JDBC and remove `suspend` for Exposed. Replace Ktor's
`ByteReadPacket` and `BytePacketBuilder` with `Source` and `Sink`.
Encode the original retained text per file with `o200k_base`.
Three- and eight-line windows give the same screening decision.

### How much would a participant read and write?

The [reading scenarios](agent-navigation/long-routes.tsv) challenge the
two largest estimates. They do not bound the cost of a real attempt.
An agent can read selectively. Testing and debugging could add more work.

For [snapshots](https://github.com/amichne/kast/blob/c83c13d8edd93a13f1574480566b02d664627640/kast-clean-slate-plan.md#installed-system-acceptance),
the installed tool must build a graph, reuse it across a restart, reject
stale results and observe new callers after rebuilding. Reading the code in
all 62 changed parent files and 57 additional files defining explicitly
imported types would cost 68,360 and 48,168 tokens. Writing all the
filtered additions brings the sum to 201,005. Trimming the selected lines
alone gives 182,838. This host runs Linux. The historical
[installer](https://github.com/amichne/kast/blob/c83c13d8edd93a13f1574480566b02d664627640/install.sh#L222-L226)
requires macOS on Apple silicon and the launcher uses `launchctl`.

For the native protocol, the reviewer found that our first reading of
the seven-milestone roadmap overstated what landed. The
[parent](https://github.com/amichne/kast/blob/60ca538fd00d6c75c4c40140ec719bc531c9651e/cli-rs/src/agent/core/dispatch/addition.rs#L40)
already provided a declaration preview. The change modules and paths
containing `AddDeclaration` account for 59,681 filtered Kotlin tokens.
Add 5,215 Rust source tokens and read the old matching Rust files
(46,464) and Kotlin files (41,190). That gives 152,550, rising to 165,583
when the Kotlin search includes additional proof and authority names.
Those totals include 130 tokens in a top-level Rust file that the first
glob missed. The Rust count excludes comments and punctuation-only lines
without applying the Kotlin copy filter.

Before proposing another pilot, show how a compact solution would still
require substantial integration work. Verify the real installed workflow
on a supported platform and time the edit and test loop. Submit the runnable
setup for independent review before assigning work.
