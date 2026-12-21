# Can an agent migrate every caller?

On 20 December 2026 Luna passed **two of three migrations using source and all three with Kast**.
Sol passed all three in both arms. The only difference in completion was a call with an explicit
type argument. Luna using source missed `map<ViewModel>` at `ViewModel.kt:21`. Kotlin rejected the
old call. The Kast participant updated it, and the resulting patch passed all 66 selected tests.

These are three exploratory, scoped API changes in one project. They test whether the agent can
produce a complete patch in one submission. They do not measure success on historical repairs.

## Submissions

The [records](agent-navigation/edits/runs.tsv) give the requested model and effort, both Git revisions,
installed Kast version, inspections, patch identity and grade for every session. Each cell below
shows **source → Kast**. A pass requires compilation, the selected tests and a review for unintended
changes. All passing submissions matched the reference change byte for byte.

| Task | Runner | Passed tests | Changed lines | Inspections | Output bytes | Semantic commands successful / attempted |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Cookie | Sol 6.2 low | 46 → 46 | 9 → 9 | 2 → 4 | 27,114 → 63,349 | 1/1 |
| Cookie | Luna 6 high | 46 → 46 | 9 → 9 | 4 → 4 | 15,490 → 16,421 | 1/1 |
| Lens | Sol 6.2 low | 66 → 66 | 10 → 10 | 6 → 11 | 2,308,313 → 86,743 | 1/1 |
| Lens | Luna 6 high | 66 → 66 | 10 → 10 | 7 → 10 | 37,823 → 16,672 | 1/2 |
| Mapping | Sol 6.2 low | 66 → 66 | 20 → 20 | 6 → 5 | 57,862 → 35,966 | 1/1 |
| Mapping | Luna 6 high | Compile error → 66 | 19 → 20 | 5 → 15 | 52,331 → 30,744 | 4/8 |

Each runner started with the task and its own [inspection interface](agent-navigation.md#regrade-and-repeat).
The Kast arm also got [one instruction](agent-navigation/edits/kast.txt) to use Kast for the declaration's
callers. It could inspect source and choose its own commands. The mapping command searched `core`,
the other two searched `core/core`. Each source arm used the same base task without the added instruction.
Participants supplied full replacement lines against the unchanged checkout. They could edit callers in
tests. They could not run a build or see the grader. One Luna session needed a reminder of its assigned
absolute command path. The receipts count only commands inside the interface.

A separate checkout at the same revision received each reviewed patch. The grader ran Gradle 9.8.1
on JDK 21 with `--rerun` on the test task. Gradle could reuse compilation results. No test was skipped.
For the failed mapping submission the runner separated path and line with a pipe. The diagnostic build
accepted that separator and preserved all 19 submitted lines. The missing call still prevented compilation.

## Tasks and controls

* [Cookie](agent-navigation/edits/cookie.txt) reverses two String parameters on one `Request.cookie`
  overload. Eight caller lines contain ten calls, including two chains. All 43 upstream tests passed
  on the unchanged checkout. A [three-test probe](agent-navigation/edits/CookieOrderProbe.kt) checks
  positional order, named and object calls, and lens behavior. Without a patch the positional check
  failed. Leaving the client or lens caller unchanged caused four failures each. Omitting the chain
  at `CookieTest.kt:194` caused one. All these wrong patches compiled.
* [Lens](agent-navigation/edits/lens.txt) replaces `LensExtractor.get` with an ordinary `readFrom`
  function. Six production lines, two tests and a test fixture use bracket syntax. Omitting the
  fixture stopped `compileTestFixturesKotlin` at `coreHelpers.kt:35`. The nested `RequestContext`
  operators are separate calls.
* [Mapping](agent-navigation/edits/mapping.txt) renames the two-argument `BiDiBodyLensSpec.map` member
  to `mapBoth`. Before any submission a core-only change broke compilation of the core tests'
  dependencies. Marking the exact overload deprecated and building those tests produced 22 warnings
  at 19 distinct call lines across the six selected trees. The reference changed those lines and
  the declaration. Leaving the call inside the one-argument extension at `body.kt:208` broke
  `compileKotlin`. Production and test callers outside the stated scope remain unchanged. This
  scoped patch would require additional edits to migrate the entire upstream repository.

The lens lookup also exposed a performance problem. Both agents received all nine sites, but an
overlapping diagnostic query timed out at 180 seconds. Searching each source root separately later
took 147 seconds for the fixture and 82 seconds for the tests. Production alone timed out. These
observations are on a shared machine with concurrent work. They do not establish a latency advantage.

## Reproduce

Use the same [clean, pinned http4k checkout](agent-navigation.md#regrade-and-repeat) and Python 3.12.
Run these commands from `experiments/answer-truth`. The first verifies all recorded patch hashes.
It reconstructs edits in temporary files and prints the previously recorded outcomes. It does not
run Gradle. The second prints one prompt, with no answers.

```sh
python3 agent_migrations.py --checkout "$ROOT/http4k"
python3 agent_migrations.py --prompt mapping kast
```

[Changes](agent-navigation/edits/changes.tsv) gives each replacement at its one-based line and column.
The `omitted` column of the run record removes a change from that submission. Git 2.x, a seven-digit
index abbreviation and ordinary LF endings reproduce the diffs. The hashes cover the patches before
the separate cookie probe is added.

To run the tests again use a new disposable checkout per submission. Set `session` to
`TASK-RUNNER-ARM`, using `cookie`, `lens` or `mapping`, then `sol` or `luna`, then `source` or `kast`.
Use JDK 21 and a trusted checkout. Review the patch before executing upstream build code.

```sh
set -eu
session=mapping-luna-kast
work="$ROOT/$session"
git clone --quiet --local --no-hardlinks "$ROOT/http4k" "$work"
git -C "$work" checkout --quiet --detach 3200e87303028fd098792f49eca11711aa678037
python3 agent_migrations.py --checkout "$work" --patch "$session" > "$work.patch"
git -C "$work" apply --check "$work.patch"
git -C "$work" apply "$work.patch"
if [ "${session%%-*}" = cookie ]; then
    cp agent-navigation/edits/CookieOrderProbe.kt "$work/core/core/src/test/kotlin/org/http4k/core/cookie/"
    set -- --tests org.http4k.core.cookie.CookieTest --tests org.http4k.core.cookie.CookieOrderProbe \
        --tests org.http4k.filter.ClientCookiesTest --tests org.http4k.lens.CookiesTest
else
    set -- --tests org.http4k.lens.BiDiLensSpecTest --tests org.http4k.filter.InitialiseRequestContextFilterTest \
        --tests org.http4k.lens.RequestContextKeyTest --tests org.http4k.lens.BodyTest \
        --tests org.http4k.lens.WebFormTest --tests org.http4k.lens.FormFieldTest
fi
(cd "$work" && ./gradlew --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process \
    :http4k-core:test "$@" --rerun)
```
