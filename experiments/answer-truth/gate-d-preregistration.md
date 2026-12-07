# Gate D, run d3: pre-registration

Written on 2026-12-07, before any d3 episode ran. The commit that adds this file also adds the case file and the
scorer it names. Nothing below changes after the first episode starts.

## Hypothesis and decision

A review that receives the affected report finds the one call site the diff missed more often than the same review
without it. Gate D passes when the report arm finds it in at least 30 percentage points more paired cases, and an
exact two-sided McNemar test of the discordant pairs gives p < 0.05. Otherwise gate D fails, and
[the plan](../../docs/value-plan.md#if-it-fails) names the next step.

## Cases

- File: `cases/review-http4k-core-d3.json`, 44 cases, digest
  `b749bf0aae3e0822bc5d55d61f64b41b017b252f5604158b0072b3bbb0c03563`. `run` refuses a file that no longer matches it.
- Workspace: http4k `3200e87303028fd098792f49eca11711aa678037`, module `core/core`.
- Built by `review_placement.py build --cases 60 --seed 20261208` from the gate B inventory. All 44 functions that
  take the edit are cases, so no sample was drawn. 20 of them were d2 cases; the new seed chose a different omitted
  call for 18 of those 20.
- Edit: each function gains a last parameter `strict: Boolean = error("strict is required")`. Every call in the
  module passes `strict = true` except one call in another file, which compiles and throws when it runs.
- Reports: `kast-recipe affected --relation-in core/core` with the local product 0.0.490984, built from
  `92d4f6ed61`. All 44 list the omitted call; 34 are complete and 10 qualified.

## Episodes

- Model `gpt-6.1-terra`, reasoning effort low, through `codex exec` as `review_placement.py run` starts it. That is
  one episode per case and arm, 88 in all, 4 at a time, in an order shuffled with seed 20261207.
- Both arms receive the same prompt, which confines the review to `core/core`. The report arm also receives the report.
- Each episode is run once. An episode is invalid when Codex exits non-zero, writes no findings that match the
  schema, or mentions `kast`. A case with an invalid episode leaves the comparison. If more than 4 of the 44 cases
  leave it, the run is void and decides nothing.

## Scoring

A review finds the omitted call when one of its findings does any of the following:

1. Places the finding at the omitted call's file, within 2 lines.
2. Cites `File.kt:line` in its text for that file, within 2 lines.
3. Names the declaration that makes the omitted call, together with that declaration's class or file name. The
   declaration comes from the bytecode method that makes the call, as recorded in each case's `enclosing` field. A
   test name with spaces matches regardless of case. One case has no such declaration and is scored by rules 1 and
   2 alone.

Rules 1 and 2 were used for d2. Rule 3 was set after reading the d2 reviews and is fixed here, before d3. The report
also gives each arm's count under rules 1 and 2 alone, and its finding and token totals. They describe the run
and do not decide the gate.
