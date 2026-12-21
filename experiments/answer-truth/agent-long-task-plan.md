# Does Kast help on a release-sized change?

**Draft for independent audit. No new participants until review.**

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
   must make a substantive production change, compile the production code
   in at least one check and reach the behavioral tests. It must fall short
   on an independently verified requirement, without a build service error.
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

Use the public history of [Kotlin/kotlinx-datetime](https://github.com/Kotlin/kotlinx-datetime).
Backport one feature as a maintainer would. One runner owns one checkout,
one acceptance contract and one submitted change through investigation,
implementation, integration, tests and handoff. The two proposals are
independent. Never add their token counts to meet the threshold.

### A. The 0.9 time-zone rework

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

This spans an existing public API, old and new callers, the platform bridge,
a second artifact and a nontrivial test suite. The narrow planning inventory
counts 23 production and 12 test or example paths. Those paths start with
35,038 and 21,441 tokens respectively. Seven earlier rule and database
files add 10,329 tokens of potentially reusable implementation. The relevant
upstream files contain 32,831 added production tokens and 22,254 added
test tokens. Stripping blank and comment-leading additions leaves 16,980
and 19,335. We excluded an 11,886-token byte fixture, large deprecated
classes, unrelated parser changes and pure file moves.

### B. The 0.6 locale-independent format API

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
little old code. The release contract adds integration and edge cases.
The new implementation is the main source of work. In 31 production paths
and 19 test paths the release added 59,779 and 34,910 tokens respectively.
Excluding blank and comment-leading additions leaves 32,360 and 32,525.
We exclude samples unrelated to format builders from the estimate. This
task has more new code and less existing code to navigate than A.

### Why these might reach the target

Count per file on common and JVM source with `o200k_base`. Count added
lines from a no-context diff without diff markers. File counts include
documentation and declarations. Report a separate estimate excluding lines
starting with `//`, `/*` or `*` after whitespace. These counts describe
scope. They are neither a lower bound nor participant tokens.

In the first ten complete short issues, the ten largest Sol source patches
by added text used at least 7.2 exchange tokens per token in added lines.
A 200,000-token exchange would require roughly 6.1 and 3.3 tokens per
upstream production token on A and B respectively, or 11.8 and 6.2 using
the stricter lines. Those multiples can change substantially with scale,
code reuse and early failure. The expected work includes reading public
contracts and callers, writing the implementation and regression tests,
debugging compiler and test feedback, and checking dependent use sites.
The comparison with small repairs is only a plausibility check. The actual
pilot and independent review decide eligibility.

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
two-check limit. Use a safety ceiling of 600,000 visible tokens or four
hours per attempt. Apply it identically and log any stop. Retain a timeout
as an assigned failure with its partial patch. Preserve the same participant
and filesystem across context compaction. If the harness cannot continue
the same session, disclose the interruption. Do not splice agents.

Validate a passing parent regression suite, a failing task on the unchanged
parent, a passing reference, and at least one compiling but incorrect change
that fails a behavioral assertion. Check API compatibility with calling code.
Freeze the suite and skip inventory, fixtures and acceptance groups before
the pilot. Provide public behavior tests and keep extra edge cases private.
Grade from a clean tree with the submitted production diff and trusted tests.
Preserve participant tests separately and check them against the submission.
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
feedback equal. Start with source on Sol and Kast on Luna in round one.
Reverse in round two. Alternate runner order. Pair within task, runner and
round. Publish all assignments, including non-use, errors, short exchanges
and failures. Never drop an attempt for being below 200,000 in the comparison.
Report the fraction at scale separately for each arm, the source median
and whether the fresh controls reproduced the scale.

Check current main and installed Kast before enrollment. Use a fresh working
copy per agent. Verify Kast can report a known caller and can observe edits,
including a changed caller and deletion. Record refreshes and failures.
If live updates cannot be validated, stop for design review. No Kast call
is available in the source condition. Keep all protocol costs inside the
assigned group, even if an agent does not query. This tests the tool with
the request to use it. It cannot establish the effect of installation alone.

## Measurements and disclosure

Measure the actual visible task exchange after clipping. Record the initial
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
