# Choosing tests from a Kotlin change

Locked on 20 December 2026 before any participant saw a task. The navigation and migration work
in http4k asked about direct callers. This study asks for a prediction about **test execution**
on a different project. A test can exercise a method through helpers, miss it despite a reference
or catch its exception.

## Tasks

Use Kast's own `:relation:contract` module on main at
`eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d`. For each target, suppose the exact function throws
an `AssertionError` on entry. Select all and only Kotlin test files in the module containing tests
that fail as a result. Select the test file, even if the actual call is in a helper. Empty sets count.
The participant gets the clean source, the location and the question, without a candidate list.

The [20 targets](agent-navigation/selection-targets.tsv) come from a text screen. Take one function
per distinct name. Require a one-line Kotlin function header in main with an explicit return type and
an opening brace for the body. Require at least three occurrences of the name immediately followed
by an opening parenthesis in test sources, including non-calls. Break ties by the lowest SHA-256 of
`select-20261220/` plus the repository-relative `path:line:name`. Order tasks by the same hash
of the name. Keep all qualifying names regardless of static lookup quality or test coverage.

## Evidence

Run the entire module test task on the untouched revision. In a separate checkout, insert a guarded
throw inside each selected declaration. Run with every switch off, then each switch alone. Run each
target twice and compare individual test case outcomes. No skipped or missing tests. Require clean
controls and matching outcomes across repeats. Investigate failures without a matching exception
before scoring. Map the failing test classes from JUnit XML to their declaring Kotlin files. Never
use a Kast answer as an expected test set.

## Comparison

* Run one fresh session per target, arm and runner. Use Sol 6.2 low and Luna 6 high. Alternate which
  arm starts first across targets and reverse that order between runners. Aim for four minutes per
  participant. Do not cap tool output or replace bad answers.
* Compare source tools alone with those same tools plus optional Kast and a usage example. Both arms
  get identical advice about indirect calls and runtime execution. No test runs, builds, source edits,
  history, network or other agents. Keep everyone in the assigned arm.
* The primary outcome is an exact file set for one change. Compare paired wins with a two-sided exact
  McNemar test, reporting Holm adjustment across the two runners. Count omitted and unnecessary files,
  changes with at least one failing file selected, Kast use, inspections and returned text separately.
  Count inspection output with the same tokenizer and exclusions as [blind review](agent-review-plan.md).
* Treat this as a separate development experiment. Never pool it with the earlier work. The cases can
  share files and call paths. One deliberately thrown exception is not a representative defect.

### File sizes and failing tests

Added after qualifying the changes, before the first participant. The 20 first runs had 578
failing tests in total. Also describe how many of those individual failures fall inside the
submitted files and how many test executions those files contain. Count one execution for
each distinct JUnit case in a selected file, per change. Count a repeated filename once and
give unknown or nonexistent files no executions. Keep strict errors in the primary score.
The full suite would run 10,800 tests across the 20 changes and catch all 578 failures.
These are projections from complete suite runs. They assume selecting a subset does not
change behavior. They do not measure time, and the largest changes can dominate the totals.

### Two retrieval comparisons

Also specified before the first submission, after qualifying the cases. After the participant runs,
score two mechanical ways to pick tests on the same clean checkout. They give context on what
reasoning about indirect execution can add. Neither is an agent arm or part of the paired tests.

* For text, take every Kotlin file under the module's `src/test` containing the function name at
  a word boundary immediately followed by `(`. Use the same text rule as the initial case screen.
* For Kast, run one `kast uses` query at the specified name, file and line within the module.
  Take the Kotlin files in `src/test` containing the returned uses. Do not expand through callers.
  Record completeness. Treat an incomplete or unavailable answer as unknown with zero exact credit,
  even on empty cases. Use the same 180-second command timeout as the agent interface.
* Keep helper-only files in either result, without consulting the JUnit map to improve a guess.
  Apply the same file scoring and test projections. Record these comparisons separately from the
  80 agent sessions. No participant receives these lists.

## Following fixture construction

Exploratory repeat defined during the first study, after eight complete groups and before any repeat.
On `select07` eight files missed by Luna in the Kast arm accounted for 39 failing tests.
Every one of those traces included a shared fixture constructor. A direct reference can lead to
a helper, which can run while constructing fixtures for several other tests.

Take **every** change with at least five failing files according to the previously fixed JUnit
table, in its original order. This selects 06, 07, 09, 14, 16 and 20. No selection uses a Kast
answer, a model's grade or a particular test name. These are unusually broad changes. There are
no cases with zero failures in this subset. Do not tell participants about the filter.

Run four fresh participants per change with the original prompts plus this advice for both arms.

> Check shared setup as well as test bodies. Trace calls through helpers, property initializers and
> fixture constructors to the tests that instantiate them. Follow those paths until you can account
> for the test files, then check for unrelated matches.

Use separate `selectF` identifiers. Start with source for Sol and Kast for Luna, then alternate
across the six. Keep the tool example, optional use, checkout, time target and strict scoring.
Give a timing reminder to wrap up at about 6 minutes 45 seconds if a session is still going.
Keep the first submission. Compare each runner and arm on this subset with and without the new
advice, including exact sets, missed and extra files, projected failures covered, tests selected,
tool use and output tokens. The comparison is descriptive. It uses the same cases twice, different
agents and a shared warm Host. The guidance was designed after looking at a miss. Do not pool repeats,
run a new significance test or choose the best pass per change.
