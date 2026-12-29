# What does Kast add to a source search?

**Kast returned the exact list on 18 of 18 use questions. A search for the spelling of the call did so on 7.**
The largest differences came from Kotlin operators, aliases and overloads. The source search also found every site
of several ordinary functions, including the mixed Java and Kotlin callers of `charge`.

These are selected examples of what each tool returns. The comparison measures neither agent success nor cost.
[The corpus](corpus.md) sets separate admission and pairing rules for such claims.

## Direct uses

Kast `0.0.6279`, main `7b2b60d33edabfe95c258168709fa6d80c0b8ac8`, 29 December 2026.
[The observations](output-comparison.tsv) give each question's output, qualifications, revision and workspace tree.
**43 of 45 cases met their expectations.** Two diff reviews returned every expected site but could not prove completeness.
[The cases](output_cases.py) give the commands and expected answers.

| Starting list | Exact lists | Expected lines found | Missed | Extra |
| --- | ---: | ---: | ---: | ---: |
| Call spelling or callable reference | 7/18 | 35/45 | 10 | 121 |
| Also search for brackets on `get` and `set` | 7/18 | 44/45 | 1 | 300 |
| `kast uses` with file, name and line | 18/18 | 45/45 | 0 | 0 |

One unit is a question and a distinct `path:line`. The same line can answer two questions.
[The search](output_comparison.py) looks for the whole name followed by optional whitespace and `(`, or for `::`
and the name. It scans all tracked Kotlin and Java sources without a result cap. It drops the selected declaration
line and lines starting with `//`, `/*` or `*` after indentation. Other declarations and strings can match.
The wider search also takes every line containing `[` for either indexing operator. Neither search infers types.

Kast must also get **all 46 occurrences** right, including separate callable references. The comparison keeps
the two calls on one line in `Day10.kt`. It would reject an answer containing just one of them.

| Example | Source search | What the compiler resolves |
| --- | --- | --- |
| [Advent, Day 10](https://github.com/tginsberg/advent-2024-kotlin/blob/718382ab028dd647fdf51dbdce325144ce8eb9e0/src/main/kotlin/com/ginsberg/advent2024/Day10.kt#L44) | Ten candidates for `get`. Neither use line occurs. Adding brackets recovers both with 75 extra lines. | `grid[place]` on 56 and two reads on 61. The explicit `get(at.y)` on 42 calls a different function. |
| [Picnic](https://github.com/JakeWharton/picnic/blob/5ee1d2168ba34083c82236e5d19493a076270024/picnic/src/commonMain/kotlin/com/jakewharton/picnic/model.kt#L49) | Neither spelling finds a use of the selected methods. | `IntCounts.get` on 49, 51, 75, 77 and `set` on 51, 67, 77. Each decrement both reads and writes. |
| [minimal-json](https://github.com/ralfstx/minimal-json/blob/c091e6985620da04d5abcd902aafb6c9583c48ea/com.eclipsesource.json/src/main/java/com/eclipsesource/json/Json.java#L132) | 35 candidate lines for `value` | Five calls of `value(String)` in three files. |
| [JVM fixture](../../fixtures/closure/jvm/app/src/main/kotlin/app/Shapes.kt#L13) | No call spelled `aliased()` | The import renames it. The call is `renamed()` on 38. |

## Follow a question beyond its first use

- **Which overload?** A name query finds two `refund` keys. Adding `--parameters '(legacy.Order)'` selects one.
  A query from its key returns only `app.refundOrder`. Intersecting callers of `checkoutStep` and `refundStep`
  gives `chargeAndRefund`. Subtracting the second set from the first gives `chargeStepOnly`.
- **Which entry points?** The three `get` calls above belong to `findPaths`. A caller walk then reaches
  `scoreTrails` through an inline lambda, then `solvePart1` and `solvePart2`. All four walks check the depth,
  caller declaration and call site of each edge. A Java declaration's start includes its attached Javadoc.
- **Which value?** In [Flow.kt](../../fixtures/closure/jvm/app/src/main/kotlin/app/Flow.kt#L14), the result of
  `loadCustomer()` passes into `render`. Its `email` field becomes `to`, then the argument of `Transport.send`,
  then the argument of `println`. The path stops at `EXTERNAL_CALL`. In Advent's `Day09.kt`, the result of
  `findAllBlocks` binds to `allBlocks` on 43. Reads on 44 and 50 stop at `NESTED_EXECUTION` and `EXTERNAL_CALL`.
  Both questions require the ordered steps, frontier counts and **partial** status. Neither establishes what happens next.

A separate exploratory call on that same Day 9 file, `kast impact --name findSpace --file
src/main/kotlin/com/ginsberg/advent2024/Day09.kt --line 57 --seed 1 --relation-sources=production
--accepted-completeness=partial --json`, exited 6 with `HOST_REJECTED / RESPONSE_REJECTED`.
The call on 52 supplies the argument to `checksum`. Kast returned no path for that probe. It is outside the scored cases.

## Review the lines a diff leaves alone

Each edit changes one line of one declaration. Its unchanged uses are outside the diff.
The six reports listed all 21 expected sites. **Only four proved the whole report complete.**

| Change | Unchanged sites | Whole report |
| --- | ---: | --- |
| JVM fixture, swap two accounts | 3 | Complete |
| Picnic, change the default for a read past the end | 4 | Complete |
| minimal-json, remove the null check for a string | 5 | Complete |
| JCommander, swap two boolean parameters | 2 | Complete |
| JCommander, change method accessibility | 2 | Partial. The changed method's list is complete. Kast could not verify the inventory of removed declarations. |
| NanoHTTPD, swap the MIME type and response body | 5 | Partial. Kast could not finish declaration discovery in `Response.java`. |

The account swap still compiles. Kast lists the direct call and `::transfer` in
[Settlement.kt](../../fixtures/closure/jvm/app/src/main/kotlin/app/Settlement.kt) and the call in
[TransferTest.kt](../../fixtures/closure/jvm/app/src/test/kotlin/app/TransferTest.kt).
A separate check rebuilt `:app:testClasses` and ran `settle`, the function returned by `chooseTransfer()`, and
`testsTransfer()` with account IDs 1 and 2. All three returned −1 before the swap, +1 after it and −1 after restoration.
The list tells a reviewer where to look. The execution establishes the behavior change.

## Turn a question into a rule

A [direct-call rule](../../docs/public/forbid-calls.mdx) uses the same declaration key across runs.

| Check | Result | Decision |
| --- | --- | --- |
| Forbid `refund(Order)` in the app | `VIOLATED`, exit 12 | Flag line 28, leave `refund(Invoice)` on 30 alone. |
| Accept one existing call in `refundOrder` | `PROVEN_ABSENT`, exit 0 | One accepted call, no additional call. |
| Add another call on the same line | `VIOLATED`, exit 12 | `EXCEEDED` reports two against one. Counting lines alone misses the increase. |
| Change the accepted call to the other overload | `VIOLATED`, exit 12 | `STALE` reports zero against one. Remove the unused allowance. |
| Forbid `stored` | `NOT_PROVEN`, exit 10 | The reference list is complete. Java and Kotlin both pass the function as a value, so a direct-call ban cannot pass. |
| Forbid `System.getProperty(String)` | Zero calls in minimal-json, one in NanoHTTPD, two in JCommander | The other `properties.getProperty(...)` in JCommander has a different receiver. |

Only exit 0 satisfies a mandatory rule. Separately, on the Kast checkout at the revision above,
`config/kast-rules/kast-rules check` returned `PROVEN_ABSENT` for all 13 [kernel rules](../../config/kast-rules/kernel).
Their scope is production code in the kernel. Other modules can use these services.

## Reproduce

Use JDK 25, Python 3.12 and Git. Refresh `origin/main` and install its Kast build as described in
[the evaluation guide](../AGENTS.md). The runner verifies the installed main revision and version before starting.
From this directory, choose a fresh directory outside the checkout.

```bash
work=$(mktemp -d)
projects=(--project jvm --project advent --project picnic --project json --project http --project cli)
python3 output_workspaces.py --out "$work" "${projects[@]}"
python3 output_comparison.py --workspaces "$work" "${projects[@]}" --out "$work/answers.tsv"
```

Omit both project lists for just the fixture. Repeat `--project` to select a subset or give separate machines
disjoint lists. Each machine compiles with at most two Gradle workers and runs one Host at a time.
The runner stops the Host after each workspace, restores edits even on failure and refuses dirty or different Git trees.
Use the same project selection for both commands. The results file must be new.

[Preparation](output_workspaces.py) takes only the selected production source root of each pinned external
repository, including Picnic's common Kotlin sources. It compiles those 150 files in five separate JVM builds
with the Kast Gradle wrapper and Kotlin 2.5.0. Picnic uses Crossword 0.4.0. The JVM fixture adds 58 sources
in three modules, including tests. Other upstream modules, tests, generated sources and build logic are outside
the external results. Use `--sources DIR` with local Git clones named by repository to avoid fetching commits.

[The bytecode check](output_oracle.py) matches JVM owner, method and descriptor in `javap` output to check direct
invocations for the external use and rule cases. Source inspection supplies the callable reference, walks,
flow paths and unchanged sites. The fixture also draws on [the closure cases](closure-cases.json).
These are development comparisons, selected and checked during iteration. No agent ran a paired task.

The runner exits 1 on any difference, including the two incomplete reviews above. A `MATCH` means the answer
met the case's stated expectation, which can itself require a partial path or a rule refusal.
A missing answer cannot pass as an empty list.
