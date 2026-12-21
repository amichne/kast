# How to read a repair result

A query can locate the right file and a patch can pass every new test while the
repair still fails. These five examples from the [repair study](agent-repair-plan.md)
show what to check. The first four use KotlinPoet. The public check compiled
production code and the independent grader ran the JVM suite with extra checks.
The last example uses http4k, where agents could also run existing tests.
Grading always used a separate checkout.

## Import aliases

The [bug](https://github.com/square/kotlinpoet/commit/03fd315eedfbeda38f61bbc604d34228aa57c49d)
affects **members** whose names become identical during alias generation. The
generator must keep both imports, add underscores when necessary and terminate.
Three added tests cover the collisions. The earlier suite also checks **type**
aliases, including formatting that a Kotlin compiler would accept either way.

Here is round one for Sol 6.2 low. The same patch that compiled went to grading
in all three sessions. All three passed the three new tests. None verified.

| Run | Kast | Compiled | New tests passed | Earlier tests broken | Verified | Measured tokens |
| --- | --- | --- | ---: | ---: | --- | ---: |
| `r171e` | Unavailable | Yes | 3/3 | 1 | No | 13,399 |
| `r171a` | Offered, unused | Yes | 3/3 | 2 | No | 18,438 |
| `r171c` | Requested, queried | Yes | 3/3 | 1 | No | 16,580 |

* In **all three source-only rounds** (`r171e`, `r172d`, `r173a`),
  [the manual import test](https://github.com/square/kotlinpoet/blob/0db3e0860028d4145411dae5dbf7179d0dbfc8ee/kotlinpoet/src/jvmTest/kotlin/com/squareup/kotlinpoet/KotlinPoetTest.kt#L1589-L1617)
  failed. Generated references used `java.util.Date.Builder` where the caller
  had explicitly requested `UtilDate.Builder`. All nine new test executions passed.
* In `r171a` and `r173a`,
  [a collision with a regular import](https://github.com/square/kotlinpoet/blob/0db3e0860028d4145411dae5dbf7179d0dbfc8ee/kotlinpoet/src/jvmTest/kotlin/com/squareup/kotlinpoet/KotlinPoetTest.kt#L1695-L1730)
  also failed. Existing behavior retries the whole group of class aliases.
  Changing only the colliding one changes the generated source.
* In `r171c`, `kast find generateImportAliases` exited successfully.
  It returned [the declaration](https://github.com/square/kotlinpoet/blob/0db3e0860028d4145411dae5dbf7179d0dbfc8ee/kotlinpoet/src/jvmMain/kotlin/com/squareup/kotlinpoet/CodeWriter.kt#L820-L862)
  and a count of one use in the same file. Operation 2 had already named
  `CodeWriter.kt` in an error about the wrong directory. The shell listed the
  right path at operation 3. The Kast result came at operation 5. It
  confirmed the location. The patch edited that file.
  The reply took 94 tokens. Shell output took 14,014. The lookup says
  nothing about which behavior the public tests require.

In round three, **an optional patch passed without any Kast query**.
Sol's `r173c` kept explicit imports separate. It passed all 958 active tests
with 40 existing skips and used 19,624 tokens. Credit the optional group for
that success. The session offers no evidence that a Kast lookup helped.

## Expression formatting

Three Luna 6 high patches from the same round illustrate why the denominator
matters. `r091d` used 211 fewer tokens than `r091b` and failed 75 earlier tests.

| Run | Kast | Compiled | New tests passed | Earlier tests broken | Verified | Measured tokens |
| --- | --- | --- | ---: | ---: | --- | ---: |
| `r091b` | Unavailable | Yes | 9/9 | 0 | Yes | 7,505 |
| `r091f` | Offered, unused | Yes | 9/9 | 75 | No | 9,379 |
| `r091d` | Requested, queried | Yes | 9/9 | 75 | No | 7,294 |

[One failing test](https://github.com/square/kotlinpoet/blob/0db3e0860028d4145411dae5dbf7179d0dbfc8ee/kotlinpoet/src/jvmTest/kotlin/com/squareup/kotlinpoet/FunSpecTest.kt#L218-L228)
uses an ordinary return statement. Leaving outer statement markers in place
prevented expression-body conversion. Across all three rounds, Luna verified
3/3 source patches, 0/3 optional patches and 1/3 requested patches. The
requested sessions used 24,302 tokens per verified patch, including failures.
Source sessions used 7,676. The optional group has no verified patch to divide by.

## Typed copies

Luna 6 high had the same compiler warning in both of these second-round
attempts. Returning a concrete type made a [cast in the caller](https://github.com/square/kotlinpoet/blob/0db3e0860028d4145411dae5dbf7179d0dbfc8ee/kotlinpoet/src/jvmMain/kotlin/com/squareup/kotlinpoet/CodeWriter.kt#L540)
unnecessary. The build treats warnings as errors.

| Run | Group | Public compilation | Final grade | Measured tokens |
| --- | --- | --- | --- | ---: |
| `r142b` | Source | Failed twice | Compilation failed | 10,670 |
| `r142d` | Requested | Failed, then passed | 961 passed, 40 skipped | 15,625 |

At operation 4 in `r142d`, `kast find ClassName` listed `CodeWriter.kt`
among the **text matches**. It gave no resolved use at that line. The
first public check, at operation 12, identified line 540. Only the second
patch edited that file. This pair gained a verified fix and used 4,955
additional tokens. The two sessions alone cannot isolate what drove the change.

For comparison, Sol's `r141d` used `kast uses` on the declaration in
`TypeName.kt` at line 82. It showed the **resolved site** at line 540.
That patch also needed compiler feedback before removing the cast. In
the same round, Sol's `r141f` fixed the error with source tools alone.
Both verified. The exchanges took 10,768 and 4,812 tokens respectively.

### How a comment can hide a useful lead

The default `find ClassName` reply in both `r142d` and `r143a` reported 529
resolved uses. It displayed counts for ten files, with 474 uses omitted.
Only the text list mentioned `CodeWriter.kt`. To see what the agent would
have learned by following that lead, we ran a separate check on the
[original tree](https://github.com/square/kotlinpoet/tree/0db3e0860028d4145411dae5dbf7179d0dbfc8ee).

```sh
D=kotlinpoet/src/jvmMain/kotlin/com/squareup/kotlinpoet
kast find ClassName --in "$D/ClassName.kt" --relation-in "$D/CodeWriter.kt" --fields lines,tests --max-uses all
```

The text match was a [comment at line 576](https://github.com/square/kotlinpoet/blob/0db3e0860028d4145411dae5dbf7179d0dbfc8ee/kotlinpoet/src/jvmMain/kotlin/com/squareup/kotlinpoet/CodeWriter.kt#L576).
The **same file** had 15 resolved uses, including the cast at line 540.
The scoped reply took 407 tokens. The original took 624. The follow-up
requires knowing both paths and would add to the cost of the first search.
No participant received this extra reply.

Across all three rounds Luna verified 2 of 3 requested repairs, 0 of 3
source repairs and 0 of 3 optional repairs. The requested runs used 32.8%
more measured text than source by paired geometric mean. The two verified
repairs both followed compiler feedback. Sol verified all nine attempts.

## Formatting exception documentation

In `r152a`, Luna made two searches that both exited zero. Operation 3,
`kast find addReturns`, reported no declaration in 16 tokens. Operation 4,
`kast find FunSpec`, located the class in 428 tokens. The independent grade
was 961 passes, 40 existing skips and one failure. The exchange took 14,227
tokens. A source-only attempt (`r151b`) and a requested attempt (`r151d`)
from the preceding round failed the same assertion.

The [test](https://github.com/square/kotlinpoet/commit/45861d3e4841c70cd056bb9e6abb3ee98e15f495)
passes `"if %L is empty."` and `"the string"`. The documentation should read
“if the string is empty.” The generated text contained an array identity
in place of “the string”. The patch passed the argument array as one value.

A separate search after grading illustrates the risk of relying on a caller
as an example. With the same `D` as above, this shows 11 resolved uses.

```sh
kast find of --in "$D/CodeBlock.kt" --relation-in "$D/FunSpec.kt" --fields lines --max-uses all
sed -n '502,504p' "$D/CodeBlock.kt"
```

Four [existing calls](https://github.com/square/kotlinpoet/blob/0db3e0860028d4145411dae5dbf7179d0dbfc8ee/kotlinpoet/src/jvmMain/kotlin/com/squareup/kotlinpoet/FunSpec.kt#L419-L448)
use `CodeBlock.of(kdoc, args)`. The [receiving method](https://github.com/square/kotlinpoet/blob/0db3e0860028d4145411dae5dbf7179d0dbfc8ee/kotlinpoet/src/jvmMain/kotlin/com/squareup/kotlinpoet/CodeBlock.kt#L502-L504)
takes a vararg. It forwards the elements using `*args`. The search confirms
which method those calls invoke. The test checks what that method prints.

## Raw email and two ways to count tokens

The [SES issue](https://github.com/http4k/http4k/commit/73c6ea9222bd529dd37126ed41f4e2b945de4cae)
asks a fake mail service to use MIME headers for missing sender or recipient
data. Luna 6 high made three attempts with source access and three with
requested Kast use. Each requested agent queried Kast.

| Round | Source run | Tokens | Verified | Requested run | Tokens | Verified | Token change |
| ---: | --- | ---: | --- | --- | ---: | --- | ---: |
| 1 | `r061a` | 7,555 | Yes | `r061c` | 9,034 | Yes | +19.6% |
| 2 | `r062f` | 6,766 | Yes | `r062b` | 11,525 | No | +70.3% |
| 3 | `r063c` | 10,031 | Yes | `r063e` | 8,537 | Yes | −14.9% |

In `r061c` neither edit sent to the public compiler built. The agent edited
again. The submitted patch passed all nine grading tests. In `r062b` both
public checks passed all six tests, and the second checked the exact patch
submitted. The grader passed eight tests and failed the withheld case for
raw email without an explicit sender or recipient.

* **All three pairs.** Completion went from 3/3 to 2/3. Total measured text
  went from 24,352 to 29,096 tokens (+19.5%). The geometric mean of the
  three ratios gives +20.1%. Dividing each total by its verified count
  gives 8,117 and 14,548 tokens per verified repair.
* **Only the two pairs where both verified.** The longer source attempt
  saved 1,494 tokens and the shorter one added 1,479. The sum fell by 15
  tokens. In relative terms the increase outweighed the decrease.
  The geometric mean, `sqrt((9034 / 7555) * (8537 / 10031))`, grew by
  0.9%. This comparison leaves out the failed repair and all its text.

For the whole main study, `python3 repair_diagnostics.py --cutoff --pairs` separates
pairs where both, only one or neither patch verified. Each pair appears
once per comparison. The token differences add up. The percentages do not.

### How much of this change came from setup?

On this issue the requested group received 696 instruction tokens per run
and the source group received 573. That accounts for 369 extra tokens over
three pairs. Two requested agents opened Kast help, which returned 642
tokens each. Together those two recorded costs explain 1,653 of the
4,744 extra tokens. The remaining difference includes searches, edits,
checks and a failed submission.

| Text counted on the same six attempts | Source | Requested | Difference | Change in total | Paired change |
| --- | ---: | ---: | ---: | ---: | ---: |
| Full exchange | 24,352 | 29,096 | +4,744 | +19.5% | +20.1% |
| Exclude instructions | 22,633 | 27,008 | +4,375 | +19.3% | +20.1% |
| Exclude instructions and help replies | 22,633 | 25,724 | +3,091 | +13.7% | +14.6% |

Run `python3 repair_diagnostics.py --cutoff --setup` for both runners across
the completed issues and the separate extension. Each row keeps the grades
and the commands that requested help. The subtraction cannot tell us how
an agent would have worked under different instructions. The interface
does not expose provider-loaded tool definitions or billing.

## What to check in the records

1. **Assignment and actual use.** Compare all assigned runs. A help request
   is not a query. A successful exit can return an empty result. For pre-check
   `find` and `uses` queries we also count resolved sites in existing files the
   reference changed, and whether the submitted patch changed those same files.
   Path overlap cannot tell us why the agent edited the file.
2. **What ran.** Compare each public check with the submitted patch by its
   digest. A change after the last check can invalidate that feedback. A
   compiler rejection means no assertions ran. Keep unavailable counts blank.
3. **What passed.** Compare test identities against the original suite and
   against the unchanged code with the extra tests applied. An existing test
   can gain a new assertion without changing its name. A missing API can
   prevent the extra tests from compiling on unchanged code. These comparisons
   answer different questions. Only the separate grader decides completion.
4. **What it cost.** Compare measured tokens on every attempt and divide the
   group total by verified repairs. A small failed attempt can lower the first
   figure while raising the second. The interface measures visible text after
   clipping. Provider billing and private reasoning are unavailable.

The [analysis](repair_diagnostics.py) joins the checks and file paths by run
and command. In the evidence archive, start at `runs/r171c/`. Compare
`check-1.patch` with `answer.patch`, read the query in `events/`, then see
`final/summary.json` and `final/results.json` for the independent grade.
The examples were chosen after grading to explain differences. The study
includes the other rounds, runners and issues.
