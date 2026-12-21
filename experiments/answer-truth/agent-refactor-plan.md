# Two renames with feedback from the build

The [second review](agent-replication.md) asked agents to correct proposals without compiler
feedback. We now want to know whether a developer with a real build still benefits from Kast.
This plan follows a source-only feasibility screen on 20 December 2026. It precedes qualification
builds, direct Kast queries for these pairs and all participants in this stage.

## Tasks

Use the same pinned Kast module and compiler evidence as the [second review](agent-replication-plan.md).
Exclude every declaration assigned in that review. Names and files can recur. Each task renames
two different functions of the same name, one with suffix `ForA`, the other with suffix `ForB`.
Agents supply every call and callable reference to change. They get no proposed sites.

* Keep declarations with two to 24 distinct lines of calls and callable references combined.
  Require exactly one editable occurrence on each such line. Match the name followed by an opening
  parenthesis with optional intervening whitespace, excluding a function header, or a callable
  reference with `::`. Require the two sets of lines to be disjoint and span at least three files.
* For each name take one eligible pair. In compiler table order, rank each pair by SHA-256 of
  `edit-check-20261220/ID1/ID2` and use the lowest value. Preserve name order by first eligible
  declaration in the source inventory. The screen gave 18 pairs. Every Kotlin basename in this
  module is unique. Accept just the basename and line to reduce path transcription errors.
* Verify all reference patches before the first participant. They must compile and pass the same
  540 tests as the unchanged module. Also try the first task with one call left unchanged.
  Investigate discrepancies before collecting sessions. Publish any ineligible pairs and why.
  Do not select on a tool's response or on a participant's performance.

## Procedure

Use the [session interface](agent-navigation.md#regrade-and-repeat) on a clean checkout. The two
arms get the same source tools, task, editor, and build feedback. The Kast arm also gets optional
Kast and a short example for looking up an exact declaration. Start one fresh Sol 6.2 low and
one fresh Luna 6 high session per arm per task. Alternate arm order by task, starting with source
for Sol and Kast for Luna. Use the verified current main installation and record both revisions.
The target remains at `eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d`.

The editor always renames both declarations. It only changes other lines the agent supplies.
A candidate maps labels A and B to distinct file and line pairs within each set. A dash means no
lines. Reject a missing location, an ambiguous occurrence or conflicting assignments. Submit one
candidate with `look check`. An applicable candidate receives a real Kotlin compile and
`:relation:contract:test` result. Use a separate, clean grader checkout, check identical
diffs by SHA-256 and reuse the result for identical patches. The participant only sees a brief
success, editor problem, or a bounded excerpt of compiler or test failures. No answer key or
corrected patch is given. After a failure give the agent one chance to inspect source and send
a complete replacement via `look submit`. A passing check is final. If a participant stops after
a failure, keep that attempt. Do not turn a failed build service into a participant failure.
Allow four minutes for the initial attempt and two more for a revision, excluding time waiting
for Gradle. These are targets, with no inspection limit.

## Analysis

The primary outcome is **a verified migration after feedback**. The patch must match the intended
change, compile and pass the original 540 tests. Also record first-pass verified migrations,
repairs after failure, final editor or build errors and any green but unintended patches.
Check the exact identities of all changed calls and references against the compiler, including
calls inside the declaration files. Use paired wins, losses and ties per runner and a two-sided
exact McNemar test on final success, adjusted across the two runners with Holm. Do not pool
first and final passes, trials, names or runners.

Count inspection commands, semantic attempts, and `o200k_base` tokens in inspection responses up to
the first submission and in total. Record editor and build feedback separately. Keep participants
who skip optional Kast. This is a controlled two-rename task with a line editor in a single module.
It cannot estimate billing, general repair success or wall time. Reuse of builds precludes
latency comparisons.

## Editor correction before the first session

On 20 December, the first 11 reference edits passed, but the twelfth failed. Renaming
`ValueCallbackInputFailure.canonicalProjection` left the implicit receiver label
`this@canonicalProjection` unresolved at `ValueCallbackInputFailure.kt:89`. That label
is part of the declaration's implementation. It is neither a call nor a callable reference.
The failed control produced SHA-256
`edf2ba826c1f32d5c1861c9990ebe3fa8c7652091123d55c2de90592e407bb40`.

The common editor now updates a receiver label used as the subject of a `when` on the
first line of a function body. This covers the one such label in the selected declarations.
The instructions tell both groups that the editor handles these labels. Agents still supply
all calls and callable references. Recheck all 18 controls under this rule before inviting
participants, reusing only byte-identical diffs. Keep the same declarations, order, primary
outcome and analysis. No agent had seen any task in this stage when the editor changed.
