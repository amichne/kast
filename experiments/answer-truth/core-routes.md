# Can the Kotlin result transfer from builders to HTTP code?

## Plan recorded before the first http4k path session on 29 December 2026

The [Java screen](java-routes.md#screen-outcome) showed that agents with access
to the Java compiler could solve all sampled plans. This separate check asks
whether a second Kotlin codebase, with filters, routers, lenses and extension
functions, is difficult with the tools from the [KotlinPoet study](ci-routes.md).
Kast development has used http4k before. This limits the conclusions we can
draw about unseen repositories.

### Fix the workspace and cases

Use the 200 Kotlin files in the main and test source roots of
[http4k-core 5.6.0.0](https://github.com/http4k/http4k/tree/6d7181f6338246ac2c7b1bb9e935fda6f090033d/http4k-core).
Stage the original source blobs in a [disposable JVM build](overload_workspaces.py)
with Kotlin 1.9.25. Resolve the six companion libraries at the same release.
Exclude their transitive published core jar. Compile core locally, then use
that jar to resolve their references back to core when analyzing both source
roots together. The compiler must resolve every source without errors. Only
explicit calls between named Kotlin functions in this tree contribute edges.

This check uses all 753 methods annotated `@Test`, including disabled test
declarations. The assignment concerns static reachability in that inventory.
It cannot say which tests a runner enables or which branches execute.
Participant shells have source, scripts and inventories. The grader, dependency
jars, Kotlin compiler and [answer key](cases/routes-core.tsv) stay outside.

The original requirement of five roots each reaching a test at least three
calls away produced only five cases. That is too few for the corpus rule even
if every comparison favors Kast. Before viewing any participant or Kast output
for this check, allow one of the five functions to reach a test only two calls
away. Keep the other four deep. Use the original deterministic
[selector](ci_routes.py), requiring a deep function whenever all remaining
slots must be deep. Every function still reaches at least ten tests. Every
set uses five distinct files and exceeds 56 direct sites. No function recurs.

The ten sets cover 50 functions and 610 distinct test declarations. There are
1,892 decisions and 3,733 shortest-path citations counting reuse. Of the
decisions, 599 need at least three steps. The unit of comparison is a change
set. Keep these results separate from KotlinPoet.

### Stop if source already solves it

1. Sort sets by the sum of shortest path lengths and then ID. Divide the list
   into six consecutive groups with boundaries at the floor of each sixth.
   Take the smallest SHA-256 of `routes-core-20261229:` plus ID within each.
   Screen source in order on 10, 09, 08, 06, 03 and 02. Start with 10.
2. Check a separate fresh timing pair on 10, the smallest by total length.
   Keep screen and tracer out of the comparison. Use the same fresh Sol 6.2
   low sessions, time limit, isolation, five raw walks, external grader and
   [paired measures](ci-routes.md#admission-and-comparison) as for KotlinPoet.
3. Reject the family unless source misses at least four of six plans. Even
   four misses would require at least nine pairs under the optimistic
   [corpus rule](corpus.md#admit-a-task). If admitted, evaluate all ten sets
   in numerical order, starting with source on odd sets and Kast on even sets.
   Report the four outside the screen separately. A sample this small can
   provide supporting evidence for a large effect only.

## Rebuild and replay

Use JDK 21 and a new absolute directory in `RUN`. Regenerate the graph from
the pinned sources and compare the compact key byte for byte. The key has
SHA-256 `66fcd2f731d4af37051130108694eeb39141c7e981b076e1ae27f25ecbe7bbf4`.

```sh
python3 impact_session.py rebuild-core "$RUN"
export REVIEW_CHECKOUTS="$RUN/work"
python3 impact_session.py --routes controls --core --out "$RUN/controls.tsv"
ROUTE_SUBMISSIONS="$RUN/controls.tsv" promptfoo eval \
  -c promptfooconfig-core-routes.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-pattern '^core-(10|09|08|06|03|02) '
```

Promptfoo 0.127.0 accepted all six correct controls, rejected the six seeded
mistakes and had no errors, returning exit code 100 as expected. Use
`impact_session.py --routes prepare` and `collect` with the [private shell
procedure](test-impact.md#reproduce-the-matrix-check). Give the Kast arm
all five reports, including partial walks. Add `--core` to `route_report.py`
and pass the measured setup time in milliseconds via `--cold-ms`.
