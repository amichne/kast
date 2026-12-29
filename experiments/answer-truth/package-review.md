# Can an agent deliver a complete review of ten API changes?

## Plan recorded before the screen, 29 December 2026

A team wants to change ten functions in one package without changing their signatures.
The build will keep passing even if a reviewer misses a call. The agent must leave a file
with every direct call line for each function. It can use scripts and write the answer directly to disk.
For example, two overloads of `map` in two different lens classes need their own lists.

### Cases and expected answers

Use the [http4k](cases/compiler-http4k-core.json) and [Konsist](cases/compiler-konsist-lib.json)
compiler keys. Both the revision and the source digest must match before selecting cases.
The scope is the module, including all source sets in [the existing task](name_frequency.py).
Count a distinct path and line once per target. Exclude imports, references and other overloads.
The [selector](package_review.py) uses no Kast result.

1. Group non-override functions with callers by source directory. Leave out the four delegated
   `assertArchitecture` overloads that made [the previous study](name-frequency-konsist.md#results-of-the-second-run) ambiguous.
2. Take the functions with the most call lines until the batch exceeds 56.
   Fill the remaining slots with functions whose names occur on the most unrelated lines.
   Break ties by declaration ID. Repeat without replacement until no ten functions reach the minimum.
3. Keep all 18 resulting batches. There are 12 in http4k and 6 in Konsist.
   The 180 declarations account for 2,667 (declaration, path, line) combinations.
   A batch has 57 to 580. Some names and caller files recur across batches.

### Admission

Use fresh Codex `gpt-6.2-sol` sessions at low effort. Screen one third of each project with source only.
Order by SHA-256 of `review-20261229:` followed by the case ID and take the first third.
This selects `http4k-core-2`, `http4k-core-4`, `http4k-lens-1`, `http4k-routing-2`,
`konsist-container-1` and `konsist-util-1`. Start with a single source session.
If no case fails, reject the family. Otherwise apply the [admission rule](corpus.md#admit-a-task).
At least two misses in six are needed to fit the optimistic minimum of six divided by the miss rate into 18 cases.

Discard the screen. Run a short fresh pair on `http4k-lens-1` to check the handoff and timing.
Discard the tracer too. Run both arms from scratch on the **whole family** for the comparison.
Run one episode per arm per case. Alternate which arm goes first in catalog order within each project,
starting with source. Keep the results for cases with few namesakes as well as the hard ones.

### What changes

Both arms have the same module source, tools, writable scratch space, instructions and `changes.tsv`.
The Kast arm also gets the ten original `kast uses --json` replies and a short explanation of their fields.
The declared file, name, line and module determine each query. Keep partial answers visible.
This tests handing the agent a report before review. It cannot tell us whether the agent would choose to run Kast.
A script can extract a correct answer from complete reports. That is the mechanism under test.

Each agent starts with no prior turns and runs commands through a separate Linux shell with Bubblewrap.
The shell has no network, build outputs, installed Kast, history, answer key or access to another episode.
The agent is instructed to use only that shell. Record one command per shell invocation, including pipelines and scripts.
Allow 25 minutes per session. A timeout or missing answer fails. A broken runner or changed workspace invalidates the
session and requires a fresh run. Keep those events separate. No cap is imposed on search results by the experiment.

### Measures

- **Primary** is an exact batch. All ten lists must agree with the compiler. Use the exact two-sided
  McNemar test on the paired batches at 0.05. The case is the unit. Show the discordant counts.
- **Guardrails** are batches with all lists exact and called complete, wrong lists marked complete,
  and counts of missing and extra lines. Promptfoo grades the submitted file with the same assertion in both arms.
- **Work** includes the number of shell invocations, bytes returned by commands and elapsed time from
  opening the task through submission. Measure the time to produce the reports and to prepare the cold workspace separately.
  Include the ten queries in a second time comparison. Show the cases that both arms got right.
- Report total session tokens and list-price dollars only with provider receipts. Shell bytes and wall time
  cannot establish a saving in tokens or money. Keep [earlier measured costs](productivity.md) separate.
