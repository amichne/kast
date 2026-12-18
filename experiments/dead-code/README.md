# Screen private Kotlin functions for missing references

Use this experiment to build a short review list in a Gradle checkout. It never edits source.
Run from the target Git root with Python 3.12 and Kast on PATH. Keep the checkout unchanged during the run.

```sh
python3 experiments/dead-code/scan.py kotlin > candidates.tsv
python3 -m unittest discover -s experiments/dead-code -v
```

Replace `kotlin` with a module directory or `.` for the whole checkout. To scan a different repository,
run the script by its absolute path from that repository. Capture stderr with the TSV for the Git revision,
Kast version, scope, timings and coverage counts. The first semantic request may have to import and index the
workspace. The script allows 1,800 seconds per command by default. Set `--timeout SECONDS` to change it.
Kast also has a separate preparation deadline. On a large trusted checkout, run
`kast workspace wait --wait 600000` to check readiness before timing the scan. A `preparation_deadline` row
means the Host could not establish readiness in time. Check `kast status` and let indexing finish before
starting a new scan. Even an indefinite client wait can encounter a native deadline.

## What the scan checks

1. Read tracked `src/main` Kotlin files in scope. Keep a plain `private fun` declaration, including simple
   generic extension functions, only when the name occurs once in the file. Even a comment or a string can rule it out.
   Skip common JVM serialization hooks, `main` and functions immediately preceded by an annotation line.
2. For each remaining file, collect private functions in the imported `main` source set once. Require an exact
   file and a unique matching name. Source text alone cannot produce a finding.
3. For each exact ref, collect **all reference occurrences** across the imported workspace, including tests.
   A callable reference counts. Each collection must succeed, report complete static coverage with no gaps,
   failures, omissions or excluded callbacks, and deliver the stated total.

This costs one source pass, one declaration query per shortlisted file and one reference query per bound lead.
Kast may read multiple pages per query. The TSV time column covers the reference step. Total time includes discovery.

## Interpret the output

- `no_references` means Kast found zero static references to that exact declaration in its imported model.
  Check diagnostics and runtime entry points such as reflection, injection and serialization before editing.
- `referenced` means Kast returned at least one occurrence.
- Other outcomes are unresolved. A missing or ambiguous symbol, incomplete answer, timeout or rejected query
  makes the run exit nonzero. A header-only result with exit zero means the screen produced no leads.

This is a deliberately incomplete search. It misses unused overloads, mutually recursive groups, functions
with additional modifiers or complex signatures, and code outside the selected file layout. It cannot establish
runtime reachability or safe deletion. Do not infer that skipped declarations are live.

## Kast self-scan on 2026-12-18

Kast `0.0.5627` and the checkout both used `d54e0747e4ae8321b57f7d4d5c881722f40a1897`.
The `kotlin` scope held 2,254 tracked production Kotlin files (291,030 lines) in 47 module directories.
Six declaration queries and eight workspace reference queries yielded the same eight complete empty
lists on all four runs under `COMPILER_RESOLVED_STATIC_V1`.

As a separate cross-check, the following inventory took 139.44 seconds and returned 5,409 distinct
private function refs. Exactly eight names occurred once in their respective file. The initial screen
missed a generic extension, `refinedOrNull`. After adding that case, the screen found all eight.
The other 5,401 declarations were not individually classified by the screen.

```sh
kast recipe collect --all --kind function --source-set main --in kotlin --visibility private --fields name,location --json
```

| File and line | Function |
| --- | --- |
| IntellijAddDeclarationSourceAdapter.kt:333 | `rejectedRollback` |
| LiveIntellijSourceRead.kt:1222 | `localSourceTarget` |
| TraversalReadAdmission.kt:163 | `refinedOrNull` |
| CanonicalSymbolDocuments.kt:533 | `toProtocolCount` |
| CanonicalReadDocuments.kt:249 | `protocolCount` |
| CanonicalSourceReadSerializers.kt:497 | `sourceLineCount` |
| CanonicalSourceReadSerializers.kt:500 | `sourceEntityLimit` |
| CanonicalSourceReadSerializers.kt:503 | `sourceTextByteLimit` |

The four scans on the ready Host took 9.53, 6.07, 6.05 and 5.62 seconds (median 6.06 seconds).
These wall times include source screening and Kast verification. They exclude startup and the separate
inventory cross-check. The four-CPU Linux container had already run the initial screen and the inventory.
On this checkout a fresh Host needed about 37 minutes from the first request to confirmed readiness,
including a 9m 56s Gradle import and 22m 17s indexing pass. The initial request and a subsequent
indefinite wait both hit a native deadline. A new bounded wait succeeded once indexing finished.
Other checks ran concurrently during setup. Reuse a ready Host when measuring scan latency.

### Cross-checks

- Independent source counts for live functions agreed with Kast. The other `rejectedRollback` in
  `IntellijAddFileSourcePrimitive.kt` had six references. `sourceLength` in the same file as
  `sourceLineCount` had one, and `selectExecutionLimit` in `ExecutionBudget.kt` had eight.
- In `CanonicalSourceReadSerializers.kt`, checking every private function by exact ref found the same
  three empty lists. The other 31 functions had 63 occurrences in total. The 34 reference queries
  took 16.21 seconds, excluding declaration selection. This one file cannot establish recall elsewhere.
- `kast diagnostic check --path FILE --max-diagnostics 50 --json` covered all six original files with
  no skipped files or errors. `LiveIntellijSourceRead.kt` had two deprecation warnings.
- In a disposable checkout, removing just these eight functions and associated comments left all four
  production modules buildable. The regular Gradle tests passed for `:protocol:wire` (388),
  `:source:intellij` (52), `:change:intellij` (23) and `:traversal:service` (60). Semantic fixture tasks were disabled.
  This check cannot rule out reflective or external use.

The Host log also recorded the [known scripting registrar error](../../docs/reviews/workspace-startup.md)
for `CollectAdditionalSourcesExtension`. These checks cover ordinary Kotlin source. They do not establish
support for declarations that rely on that plugin.

For a broader search, the expensive step is resolving references for thousands of declarations. A batch
query could stop at the first confirmed reference to each declaration, require exhaustive coverage before
reporting zero, and return unresolved cases separately. Detecting unreachable cycles would also require
a reachability analysis with explicit entry points.
