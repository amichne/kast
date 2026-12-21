# Does Kast help on a release-sized change?

**No paired runs qualified at this scale.** The [independent reviews](agent-long-task-audit.md)
deferred the time-zone proposal and closed the interrupted formatting backport.
The [OkHttp submission](agent-okhttp-result.md) passed every active customer
case. It left 41 Java files and took 109,845 visible tokens. It fell short
of both the migration requirement and the threshold for comparison.
The [next seven candidates](agent-long-task-audit.md#seven-other-changes-december-21-utc)
went through independent review without any new assignments.

The user asked on December 21 to test a single, real assignment that
naturally takes hundreds of thousands of visible tokens, including tool
results. The first 180 completed [short repairs](agent-repair-plan.md)
averaged 12,504 visible tokens. Their relative setup cost can be large.
At the change in scope, 300 short assignments had started. Enrollment
stopped at round two of the extension issue. Keep submitted patches and
report the incomplete block separately. Do not enroll the remaining short
rounds, fresh repeats, alias, wording or independent short screens.
None of the short attempts count toward this study.

## Decide before launching any agents

1. Give this design and the upstream evidence to a separate reviewer.
   Record objections and dispositions. Require a second review of changes
   resolving blocking objections. No model pilot before clearance.
2. For each surviving task, establish the actual checkout, public development
   loop, immutable grader, negative controls, reference build, token counter
   and Kast behavior below. Freeze and hash them. Recheck any change before
   enrollment. The reviewer must see the runnable setup before a pilot.
3. Run a single **source-only Sol 6.2 low pilot** for that task. The pilot
   must naturally submit a substantive production change. Require a clean
   build on that submission, at least one meaningful new behavior passing
   and an independently verified failure on a different named behavior.
   Timeouts, interruptions, all-red stubs, missing submissions and build
   errors are ineligible.
   This selects work with room to improve. Pilot work never supplies the
   comparison baseline.
4. A task qualifies only if that one pilot uses at least **200,000 visible
   tokens** even after removing setup, repeated identical replies and
   polling. Check for bulk dumps, loops and irrelevant output. Exclude
   non-work from this additional threshold, preserve the original counts
   and publish the exclusions. A short or fully successful pilot ends the
   candidate. Never append a second issue, pad the prompt, retry for length,
   explain the target to a participant or give credit for a large budget.
5. Before any troop, have the reviewer inspect the pilot evidence, determine
   whether the exchange reflects substantive engineering at that scale and
   approve or reject proceeding. A rejected task stays in the pilot record.
   Apply the same gates to any replacement. Report no qualified comparison
   if the candidates do not meet the requirements.

## Work to evaluate

One runner owns one checkout, one acceptance contract and one submitted
change through investigation, implementation, integration, tests and handoff.
The first two candidates use the history of
[Kotlin/kotlinx-datetime](https://github.com/Kotlin/kotlinx-datetime).
The third uses [OkHttp](https://github.com/square/okhttp).
Never add their token counts to meet the threshold.

### A. The 0.9 time-zone rework (deferred)

The [0.9 release](https://github.com/Kotlin/kotlinx-datetime/blob/452b64d6f917daf19781031da7e6108fc618e237/CHANGELOG.md)
explicitly groups time-zone and transition handling as a rework. Start
at [292e7e0](https://github.com/Kotlin/kotlinx-datetime/tree/292e7e0ce510407ca6907f634731e84b104e51cc),
immediately before the first transition landing. Deliver the common and
JVM behavior for the system and bundled database consumers. Include
custom contexts and providers, fixed and regional offsets, daylight-saving
gaps and overlaps, explicit transition strategies, calendar arithmetic,
transition traversal, standard offsets and handling of packaged time-zone
data. Preserve documented compatibility and port the release examples.
One integration target must connect core and the bundled provider. Exclude
unrelated release work such as formatting fixes and native packaging.

**Deferred at review.** A narrower estimate comparing four files to their
pre-move versions reduces production additions from 32,831 to 26,444
tokens, or **12,443** with blank and comment-leading lines excluded. The
reusable transition tables and code cannot support a case for 200,000
tokens. The parent also lacks a bundled JVM target. No pilot or preparation
of this candidate. A future proposal would need an independent scale case,
a frozen database and JVM provider substrate, and an observable difference
between a packaged resource and a fallback to system rules.

### B. The 0.6 locale-independent format API (closed)

Start at [d58a4aa](https://github.com/Kotlin/kotlinx-datetime/tree/d58a4aacf7061b3e0d284ce62f8d03c17b50a293)
before the [formatting feature](https://github.com/Kotlin/kotlinx-datetime/pull/343).
Use the [released 0.6 contract](https://github.com/Kotlin/kotlinx-datetime/blob/bc8adee2b9e3659e8e1c38fc09f3a4a1bdf85276/CHANGELOG.md),
including its follow-up compatibility and parsing fixes. Deliver one
bidirectional formatting API. It must compose calendar, time, offset,
instant and component types, support Unicode patterns, alternatives,
fractional fields, predefined formats, error reporting and round trips
through the Kotlin builder representation. Existing consumers and release
examples must continue to work. Exclude unrelated serialization and native work.

The earlier development snapshot through 7a1d97e touched relatively
little old code. The release also includes [binary compatibility](https://github.com/Kotlin/kotlinx-datetime/commit/4e3de8f),
[adjacent number parsing](https://github.com/Kotlin/kotlinx-datetime/commit/e721269)
and [strict instants](https://github.com/Kotlin/kotlinx-datetime/commit/a100ce8).
The major work is new logic, with fewer existing callers to navigate than A.

### Why spend a pilot here?

The first audit reproduced **29,686** added production tokens excluding
blank and comment-leading lines in just the two new common format
directories. Across the initial 31 production files the corresponding
estimate was 32,360, with 59,779 including documentation. The runnable
reference needs one more date calculation constant. The 19 selected
release tests contained 32,525 added tokens after filtering. These tests,
the API and KDoc are available on demand. Count no supplied code as
participant implementation.

In the first ten complete short issues, the ten largest Sol source
patches by added text used at least 7.22 exchange tokens per token in
added lines, falling to 6.67 after removing the issue and assignment.
They were all successes on just four http4k tasks. Even the largest
patch added only 2,711 tokens. Transferring this ratio to a much larger
task is uncertain. B needs about 6.2 tokens of interaction per filtered
upstream production token. An alternate design or early failure could
use far less. A pilot would test this projection. The ceiling and the
size of a checkout or test suite cannot qualify an attempt.

Count o200k_base tokens per path in a zero-context diff without diff
markers. For the filtered estimate remove blank lines and lines starting
with a double slash, slash-star or star after leading whitespace. For
moves compare old and new blobs. Report additions separately from
existing code, assets supplied to participants and actual exchanges.

### C. Port the OkHttp core library to Kotlin (closed)

Preserve the contract of existing Java binaries and sources while giving
Kotlin users the documented new interface. Use 3.14.2 as the baseline and
4.0.0 as the compatibility reference for this single JVM library. See
[the task and checks](agent-okhttp-plan.md) for the exact scope, the
amount of work in several plausible approaches, and the failure cases.
See [the result](agent-okhttp-result.md) for the clean grade, accounting
and a development compiler issue. The interrupted backport remains closed.

## Execution and verification

Use isolated source trees without history, network or reference patches.
Keep the original multi-file repository available to search. Supply the
same issue, public API signatures, migration notes, release examples and
public tests to all arms. Do not supply the reference implementation. Pin
the JVM toolchain, build and dependency inputs. Disclose any build adaptation
and test selection. Do not claim support for platforms outside the JVM target.

Allow normal search, scripts, diffs, production edits, regression tests,
repeated compilation and focused or full test runs. Use a recorded command
interface and the same clipping rule in both arms. No small command or
two-check limit. Use a safety ceiling of 600,000 recorded tokens or four
hours of active session time per attempt. Check at action boundaries
and report any overshoot. Count tool runtime, with queue wait outside
the active clock and reported separately. Apply it identically and log any stop. Retain a timeout
as an assigned failure with its partial patch. Preserve the same participant
and filesystem across context compaction. If the harness cannot continue
the same session, disclose the interruption. Do not splice agents.

For B the adjusted parent retains its own regression suite. In the task
checkout substitute the release versions of InstantTest, UtcOffsetTest
and TimeZoneTest. The first requires instant seconds, rejects leap seconds
and 24:00, and replaces an internal formatter with the public equivalent.
The second narrows the default offset parser to ISO extended. The third
keeps New York assertions with constructed offsets. The old one-string JVM
entry points must still link for valid inputs. Compile an old consumer
once using the parent and a new consumer against each submission. Exercise
Unicode behavior with external inputs and outputs. Compile and run emitted
DSL instead of requiring particular implementation classes, spelling or
indentation. Check named behaviors separately where a missing declaration
could mask other successes.

Validate a passing parent regression suite, a failing task on the unchanged
parent, a passing reference, and at least one compiling but incorrect change
that fails a behavioral assertion. Check API compatibility with calling code.
Freeze the suite and skip inventory, fixtures and acceptance groups before
the pilot. Provide public behavior tests and keep extra edge cases private.
Grade from a clean tree with the submitted production diff and trusted tests.
Keep participant tests separate. Require new regression tests that compile,
run and pass on the submitted patch. They cannot replace any trusted test.
Reject edits to the grader or shortcuts around the contract. Record failure
to build, public failure, private failure, verified submission or unresolved
infrastructure separately. A verified repair needs all required checks,
including existing regressions and the expected test identities. Record
partial progress by requirement separately. Regrade the same submission
if infrastructure fails. Never treat an infrastructure error as a model loss.

## Matched comparisons after both gates

For each qualified task, run two fresh rounds on **Sol 6.2 low** and
**Luna 6 high**. In each round assign a source participant and a participant
with Kast access and a short request to use it for relevant navigation.
Keep search guidance, acceptance criteria, tools other than Kast and
feedback equal. Use only fresh sessions without inherited history. The exact order is
below. The two runs on each line may overlap, with distinct checkouts and
at most one active Kast index for this experiment. Keep paired build inputs
and caches identical. Never import an earlier agent's state.

| Round | First dispatch | Second dispatch |
| --- | --- | --- |
| 1a | Sol source | Luna Kast |
| 1b | Sol Kast | Luna source |
| 2a | Luna source | Sol Kast |
| 2b | Luna Kast | Sol source |

The runner IDs are `gpt-6.2-sol` with low effort and `gpt-6-luna` with high
effort. One pilot and eight comparison attempts could cost 5.4 million
recorded tokens or 36 participant-hours before action overruns. Check
capacity before enrollment. Pair within task, runner and
round. Publish all assignments, including non-use, errors, short exchanges
and failures. Never drop an attempt for being below 200,000 in the comparison.
Report the fraction at scale separately for each arm, the source median
and whether **both** fresh controls reached scale for each runner.
Separate verified attempts at scale from long failed attempts. If neither
runner verifies at scale, the exercise establishes no cost of completing
the task at that size.

Check current main and installed Kast before enrollment. Use a fresh working
copy per agent. Verify Kast can report a known caller and can observe edits,
including a changed caller and deletion. Record refreshes and failures.
Record the main revision and both installed and loaded versions before each
attempt. A change of build breaks a pair. If live updates cannot be
validated, stop for design review. No Kast call
is available in the source condition. Keep all protocol costs inside the
assigned group, even if an agent does not query. This tests the tool with
the request to use it. It cannot establish the effect of installation alone.

## Measurements and disclosure

Count the recorded task exchange using the harness command format and
exact visible reply after the harness clip. The outer tool and its hidden
definitions cannot be measured from that log. Record the initial
instructions, issue, tool listing and task-specific setup once, command
inputs including edit scripts, shell replies, Kast replies, build feedback
and handoff. Count setup again if reloaded. Count every help response
separately within Kast output. Record operation order, clipping, exit code,
retries, elapsed time, and exact checked and submitted patch digests.
Cross-check counts with a second implementation. Avoid duplicating polling
or measuring the grader as participant work. Hidden reasoning, hosting
instructions, provider overhead, context replay and billed usage are unknown.

Show the inclusive amount first. Also show the change after removing only
known setup and the fraction of the total it explains. Show where text
went by command category and by final outcome, including failures. Record
actual Kast queries and success independently from assignment. Compare
verified counts, paired changes by geometric mean, group totals and total
tokens per verified task, undefined when none pass. Report all grades
alongside partial progress, including how many cases were never reached.
Call out any improvements on both dimensions. Avoid pooled runner scores,
causal statements about individual queries or statistical claims from a
handful of tasks. These are exploratory development tasks.

### What counts toward 200,000

Use a second ledger with the same rules for every attempt. Retain the
inclusive ledger. Identify every excluded event or block and its token
count before making the decision.

* Exclude assignment, issue, tool listing, all of their reloads, polling,
  acknowledgments and wrapper status lines. Keep user-authored commands,
  edits, tests, meaningful diagnostic output and relevant file reads.
* Exclude identical repeated replies, command retries with no new work
  and repeated diagnostic blocks, after normalizing ephemeral paths,
  progress animation, timestamps and elapsed durations. Keep changed
  assertions and distinct error messages. Mark the first occurrence.
* Exclude unexamined bulk dumps, generated boilerplate, irrelevant text
  and loops with no useful new evidence. Have the reviewer check these
  decisions and adjudicate ambiguous blocks conservatively. A borderline
  result must still meet the threshold without disputed text.
* Report measured common setup and incremental Kast instructions in
  tokens. Show the remaining paired delta after those costs. Never infer a
  percentage of the difference attributable to unknown platform overhead.
  Report missing pairs and incomplete accounting. Include unresolved work
  in assignment and cost ledgers, with verification unknown.
