# Which tests does this change reach?

## Plan recorded on 29 December 2026, before the first task read

A CI engineer needs to route five changes in one production file to the tests that
exercise them. Build a matrix of change, test and shortest static call distance, up
to three hops. A test can cover more than one change. A route through a helper matters
even when a search for the changed name in the test comes up empty.

**The primary outcome is a complete, exact matrix for all five changes.** Also count
correct per-function matrices, missing pairs, extra pairs, incorrect shortest distances,
omitted tests and unnecessary tests in the union that CI would run. A repeated row or
invalid format fails the matrix. A script can write the file. There is no output-size cap.

### Independent population

Use the same [KotlinPoet pin and environment](builders.md) as the builder screen. Resolve
unmodified production and test sources together with Kotlin's 1.8.21 JVM compiler.
For each explicit Kotlin call expression that resolves to a named Kotlin function, add
an edge from the surrounding named function. Include calls in lambdas. Exclude constructors,
property reads, infix and operator syntax, function references, external libraries and
runtime dispatch. The [test inventory](cases/impact-tests.tsv) contains all 825 Kotlin
functions annotated with `@Test`. The agent sees this inventory in each arm.

[Select](change_impact.py) from the compiler edges. Do not consult Kast for selection.
One development probe of `FunSpec.addStatement` at line 531 established how to read
the walk response, so exclude that root. Take production functions with identifier names
that reach at least five tests, including at least one indirectly. Group by file. Take
the methods with the most distinct direct call lines until the assigned count exceeds
56. Fill to five with the most indirectly covered of the remaining methods. Rank ties by
the full declaration path and line string. Discard batches with fewer than 20 indirect
pairs. Repeat without replacement. The [frozen key](cases/impact.tsv) covers 125 different
functions in 12 files and 13,955 change-test pairs in 25 cases. Of those pairs 10,425
are indirect. Tests and intermediate paths can recur. These are not 13,955 independent trials.

### Run order and controls

Sort cases by the number of expected pairs, then ID. Split at the integer parts of
`25 × i / 6` for i from 1 to 5. In each group take the lowest SHA-256 of
`impact-20261229:` plus ID. Run these six with source only, starting with the smallest
stratum. They are `impact-ParameterizedTypeName-1`, `impact-FunSpec-4`, `impact-TypeSpec-2`,
`impact-ParameterSpec-1`, `impact-PropertySpec-1` and `impact-FunSpec-1`.
Use the [admission rule](corpus.md#admit-a-task). At least two misses are needed.
Reject the whole family if there is insufficient room. Discard the screen and a separate
fresh pair on `impact-ParameterizedTypeName-1` that checks timing and report handoff.

Run fresh Sol 6.2 low sessions in the [isolated shell](review_session.py) with the same
instructions, source tree, list of changes, test inventory, scripting tools and 25 minutes.
Only the Kast arm also gets the five original `kast walk --relation callers --depth 3 --json`
reports and the field guidance in its task. Retain incomplete answers. Walk follows the
callers and reports their depth. It does not deliver the requested test matrix. The agent
must map declarations to tests, handle overlaps and verify the result. Source can script
its own analysis. Agents work from source without the project build or the hidden compiler.
The study tests a workflow that supplies reports, not voluntary adoption.

If admitted, compare one fresh pair per case on all 25 cases in key order. Alternate the
first arm, starting with source. Compare exact outcomes with two-sided exact McNemar at 0.05.
For a stability check repeat with reversed first arm and report it separately. Include a
sensitivity check aggregated by production file, because cases share a project and paths.
Charge from first task read to submission, plus the serial queries. Include every attempt
in elapsed time per exact matrix. Show paired median ratio, cases both solved and the cold
workspace wait separately. Timing is secondary. A timeout or absent submission fails and
uses the full allowance. Record failed launches before task access and infrastructure
replacements separately. No token or price claim is possible without session receipts.

## Source screen

**Retire this family.** Sol 6.2 low found all 2,865 required pairs and added
four. It got 29 of 30 functions and five of six entire matrices right. At
one miss in six the optimistic minimum is 36 cases, more than the 25 available.
The [next study](ci-routes.md) asks the agent to justify each selection with
actual call sites.

| Change set | Required pairs | Missing | Extra | Seconds |
| --- | ---: | ---: | ---: | ---: |
| ParameterizedTypeName 1 | 113 | 0 | 0 | 108.0 |
| FunSpec 4 | 164 | 0 | 0 | 130.5 |
| TypeSpec 2 | 480 | 0 | 0 | 118.2 |
| ParameterSpec 1 | 551 | 0 | 4 | 197.7 |
| PropertySpec 1 | 741 | 0 | 0 | 248.9 |
| FunSpec 1 | 816 | 0 | 0 | 308.6 |

The four extra tests are `T172` through `T175` in `FileSpecTest.kt`. Each calls
`importStaticTypeSpec`. The helper is three edges from the changed `build`
at `ParameterSpec.kt:158`, putting those tests four calls away. The compiler
confirmed that all four fall outside the requested bound.

The [six receipts](impact-screen.tsv) record historical main
`383b4a33fff0186a2acaa1cc7e6c84be993f1ff8`, Kast 0.0.6291, and KotlinPoet
`cfacd265062785a143e8540eca275999ff78ad43`. No participant in the screen had
Kast access. They took 1,111.893 seconds and 131 shell calls in total.
Promptfoo 0.127.0 replayed five passes, one failure and zero errors.

### Separate timing check

The [fresh pair](impact-tracer.tsv) on ParameterizedTypeName 1 used **Kast
0.0.6297** on main `c800d9fabdf1c1fead152731b0f101742313529b`. Main changed
between the screen and the tracer. The build check blocked the first launch
before any task access. Both participants started fresh on the new build.

| Arm | Right pairs | Extra tests | Shell calls | Session | Queries | Total |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Source | 113/113 | 2 | 17 | 109.865 s | 0 | 109.865 s |
| With Kast | 113/113 | 0 | 13 | 82.156 s | 24.703 s | 106.859 s |

Source included `aliasedImports` and `filerClassesWithTabIndent`. Each test
is four calls from `parameterizedBy` at line 132. All five Kast walks reported
complete. The [query receipts](impact-tracer-queries.tsv) show that the
first query alone took 20.142 seconds. Waiting for the new
build to prepare the existing workspace took another 61.565 seconds, making
the first total 168.424 seconds with setup. A single pair does not establish
a speedup. The study stays closed. Promptfoo returned one pass, one failure
and zero errors. To replay it, use `impact-tracer.tsv` below, remove the
provider filter and match `^impact-ParameterizedTypeName-1 `.

## Reproduce the matrix check

Use the tools in the [builder study](builders.md). Choose a new absolute `RUN`
directory. The following commands rebuild the Kotlin fixtures, compile the key
from the original sources and compare the two inventories and the call graph.
The second step uses the original dependency jars without the builder API changes.

```sh
python3 builder_oracle.py "$RUN"
python3 impact_session.py rebuild "$RUN"
export REVIEW_CHECKOUTS="$RUN/work"
python3 impact_report.py impact-screen.tsv --phase screen
IMPACT_SUBMISSIONS="$PWD/impact-screen.tsv" promptfoo eval \
  -c promptfooconfig-impact.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-providers source \
  --filter-pattern '^impact-(ParameterizedTypeName-1|FunSpec-4|TypeSpec-2|ParameterSpec-1|PropertySpec-1|FunSpec-1) '
```

For a fresh session, update to current main and verify the matching installed
Kast version. Run `python3 impact_session.py prepare --run "$RUN/pair" --case impact-ParameterizedTypeName-1 --arm source --model gpt-6.2-sol-low`.
Give an independent participant the printed shell. They read `task.txt` first,
send Bash on standard input and call the shell once with `--submit` to seal
`impact.txt`. Time `kast workspace wait --workspace "$REVIEW_CHECKOUTS/kotlinpoet"`
separately before preparing the other arm with `--arm kast`. Keep the same
instructions and start a fresh session. Collect both submissions with
`python3 impact_session.py collect --run "$RUN/pair" --out "$RUN/pair.tsv"`.
Run `python3 impact_report.py "$RUN/pair.tsv" --phase tracer` to audit timing.
