# Closed-flow policy

Run `mise run closed-flow`. Root `check` and `productBuildGate` require the same task, `verifyClosedFlow`.

A function, a lambda, and an expression must each be one closed value.
A reader can then move or extract it without a change of control flow, and a failure keeps its reason.

## Rejected forms

| Form | Example | Repair |
| --- | --- | --- |
| `ESCAPES_CLOSURE` | `items.forEach { it ?: return Absent }` | Give the lambda a result, and decide outside it. |
| `NESTED_IN_EXPRESSION` | `Ok(parse(raw ?: return Absent))` | Bind the value first, or combine the outcomes. |
| `DISCARDS_REASON` | `val x = find(name) ?: return null` | Return an outcome that names why the value is absent. |
| `ERASES_OUTCOME` | `fun <T> Refinement<T, *>.valueOrNull(): T?` | Keep the outcome. |
| `DROPS_OUTCOME` | `val _ = store.publish(plan)` | Handle each case of the result. |
| `ASSUMES_TYPE` | `val service = lookup(key) as Service` | Carry the type, or test it with `is` or `as?`. |
| `CLAIMS_CERTAINTY` | `owner?.let(::Classes) ?: NoMembers` | Give `Unproven` or a refusal there, and name the evidence for `NoMembers`. |
| `HIDES_RULES` | `@Suppress("all")` | Name each rule in a plain literal. |

`DISCARDS_REASON` applies to a binding or an assignment.
A constant, `Unit`, an empty string, an empty collection, and no value all count as no reason.

`DROPS_OUTCOME` completes a compiler rule. The compiler rejects a call that ignores its result, and accepts `val _ =`.
When no caller needs the result, as for a fluent `append`, mark the function with `@IgnorableReturnValue` instead.

`HIDES_RULES` completes the `Detekt` rule `ForbiddenSuppress`, which compares exact names. It counts a rule group, a
qualified rule name, a constant, a named argument and an alias of `Suppress`.

`DROPS_OUTCOME`, `ASSUMES_TYPE` and `CLAIMS_CERTAINTY` apply to product source only. In test source, a wrong cast or a
dropped result fails in the build. The other forms apply to all source.

### Fallbacks that claim certainty

A fallback runs because no test succeeded. That is not evidence, so its value must not say that the answer is known.
Kast said that a list was complete when it was not, because `else -> Exhaustive` also took each declaration that nobody
had thought of.

A fallback is one of these:

- The value after `?:`.
- The `else` of a `when` with a subject, or of a `when` or an `if` with two or more tests.
- The `else` of `x is T` or `x != null`.

The names of the states decide what a value claims. The scan reads them from each sealed type and enum in the
repository, and `StateMeaning.kt` lists the words.

| The type of the value has | A fallback must not give |
| --- | --- |
| A state for doubt, such as `Unproven`, `Incomplete` or `UNKNOWN` | Each state that is not a doubt or a refusal |
| A refusal, such as `Rejected`, and no state for doubt | A state for certainty, such as `Complete` or `Verified` |

To repair a finding, write a branch for the evidence, and give the doubt in the fallback:

```kotlin
when {
    page.qualified -> Incomplete(page.gap)
    page.evidenceComplete -> Complete(page)
    else -> Incomplete(EvidenceMissing)
}
```

When the absent value is itself the evidence, name it: `when (process) { null -> Exited; else -> observe(process) }`.

## Permitted forms

- `val x = find(name) ?: return Rejected(NOT_FOUND)`: the jump ends its own function, and the outcome names the reason.
- `if (raw == null) return null`: the jump is a statement of its own function.
- `if (gaps.isEmpty()) Complete else Incomplete(gaps)`: one plain test names both branches.
- `items.map { val x = it ?: return@map Absent; Ok(x) }`: the jump ends the lambda that owns it.
- `break` and `continue` in the body of their own loop.

## Baseline

Each row of `baseline.tsv` holds a file, a form, and the exact count of that form, separated by tabs.

- A higher count fails, and so does a form without a row. Do not add or raise a row for new code.
- A lower count fails as stale. The report gives the row to write, so a repair cannot return unnoticed.
- For a moved or renamed file, change the path in its rows.
- No suppression comment or annotation exists.

A count does not say which occurrence is new, so a rejection lists every occurrence in the file.
A change that repairs one occurrence and adds another keeps the count, and passes.

## Limits

The task reads Kotlin syntax. It resolves no types.
`ERASES_OUTCOME` recognizes the type names `Refinement` and `Validation` only.
`ASSUMES_TYPE` also counts a cast that the compiler could prove safe.
`CLAIMS_CERTAINTY` cannot see a definite answer that comes from a variable or a function, that follows early returns, or
that has a type without a name for doubt. It also cannot see a `Boolean`, a default argument, a `catch` or `getOrElse`.
When the doubt has a name that is not in `StateMeaning.kt`, add the word there.
The task cannot see a reason that is lost by other means, such as a `Boolean` result or a statement that returns `null`.
