---
type: Engineering Guide
title: "Closed-flow policy"
description: "Read before changing a row of the baseline or repairing a closed-flow finding."
resource: "repo://config/closed-flow"
tags: [kast, navigation]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: config/closed-flow/baseline.tsv
  - path: build-logic/src/main/kotlin/conventions/closedflow/OpenFlow.kt
  - path: build-logic/src/main/kotlin/conventions/closedflow/StateMeaning.kt
---

# Closed-flow policy

## Scope

Run `mise run closed-flow`. Root `check` and `productBuildGate` require the same task, `verifyClosedFlow`.
A function, a lambda and an expression must each be one closed value. [OpenFlow.kt](../../build-logic/src/main/kotlin/conventions/closedflow/OpenFlow.kt) names each rejected form and its repair.

## Baseline

Each row of `baseline.tsv` holds a file, a form and the exact count of that form, separated by tabs.

- Do not add or raise a row for new code. Repair the code.
- After a repair, write the lower count that the report gives, or delete the row.
- For a moved or renamed file, change the path in its rows.
- No comment or annotation suppresses a finding.
- A change that repairs one occurrence and adds another keeps the count and passes. Look for this in review.

## Repairs

- Return an outcome that names why a value is absent. `null`, a constant, `Unit`, an empty string and an empty collection give no reason.
- When no caller needs a result, as for a fluent `append`, mark the function with `@IgnorableReturnValue`.
- Name each suppressed rule in a plain literal.
- Never give a definite answer in a fallback: after `?:`, or in an `else` that runs because no test succeeded. Write a branch for the evidence, and give the doubt or a refusal in the fallback.
- When the absent value is itself the evidence, name it: `when (process) { null -> Exited; else -> observe(process) }`.
- When a doubt has a name that is not in [StateMeaning.kt](../../build-logic/src/main/kotlin/conventions/closedflow/StateMeaning.kt), add the word there.

The task reads syntax and resolves no types. A pass does not prove that a value from a variable, a function, a `catch` or `getOrElse` keeps its doubt.
