# Findings: incremental baselines

Measured on 2026-12-31 for issue 2081. Kast build: branch `feature/project-thread-rkk7p2` at `8363b007c4` (product of run 52998294237), before the baseline commands were on main. Main was at `7d22324b9b`. Subjects: Kast `ac5aadc142ed` and KotlinPoet `0f21f81084ab`. Machines: GitHub-hosted `ubuntu-24.04`, 4 cores, 16 GB, unless a table says otherwise. Each duration is one trial. Use the durations for a direction, and the harness of issue 2079 for a comparison.

## Recommendation

1. Produce each baseline from nothing, and publish whole components. A production that starts from the previous baseline is faster, but it publishes the same amount and it keeps old files.
2. Skip a production with a CI path filter. Do not make a needless production cheaper. A filter that misses a change stays correct.
3. Use the saved Gradle model as the next component. It is the largest gain that remains. It needs the repairs of issues 2110 and 2114, and more rules than a model that stays on one machine. Issue 2137 has the plan and the rules.

## Which part changes independently

Two clean producers of the same commit give different archives. The difference is in the metadata, except for the index.

| Component | Kast, bytes | Two clean producers differ in | KotlinPoet, bytes |
| --- | ---: | --- | ---: |
| Gradle distribution | 138 M | file times | 138 M |
| Dependencies (`modules-2`) | 1,197 M | file times, 3 metadata files of 2,780 | 266 M |
| Generated Gradle JARs | 45 M | file times | 0 |
| Transforms | 538 M | a random id in each of 1,529 `metadata.bin`, 2 output directories | 61 M |
| Workspace index | 448 M | almost all of its 934 MB unpacked | 122 M |

- Equal inputs thus never give equal blobs from clean producers. A registry can reuse a blob only when a producer copies it.
- A registry receives only blobs that it does not hold. After a new index only, Kast sends 448.6 MB of 2,366 MB, and KotlinPoet 123.0 MB of 586.7 MB. The same baseline again sends 1.3 KB.
- A machine that holds a baseline fetches 0 bytes when it restores the same one again, or for a second checkout.

## What one change invalidates

A consumer with the older baseline opened the changed checkout. Its complete answer was equal to the answer of a cold start in each of 14 trials (44 or 45 rows for Kast, 548 or 549 for KotlinPoet).

| Kast change | Library files indexed again | Gradle bytes added | Ready after |
| --- | ---: | ---: | ---: |
| Documentation | 0 | 181 | 178 s |
| Kotlin source | 0 | 181 | 152 s |
| Lock file | 0 | 181 | 207 s |
| Convention plugin | 0 | 9.1 M | 164 s |
| Dependency | 139 | 12.2 M | 156 s |
| Gradle plugin | 3,601 | 32.3 M | 167 s |

- KotlinPoet: documentation, source, generator, lock file and plugin each index the same 263 files again, and a dependency 422. The Kotlin plugin writes these 263 metadata libraries into `.kotlin/metadata` of the checkout. They belong to the project, not to the baseline.
- Another JDK indexes 43,825 JDK files again and stays correct.
- Another Gradle version refuses each component as `INCOMPATIBLE` before any transfer.
- Nine baselines with one forged fact each were refused as predicted: IDE, index schema, architecture, store path, Gradle version, a contradiction, manifest version and an unknown field. The unchanged control was accepted.

## Production from the previous baseline

| | Cold producer | Producer with the previous baseline |
| --- | ---: | ---: |
| Kast, prepare | 485 to 629 s | 164 to 207 s |
| KotlinPoet, prepare | 130 to 238 s | 44 to 73 s |
| Kast, published after a documentation change | 2,370 MB | 1,027 MB |

- A documentation change still publishes about 1 GB, because transforms and index are written again. A skipped run costs nothing.
- Four productions in a row (source, dependency, generator, plugin) made the KotlinPoet baseline grow from 587 MB to 612 MB, which is 4 %. A cold production of the last commit has 587 MB. The answers were equal.
- Four productions in a row (source, dependency, convention plugin, Gradle plugin) made the Kast baseline grow from 2,366 MB to 2,543 MB, which is 7 %. The index alone grew from 450 MB to 587 MB. A cold production of the last commit has 2,369 MB. The answers were equal.

## How often a new baseline is necessary

`history.py` replays the pushes to the default branch: Kast from 2026-12-01 to `7d22324b9b`, and KotlinPoet from 2025-12-31 to `0f21f810`. "Runs" joins the pushes that arrive while a 20-minute run is in progress.

| Rule | Kast, 678 pushes in December | Runs |
| --- | ---: | ---: |
| Each push | 677 | 467 |
| `paths` filter in the documentation | 125 | 91 |
| `buildInputs` of the product changed | 112 | 81 |
| Any file that can change the build | 148 | 108 |

- For KotlinPoet, each rule selects 78 of 179 pushes of 2026.
- The filter misses build logic in Kotlin files, `buildSrc` and lock files. The consumer then uses an older baseline, and the table above shows that its answer stays correct.
- No commit returned to earlier build inputs. A store that is addressed by build inputs would thus not save one production.

## The Gradle model

The checkout moved to another path. The Gradle files were present in each case.

| Ready after | Index and model | Index | Nothing |
| --- | ---: | ---: | ---: |
| Kast | 41.6 s | 181.9 s | 335.2 s |
| KotlinPoet | 11.0 s | 36.0 s | 63.6 s |

The answers of the three were equal, except for a question about common code of KotlinPoet: Kast refuses it with a moved model (issue 2110).

Trials with a small repository change one input each. An archive with the model is restored at another path, on a machine that never saw the build. The product is the repair of issue 2114 (commit `6ff783579e`, run 53034473307, a cloud machine with 4 cores).

| Change after the archive was made | Import | Answer | Ready after |
| --- | --- | --- | ---: |
| None | none | correct | 17.3 s |
| None, and the generated sources are absent | none | correct, without the uses in them | 16.7 s |
| Kotlin source | none | correct | 17.6 s |
| Input of a source generator | none | correct | 17.5 s |
| Build script | yes | correct | 36.1 s |
| Version catalog | yes | correct | 35.1 s |
| Lock file | yes | correct | 36.3 s |
| Convention plugin that is a script | yes | correct | 39.8 s |
| Convention plugin that is a class | yes | correct | 36.3 s |
| Script from `apply(from = …)` | yes | correct | 35.2 s |
| A file that the build reads | **none** | **wrong** | 18.1 s |

Without the model, the index alone was ready in 36.0 s, and a start without anything in 66.3 s. Before the repair, a convention plugin and a file that the build reads gave wrong answers in this test.

Trials without a baseline show the same defect with the model that Kast keeps on one machine. The first value is from before the repair of issue 2114, and the second one is from the product of the repair (commit `6ff783579e`, run 53034473307, a cloud machine with 4 cores):

| Change | Edit while the Host runs | Edit while no Host runs | Second checkout |
| --- | --- | --- | --- |
| No change | correct, correct | correct, correct | correct, correct |
| Convention plugin that is a script | correct, correct | wrong, correct | wrong, correct |
| Convention plugin that is a class | wrong, correct | wrong, correct | wrong, correct |
| Script from `apply(from = …)` | wrong, correct | wrong, correct | wrong, correct |
| A file that the build reads | wrong, wrong | wrong, wrong | wrong, wrong |

Each change of build logic led to one import, and no change led to none. Issue 2124 has the options for the last row.

A start without a model runs the import twice in a fresh checkout, for Kast, for KotlinPoet and for the small repository. The first import makes the directory `.gradle`. Kast watches the file `config.properties` in it, which can name the JDK of the build, and it took the new directory for a changed setting. The second import delayed the first answer by about 18 s for Kast and 2 s for KotlinPoet, in one trial each on a cloud machine. Pull request 2143 has the repair. The times of Kast and KotlinPoet above without a model include the second import. The small repository had one import in the trials above, because its Gradle task for the generated sources ran first.

A model of the last build change stays usable for these shares of all pushes, when every file except Kotlin and Java source must be equal:

| | Kast | KotlinPoet |
| --- | ---: | ---: |
| Every other file | 25 % | 44 % |
| Every other file except documents | 29 % | 80 % |

## Index shards

Keep the single archive that `kast index export` makes. Two shards, one for the JDK and one for the libraries, can give wrong values by default, and they save less than the single archive does. The prototype and its raw data are in `experiments/index-shards`, measured on a cloud machine with 4 cores under load.

- **Two stores cannot be merged as files.** File, name and root ids are local to one store: 72,781 of the 72,791 file ids in both stores name different files. Each index records the creation time of its file store. After a replacement of the index files, the IDE refuses them and indexes 82,967 of 83,383 files again. The answers stay correct.
- **A shard key does not always determine the value.** This IDE build marks the index `java.source.module.name` as shareable, but its value depends on the name of the JAR, and the content hash does not. Two JARs with equal `MANIFEST.MF` files thus exchange module names. An exception for this index makes all test cases equal to a cold run. A later IDE build can add another such index without a signal.
- **A shard of another index version is refused.** Without that check, `x.Keep` is not found.
- Changed and deleted classes, a class in two JARs, a replaced JAR, another home path, and two shards that disagree each gave the answers of a cold run.

| Start of the IDE without Kast, median of 3 | Ready | CPU |
| --- | ---: | ---: |
| Nothing | 40.5 s | 146.5 s |
| Two shards, content key | 36.3 s | 125.5 s |
| Two shards, key of archive and entry | 29.7 s | 98.0 s |

A shard saves the computation of a value. The IDE still creates each file record and writes each local index. In a Kast Host, the single archive queues 0 files and needs no index time, against 98 to 118 s of index time without it. When the largest library changes, that Host indexes 26,208 files again in 41 to 69 s. One 19.9 MB shard over the old archive could reduce this case: the prototype needed 18.8 s, against 23.4 s without the shard. Its answers were not checked in that case. Issue 2121 has the conditions to continue.
