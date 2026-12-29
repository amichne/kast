# Migrating Kotlin builders

## Protocol recorded before the screen, 29 December 2026

The Java [screen](overloads.md#outcome) had seven perfect patches. A Kotlin expression can
open a nested builder, make calls with an implicit receiver, finish that builder and continue
the outer chain. The spelling `build()` alone does not identify which API is in use.
This experiment asks a new agent to adopt explicit API names in a designated group of
test files. The rest of the test suite must stay byte-for-byte unchanged.

### Scope and mechanism

Use the main commit and Kast version verified by the runner. Use Square's KotlinPoet 1.14.2
at `cfacd265062785a143e8540eca275999ff78ad43` with Kotlin 1.8.21 on the JVM. The
[compiler key](cases/builders.tsv) has 2,065 token edits, 46 distinct methods and 167
method assignments across 14 disjoint test file groups. The same method can occur in
several groups. All are in one library.

The [Kotlin compiler](batch_oracle.py) reports each call via a distinct deprecation marker.
Use direct, spelled calls in Kotlin tests to public builder methods with at least one
same-name method in the candidate pool. Exclude overrides, deprecated functions, the
companion factory `get` and builder interfaces. The proposed method copies coexist with
the old API. Compile all edits together before screening. The agent sees the ordinary
unmarked source and a table of file, line, old name and alias for each target.

Order test files by descending eligible calls and then path. Take consecutive files until
the twelve busiest declarations have over 56 call sites and include over four declarations.
If leaving the busiest one unchanged still clears both thresholds and a same-name method
remains selected, take the next twelve. Break ties by name, owner and line. Merge any
tail into the last group. Keep all groups. No Kast output enters the key or selection.

Use the [same isolated shell, elapsed time and exact patch rule](overloads.md#endpoints)
as the Java screen. Both arms may script the edit. Only the Kast arm gets the actual
`kast uses` reports for the selected declarations across all tests. It must still filter
the scope, disambiguate tokens, write the migration and preserve unrelated code. A deletion,
extra file, changed whitespace, wrong name, missed call or collateral edit fails the batch.
Record separate counts and the result of compiling the substitutions. Never bill tokens
or dollars from terminal output. Promptfoo scores the saved edits, separately from agent execution.

### Admission and measurement

Use fresh Sol 6.2 low agents for every episode, with 25 minutes and no answer-size limit.
Order the 14 groups by size and ID. Split the order at ranks 3, 7 and 10. In each quarter
take the lowest SHA-256 of `builder-20261229:` plus the first test file's stem. Start with
`JvmAnnotationsTest` and screen `ParameterSpecTest`, `MemberNameTest` and `LineWrappingTest`
on source alone. At least two misses in four are needed for the [minimum](corpus.md#admit-a-task)
to fit. Discard all four screen sessions. Run one short fresh pair on `JvmAnnotationsTest`
and discard it too.

If admitted, use one fresh pair on each of the 14 cases in key order. Alternate first arm,
starting with source. Score the complete patch first and use the two-sided exact McNemar
test at 0.05 on the 14 paired cases. Report commands, compilation, failures, time including
serial report generation, total time per exact patch, paired median ratio, common successes,
and a cold workspace sensitivity check. For a stability check, reverse the order of arms
in a second pass over the same cases. Report it separately. Treat the results as within
one project. Repeated uses of the same builder are not independent confirmations.


## Decision

**Stop after the tracer.** Source alone made all 403 changes exactly across all four
[screen cases](builder-screen.tsv), leaving no observed correctness gap. The [tracer](builder-tracer.tsv)
also had two exact patches. Both agents migrated all 170 calls in `JvmAnnotationsTest`.
The agent spent 32.93 s with source and 19.74 s with reports. Generating the reports took
33.53 s, bringing the latter workflow to **53.27 s** even with a ready workspace. The
initial wait added 93.80 s before the first query. All twelve queries reported complete.
One pair gives no estimate of a typical difference. No other pairs were run.

All six submitted patches compiled and Promptfoo 0.127.0 accepted them with zero errors.
Both phases used Kast 0.0.6291 and main `383b4a33fff0186a2acaa1cc7e6c84be993f1ff8`.
The first screen agent received a clarification about authorization before opening the task.
No task was reassigned after opening it. These observations are separate from the
[CI matrix study](test-impact.md).

### Reproduction

Use Python 3.12 and Promptfoo 0.127.0 on the path, from this directory. The exact test
edits are in the tables, so replay needs no model.

```sh
python3 overload_report.py builder-screen.tsv --builders --phase screen
python3 overload_report.py builder-tracer.tsv --builders --phase tracer
export PROMPTFOO_PYTHON="$(command -v python3)"
OVERLOAD_SUBMISSIONS="$PWD/builder-screen.tsv" promptfoo eval -c promptfooconfig-builders.yaml \
  --no-share --no-cache --no-write --max-concurrency 1 --filter-providers source \
  --filter-pattern '^kotlinpoet-(JvmAnnotationsTest|ParameterSpecTest|MemberNameTest|LineWrappingTest) '
OVERLOAD_SUBMISSIONS="$PWD/builder-tracer.tsv" promptfoo eval -c promptfooconfig-builders.yaml \
  --no-share --no-cache --no-write --max-concurrency 1 --filter-pattern '^kotlinpoet-JvmAnnotationsTest '
```

To regenerate the key, run `python3 builder_oracle.py "$RUN"` with JDK 21 on a new
absolute directory. Add `--sources DIR` if `DIR/kotlinpoet` already has the pinned commit.
The first build fills Gradle's cache for the offline marked compile. The script compares
the regenerated key with the frozen bytes before compiling the combined migration. It
keeps a private grading build with the added API and exports its compiler classpaths.
For agent runs follow the [Java shell procedure](overloads.md#rebuild-and-collect) with
the same `REVIEW_CHECKOUTS`, `--api` and the case ID `kotlinpoet-JvmAnnotationsTest`.
Use JDK 21 for compilation. Each submitted scope is compiled from trusted sources plus
the exact substitutions with the expanded API on the classpath.
