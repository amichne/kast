# Replicate the labelled caller review in a second project

Written on 20 December 2026, after the [http4k comparison](agent-review.md) and a five-call
Kotlin compiler smoke test, before compiling this inventory or launching any replication agent.
The cleaned-up prompt in http4k followed an ambiguous original. Use the labelled prompt from the
start on a different codebase. The new study has its own answers and analysis. Keep all earlier
results, including the [test selection study](agent-selection-plan.md), separate.

## Compiler inventory

Use Kotlin main and test sources in Kast's own `:relation:contract` module at
`eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d`. Screen the production sources for declarations
beginning on a single line with optional visibility, inline, suspend, final, open or tailrec
modifiers, `fun`, an optional simple receiver and a word name followed immediately by `(`.
Omit the 20 function names from the test selection study. Keep names with at least two matching
production declarations. Do not select on Kast results.

In a separate checkout, mark each eligible declaration with a different deprecation message on
the header line. Compile main and test using the pinned Gradle build, with Kotlin incremental
compilation and the build cache off for the two compiler tasks. Record the file and line of every
marked warning. Classify imports and callable references using the compiler column and the actual
annotated source. Exclude them from direct calls, following the [http4k oracle](compiler-oracle.md).
Require the marked calls from one full build to match the union of two builds, each marking
alternating declarations in sorted path, line and name order. Resolve any discrepancy before
running participants. Keep unmarked answers separate from an observed zero.

## Proposals

Use the [same ranking and proposal rules](agent-review-plan.md#selection). For each name choose
one declaration with two to 24 different call lines, and at least one other line calling a different
marked declaration of the same name. Use the same `review-20261220` hash scheme, with new
repository-relative target IDs. If the number of names is odd, reserve the last in presentation
order before constructing substitutions. Split the rest equally between correct lists and lists
with one missing line and one unrelated caller. Include all complete two-list packets. Freeze
the compiler table, packet order and prompts before the first reply.

## Participants and analysis

* Run one fresh session per packet and arm for Sol 6.2 low and Luna 6 high. Alternate start
  order, using source first on the first Sol packet and Kast first on the first Luna packet.
  Keep the four-minute aim, a timing reminder at about six minutes 45 seconds, no output cap,
  first submissions and the same optional Kast example. Change only the project and scope
  in the labelled task. Agents can choose any allowed inspections. Do not supply Kast answers.
* The primary outcome is a packet with **both lists corrected exactly**, including no changes
  to valid plans. Apply the same strict submission rules and two-sided exact McNemar test as in
  http4k. Adjust across the two runners using Holm. Report wins, losses and ties even when
  discordant pairs are scarce. Never combine projects, runners or repeated trials.
* Also report exact lists, faulty lists fixed, false alarms, lookup attempts and successes,
  inspections and returned `o200k_base` tokens under the [same exclusions](agent-review-plan.md#procedure).
  Record a sensitivity check including the prompt and submission. Keep sessions that did not
  use the tool in the assigned arm. Do not infer cost or latency.
* This is a new sample of the same kind of synthetic migration plan. Both projects are
  Kotlin repositories with shared files within each sample. Neither source nor compiler access
  in this task establishes how many real repairs a runner can complete.

## What would happen if the editor applied each review?

Secondary engineering check added after inspecting the first compiler inventory but **before the
first participant**. It does not affect selection, corrections or the paired tests. The candidate
lists cover 68 declarations with 320 compiler calls on 319 distinct target and line pairs. A
simple edit to a call token on a chosen line works for every proposed and expected location.

* In a disposable copy of the module append `ForMigration` to the 68 declaration names and to
  their calls on the chosen lines. Edit tokens followed by an opening parenthesis, leaving
  property names and other function headers alone. Rename both calls if they share a line.
  The prompt excludes callable references. Supply the same seven `::` edits from the compiler
  to every patch, independent of the submitted corrections.
* Run two controls. Use every reference list and use every unreviewed proposal. Require the
  reference to compile and pass all 540 original JUnit tests. Investigate if it does not.
* To assess one packet, keep the other 66 lists correct. Toggle membership for the locations
  in the participant's answer to each of the two proposals. Do not repair or complete it using
  a compiler answer. An unknown or unapplicable correction has no passing patch. Preserve
  strict formatting errors in the original grade even if the submitted set can be applied.
* Apply once per distinct patch. Run `:relation:contract:test` with a fresh test execution.
  Retain the source diff digest, compile diagnostic or test counts and a mapping from every
  session to its patch. Identical diffs can share a build. Treat infrastructure errors as
  missing evidence until resolved. Count compilation and all tests passing separately from
  exact corrections. This scoped check cannot establish API compatibility in other modules.
