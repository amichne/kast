# How much does the Kotlin compiler change the baseline?

## Additional check planned on 29 December 2026

The [Java screen](java-routes.md#screen-outcome) was a ceiling even though
the source inventory was large. Agents used the Java compiler API. The
[KotlinPoet comparison](ci-routes.md) asks what Kast adds to source
tools and a test inventory. Its shell provides no Kotlin compiler.
Some developers already have the compiler and a resolved classpath.
Check that setting separately. Register this before grading the first
paired KotlinPoet submission.

Keep the 18 cases, wall clock, proof rules, model and tools, including
the right to write an analysis script. Add Kotlin 1.8.21 compiler jars
and the resolved external compile dependencies to both shells. Tell
both participants how to locate them. Provide no compiled project,
analysis driver, build cache, call graph or example solution. Charge
custom analysis time to the participant. Treat the dependency classpath
as ready for both arms. Run this check separately from other measurements
because a compiler competes for local CPU and memory.

1. Screen source first. From the 12 cases outside the original screen,
   sort by total shortest distance then case ID. Take the lower SHA-256
   of `compiler-ready-20261229:` plus ID in each consecutive pair.
   Run 13 on its own, check that the libraries are usable and then
   complete 15, 03, 05, 09 and 12.
2. Use a separate timing pair on 13. Discard the screen and timing pair.
   If the screen misses fewer than two complete plans, the [admission
   rule](corpus.md#admit-a-task) closes this comparison.
3. Otherwise run all 18 cases from scratch, source first on odd sets
   and Kast first on even sets. Keep one active agent at a time.
   Use the [original paired analysis](ci-routes.md#admission-and-comparison),
   with a separate check outside this new screen. Do not pool or
   substitute any earlier receipts. If performance changes, report the
   stronger baseline alongside the source-only result.

The check concerns the option to use a stock compiler in a fresh shell.
A team reusing a working analysis tool has different costs.

## Reproduce the task

Use JDK 21 with the original [KotlinPoet fixture](builders.md) at `RUN`.
The compiler and test classpaths come from its dependency resolution.
Keep only external jars. The [manifest](cases/kotlin-libraries.tsv)
fixes the 9 compiler jars and 25 dependency jars by name and SHA-256.
The shell mounts these read-only under `/opt/kotlin`. The participant sees
the two directories and the project's language options, without instructions
about how to recover call edges.

```sh
python3 compiler_access.py "$RUN/api/kotlinpoet/build" "$RUN/libraries"
export REVIEW_CHECKOUTS="$RUN/work"
python3 impact_session.py --routes controls --ready --out "$RUN/ready-controls.tsv"
ROUTE_SUBMISSIONS="$RUN/ready-controls.tsv" promptfoo eval \
  -c promptfooconfig-ready.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-pattern '^ready-(13|15|03|05|09|12) '
```

Use the [original preparation and collection commands](ci-routes.md#reproduce-the-grader)
with `ready-` in place of `routes-` in the case ID. Pass
`--libraries "$RUN/libraries"` to `prepare`. The runner checks the
manifest at preparation and collection. Pass `--ready` to
`route_report.py`. Keep the three phases in different directories.
