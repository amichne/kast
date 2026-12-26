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
| `HIDES_RULES` | `@Suppress("all")` | Name each rule in a plain literal. |

`DISCARDS_REASON` applies to a binding or an assignment.
A constant, `Unit`, an empty string, an empty collection, and no value all count as no reason.

`DROPS_OUTCOME` completes a compiler rule. The compiler rejects a call that ignores its result, and accepts `val _ =`.
When no caller needs the result, as for a fluent `append`, mark the function with `@IgnorableReturnValue` instead.

`HIDES_RULES` completes the `Detekt` rule `ForbiddenSuppress`, which compares exact names. It counts a rule group, a
qualified rule name, a constant, a named argument and an alias of `Suppress`.

`DROPS_OUTCOME` and `ASSUMES_TYPE` apply to product source only. In test source, a wrong cast or a dropped result fails
in the build. The other forms apply to all source.

## Permitted forms

- `val x = find(name) ?: return Rejected(NOT_FOUND)`: the jump ends its own function, and the outcome names the reason.
- `if (raw == null) return null`: the jump is a statement of its own function.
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
The task cannot see a reason that is lost by other means, such as a `Boolean` result or a statement that returns `null`.
