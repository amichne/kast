# Evidence retained with the Kast handoff

The [plan](README.md) links the three source branches and their fixed revisions. This branch is a standalone archive. It does not change the product or belong in a merge queue.

## Checkpoints on 12 December 2026

| UTC | Evidence | Result and limits |
| --- | --- | --- |
| 14:13 | [Developer 0.0.5392](release/0.0.5392.json) | Reference for the planned release comparison. |
| 18:38 | [Developer 0.0.5410](release/0.0.5410.json) | Latest release checked at the checkpoint. Each published record names the actual build, tree and platform cases. |
| 21:22 | [Ordinary runs](catalog/results.json) and [affinity diagnostic](catalog/affinity.json) | Two separately compiled orders and five CPU placements. The loader allocation improvement is repeatable. No evidence of a general command latency win. |
| 21:33 | Admission stops | Three initial failures across 43 cases. Then 44 passed with a corrupt-checkpoint control. The independent Kotlin caller received the intended access diagnostic for both factories and the private constructor. |
| 21:40 | [Focused results](checks/focus-8ddb979ae.json) | 675 tests, no failures, errors or skips. Counts are from Gradle XML and include reusable task outputs. This is not a cold rebuild. The two optional Host source-set lint tasks need a base comparison. |
| 21:42 | [SQLite results](checks/sqlite-2d09ce5f9.json) | Two new tests initially returned Withheld for contradictory data. After fixing journal reconstruction, all 47 SQLite tests passed. This is a later run of a subset. Do not add it to the 675. |
| 21:48 | Branch push | Recovery and catalog heads match the local commits. The archival skill snapshot holds the five unchanged files at their original base. |

## Reproduce the statistic tables

Use Python 3.12 from the root of this archive. Assertions must be enabled. The raw rows include the warmups and nonzero status probes. The summarizer checks that every row met the functional oracle, that no pair is missing, and that the recording script matches its original hash.

```sh
sha256sum -c SHA256SUMS
python3 -B catalog/summarize.py build1/series build2/series > ordinary-rebuilt.json
cmp ordinary-rebuilt.json catalog/results.json
python3 -B catalog/summarize.py build1/cpu0 build2/cpu1 build1/cpu2 build2/cpu3 build1/cpu4 > affinity-rebuilt.json
cmp affinity-rebuilt.json catalog/affinity.json
```

Both comparisons passed byte for byte before publication. See [original protocol](catalog/plan.md) and [additional diagnostic](catalog/affinity.md). To repeat the measurements use the bundled harness in an isolated directory, with the Kast source checkout as the shell working directory, both source objects fetched, the recorded Go toolchain and Python websockets 16.0. Choose fresh output names. The shell runner writes its output next to itself. The peer exchanges are synthetic, and the catalog and installed executable code come from the actual product. There are no end-to-end workspace timings in these series.

## Release checks

The release directory holds the manifest verification scripts and the results for two versions. Run the release scripts from a Kast clone with the relevant source revisions fetched and GitHub CLI read access. Supply the version without the tag prefix. The optional local-payload helper uses a private Linux temporary asset directory referenced by the adjacent assets-root file. It expects the three verified archives and does not install anything. No binaries, mutable installations, user settings or build caches are included.

The full layout comparison, migration and earlier CI history are linked from the plan. The public reports concern engineering checks. The controlled provider-based agent evaluation remains outstanding.
