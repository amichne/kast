# Restoring a prepared Gradle workspace from a Kast index

Measurements began on 2026-12-14 with the local changes based on `2cffd546dd60b5a5a86fa7c34000e12a8f566d9a`. This experiment used the Linux x86-64 developer distribution `0.0.5457` with the locally built management CLI and hosted plugin. The machine had four CPUs and 16 GiB of memory. IntelliJ IDEA was IU-263.8311.190 with JetBrains Runtime 25.0.5.1. The local build used the installed distribution's verified IntelliJ libraries because the JetBrains Maven endpoint was unavailable. I installed the two locally built JARs in a disposable copy of Kast and verified their digests before the final timed runs.

On a fresh store with no running Kast or Gradle processes, the median time through the first correct affected report was 26.780 seconds with a prepared archive, 32.225 seconds with the index alone and 37.224 seconds with no seed. An already running Host took 3.696 seconds. Each of the six prepared recipients across the two timing experiments loaded the cached model, verified it as `CURRENT` and returned the exact fresh-import JSON without configuring or importing Gradle. The project added 48,408 bytes to a ZIP from the same stopped Host.

## Reproduction

Use two disposable environments with the same absolute paths, or recreate the workspace store between the producer and recipient. Keep the same distribution, shared JDK and populated Gradle home. The recipient must start without containers, seed snapshots, IDE profiles or a running Host. Install the candidate in both. The commands below use the repository's `agent-tools/skills/kast/scripts` on `PATH` for `kast-recipe`.

1. Materialize the two-module Kotlin fixture with `config/prepared-checkout/prepared-checkout materialize /tmp/ledger-sample`. Use its `main` tree. This run used Gradle 9.9.2, the cached Kotlin JVM plugin 2.4.21, default plugin resolution and Maven Central. Append `file("/tmp/ledger-count").appendText("configured\n")` to the root build script. Commit those fixture changes before the experiment. Count new lines in the external file to observe root build configuration independently of the IDE logs.
2. On the producer, run the following commands from the fixture. The fixture check requires both cross-module callers and a complete result. Export shuts down the Host and requires a saved SMART index.

```sh
kast workspace wait
"$KAST_REPO/config/prepared-checkout/prepared-checkout" check --workspace "$PWD" --tree main
kast index export --include-project --output /tmp/prepared.zip --json
```

3. Check that the export reports schema version 2 and the exact canonical checkout in `manifest.project.root`. Transfer the private artifact. On the recipient, restore a clean copy of the fixture at the same path, run `kast index import --input /tmp/prepared.zip --json` and verify that no workspace was created. Record the configuration counter.
4. Change only `ledger/src/main/kotlin/fixture/preparedcheckout/ledger/Ledger.kt`. Replace `balance += amount` with `balance += 2 * amount` and insert `fun bonus(): Long = record(1)` followed by a blank line before `fun total()`, with the existing indentation.
5. Run `kast-recipe affected --base HEAD --json` as the first semantic request. Compare the entire output with a separate run from a clean workspace that imported the changed checkout. Inspect the new Host's `state/log/idea.log` and the counter again, then stop the Host.

The expected output has `complete=true` and no incomplete entries. It identifies `Kept.kt:5` and `Removed.kt:5` in the other module, counts the new in-diff use of `record` and reports the added `bonus` declaration with zero uses. The SHA-256 of the entire JSON output, including its newline, was `44e5edbc3575e855748f0f91651f54b08492c6653f12f252020b145d3446e9f4`.

## What IntelliJ needed

Removal experiments on the managed IDE identified the following storage. All project files are relative to the private `system` directory. The existing artifact still carries the VFS file table and indexes together.

| Selected state | Purpose and failure when absent |
| --- | --- |
| `kast-projects/<id>/.idea/gradle.xml` | The linked Gradle root and its managed settings. Without the link, the tracker for this build was unavailable. |
| `kast-projects/<id>/.idea/misc.xml` | External project storage and the project SDK. Disabling external storage changed where IDEA loaded and saved project files. |
| `kast-projects/<id>/.idea/workspace.xml` | Only the saved `kast.managed.gradle.import.v1` property. The Host compares its import identity with the current one. |
| `projects/<key>/cache-state.xml` | The external system project's saved input checksums and dirty state. |
| `projects/<key>/project-model-cache/cache.data` | Native workspace model cache. Without a valid cache the native import tracker marked the model dirty. |
| `projects/<key>/external_build_system/project.dat` | Gradle's saved external project structure and successful import timestamp. |
| The same external store's `project/modules.xml`, referenced `modules/*.xml` and `project/libraries.xml` when present | IDEA synchronizes its native model with these records. A probe without module records could report a current Gradle import while exposing no usable modules. A module referencing a missing project library makes the export index-only. |

### One missing part at a time

For these diagnostic controls only, I first installed the prepared ZIP through the CLI and opened and stopped the workspace. Before each restart I restored the same four directories from that ZIP into this stopped recipient's private system directory, omitting the named item. I left its profile and trust unchanged, edited the same Kotlin source and ran affected. These probes isolate native behavior after admission. The normal importer rejects an incomplete declared project before installation.

| Item omitted | Host decision | Gradle configurations | First report |
| --- | --- | ---: | --- |
| Nothing | `CURRENT` | 0 | Exact match |
| Gradle link | `TRACKER_UNAVAILABLE` | 1 | Exact match |
| Managed import property | `IMPORT_IDENTITY_CHANGED` | 1 | Exact match |
| Tracker state | `DIRTY` | 1 | Exact match |
| Workspace model cache | `DIRTY` | 1 | Exact match |
| External project data | `NO_IMPORTED_MODEL` | 1 | Exact match |
| `misc.xml` or just its external storage setting | `CURRENT` | 0 | Incomplete, zero modules |
| Module list | `CURRENT` | 0 | Incomplete, zero modules |
| Module files | `CURRENT` | 0 | Incomplete, seven unresolved module JDKs |
| Project SDK setting | `CURRENT` | 0 | Exact match, seven unresolved module JDKs at the reuse check |
| Project library table | `CURRENT` | 0 | Exact match for this caller search |

The intact model had seven modules and zero unresolved JDKs. With either the module list or the external storage setting missing, IntelliJ loaded the model cache and then removed the modules during synchronization. All four incomplete reports rejected declarations in `Ledger.kt`. This is why file completeness is checked separately from Gradle freshness.

A caller search alone did not detect every lost binding. I repeated selected omissions with two additional declarations in `Ledger.kt` and ran `kast diagnostic check --path ledger/src/main/kotlin/fixture/preparedcheckout/ledger/Ledger.kt --json`.

```kotlin
fun fromLibrary(): String = listOf("entry").joinToString { it.uppercase() }
fun fromSdk(): Int = java.time.LocalDate.of(2026, 12, 14).year
```

The intact model had no diagnostics. Without the library table, the same check reported unresolved references to `listOf` and `it`. Omitting the project SDK caused `INVALID_RESULT`. An empty `ledger.main` module file caused a `scope-empty` rejection. All three cases reported `CURRENT` and zero Gradle configurations. The exporter therefore requires the saved project SDK, module root entries and all referenced project libraries. It can omit the table when no module uses it.

Removing the Gradle link's module set triggered an `INPUTS_CHANGED` import. Omitting only its `gradleJvm` option still worked with the default JBR. The export keeps that one setting to preserve the selected JVM on builds with explicit declarations.

### Cached contents and source refresh

A separate test put a harmless marker in the external Gradle user properties. IntelliJ's VFS content store retained the raw file. Both export modes now omit the content store and clear its references in a private copy of `records.dat` with the matching IntelliJ storage API. Omitting just the content files left invalid record IDs. The donor is unchanged. The marker was absent from the decompressed entries in every new archive.

With an index-only seed at the original path, the project-open scan can run before Gradle supplies source roots. A legacy artifact reproduced a complete-looking first report with missing references. A successful initial link on an existing VFS now requests reindexing of the source roots before readiness. A restored link needs no such step. The unmodified release also accepted a new version 1 ZIP with detached content and invalidated checkout timestamps. It missed callers in all three probes with that ZIP, including both equal-length edits. This separated the source-root issue from the cached-content issue.

A second experiment preserved the exact lengths and modification times from the producer, including those of the Kotlin sources. In the caller module, replacing `record(1)` with `total(  )` removed one reference and introduced another. When the saved timestamps were left intact, a query on the edited `total` implementation missed the new call. The export now resolves the checkout from IntelliJ's VFS name and parent IDs and invalidates its file timestamps in the copy. Even indexed sources that were never opened need this refresh. The corresponding JDK and library timestamps are unchanged. With this change, both an export immediately after `workspace wait` and one after the caller check yielded the same new reference as a fresh import, with zero Gradle work.

Both exports from one stopped Host had the same 931 index and VFS entries. Their decompressed names, lengths and bytes had the same SHA-256 digest. The index-only ZIP occupied 54,238,910 bytes and the prepared ZIP occupied 54,287,318. Adding 15 project entries cost 48,408 bytes overall. Their payload occupied 144,568 bytes before compression and 44,253 bytes after compression. Independent producers vary more than that, so subtracting their size medians would give a misleading estimate. For example, the paired prepared ZIP and the third timed prepared ZIP differed by 5,995,162 bytes. The compressed size of `system/index/write-ahead-log.wal` alone changed by 6,033,255 bytes. The rest of those two archives differed by 38,093 bytes.

## Timing

The tables show seconds measured with a monotonic clock and sizes in bytes. Each archive trial used a new, fully indexed producer. Export includes the clean shutdown and ZIP write. Import measures `kast index import` through seed publication. Ready measures the next `kast workspace wait`, including transfer into the new container. The filesystem refused reflinks, so all archive recipients copied the files. First affected measures the first `kast-recipe affected --base HEAD --json` after readiness. Total adds import, readiness and affected for each trial. It excludes producer work and the scripted edit. Columns show independent medians.

The three rounds varied condition order. Each cold trial and producer started with a clean checkout, no generated directories, no prior workspace and no seed. All reused downloaded dependencies and the installed runtime. The warm trial started an unedited workspace first and measured only the work after the edit. It had no prior affected query. No trial relied on a cached report. I repeated both sets of trials after tightening the SDK and module checks. Only the final runs enter the timing tables.

| Condition | Archive bytes | Export | Import | Ready | First affected | Total |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Cold | — | — | — | 29.409 | 2.280 | 31.582 |
| Index only | 54,226,421 | 8.140 | 1.998 | 22.227 | 3.110 | 27.468 |
| Index and project | 48,293,072 | 8.106 | 2.067 | 12.259 | 2.897 | 17.324 |
| Warm Host | — | — | — | 0.837 | 2.212 | 3.025 |

### Individual trials

| Condition | Run | Archive bytes | Export | Import | Ready | First affected | Total |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Cold | 1 | — | — | — | 29.409 | 2.173 | 31.582 |
| Cold | 2 | — | — | — | 30.864 | 2.679 | 33.543 |
| Cold | 3 | — | — | — | 29.286 | 2.280 | 31.566 |
| Index only | 1 | 54,226,421 | 8.054 | 1.400 | 21.349 | 3.110 | 25.859 |
| Index only | 2 | 48,298,780 | 8.664 | 2.253 | 22.227 | 2.988 | 27.468 |
| Index only | 3 | 54,438,688 | 8.140 | 1.998 | 24.966 | 4.119 | 31.083 |
| Index and project | 1 | 54,278,898 | 8.408 | 2.067 | 11.736 | 2.665 | 16.468 |
| Index and project | 2 | 48,293,072 | 7.916 | 1.540 | 12.259 | 3.525 | 17.324 |
| Index and project | 3 | 48,292,156 | 8.106 | 2.275 | 13.038 | 2.897 | 18.210 |
| Warm Host | 1 | — | — | — | 0.837 | 2.358 | 3.195 |
| Warm Host | 2 | — | — | — | 0.861 | 2.092 | 2.953 |
| Warm Host | 3 | — | — | — | 0.813 | 2.212 | 3.025 |

The prepared median was 10.144 seconds faster than index-only (36.9%) and 14.258 seconds faster than cold (45.1%). Including archive import, the three times to readiness were 13.803, 13.799 and 15.313 seconds, with a median of 13.803. The earlier same-path filesystem experiment took roughly 15 seconds to readiness and 30 seconds through affected. The setups were measured separately. The direct trials below also include startup of the Kast command processes.

### Observed work

Each count below held in all three trials for that condition. The configuration count came from the external counter. The other two Gradle counts came from `Passing command-line to Gradle Tooling API` and `kast_workspace_import` events at `IMPORT_CALLBACK` in the recipient's IDEA log. The warm row counts deltas after preparation.

| Condition | Configurations | Tooling calls | Import callbacks | Scanned | Queued library / JDK / module / other | Indexed with content |
| --- | ---: | ---: | ---: | ---: | --- | ---: |
| Cold | 1 | 1 | 1 | 27,660 | 1,042 / 26,209 / 10 / 8 | 27,269 |
| Index only | 1 | 1 | 1 | 27,660 | 0 / 0 / 0 / 0 | 0 |
| Index and project | 0 | 0 | 0 | 27,660 | 0 / 0 / 0 / 0 | 0 |
| Warm Host | 0 | 0 | 0 | 0 | 0 / 0 / 0 / 0 | 0 |

IntelliJ's indexing diagnostics supplied the scan and bulk indexing counts. They exclude incremental invalidation, VFS refresh, parsing and compiler resolution. Index-only restoration requested reindexing of two source roots after linking. Prepared restores logged `kast_managed_import_reuse outcome=CURRENT`, loaded the workspace model from cache and wrote zero bytes to `gradle-import.log`. At the reuse check, IntelliJ reported seven modules and zero unresolved JDK bindings. All twelve first reports matched the reference byte for byte.

Startup still launches the JBR and IDE, registers the workspace and its SDK, checks trust, opens the VFS and indexes, synchronizes the cached model with the external project files, scans indexable roots and checks current Gradle inputs. The Host must also refresh the source files. The first request needs Kotlin analysis and reference resolution.

The table below uses milliseconds reported in the IDE log for prepared runs. The last column is elapsed time from IDE startup to the reuse decision. The other columns are durations. Startup activities overlap, and these values exclude installing the ZIP and copying files into the new container.

| Trial | Index initialization | Stub index initialization | Model cache load | Root scan | Model synchronization | Elapsed to `CURRENT` |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 339 | 183 | 108 | 1,667 | 345 | 9,145 |
| 2 | 286 | 102 | 650 | 1,925 | 428 | 9,749 |
| 3 | 288 | 104 | 135 | 1,721 | 386 | 10,263 |
| Median | 288 | 104 | 135 | 1,721 | 386 | 9,749 |

## First request with a new store

In a second set of twelve trials each recipient got a newly created store directory with only the installed runtime, shared JDKs and the populated Gradle home. Each trial started with no Kast workers or Gradle daemons from the disposable installation. The producer archives were the paired exports from one Host lifetime. No producer work or process cleanup is included in the clock. The warm condition prepared that new workspace before the measurement.

After the edit, the only command was `kast-recipe affected --base HEAD --json`. Its time includes starting services as needed. Total adds archive installation. These times are separate from the split measurements above, which reused the installation's command processes, timed readiness explicitly and did not stop Gradle daemons between trials.

| Condition | Median install | Median command | Total 1 | Total 2 | Total 3 | Median total |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Cold | — | 37.224 | 37.224 | 37.124 | 37.687 | 37.224 |
| Index only | 2.345 | 29.898 | 32.225 | 31.143 | 34.976 | 32.225 |
| Index and project | 2.627 | 24.122 | 29.765 | 26.328 | 26.780 | 26.780 |
| Warm Host | — | 3.696 | 4.134 | 3.615 | 3.696 | 3.696 |

All twelve direct responses matched the fresh report byte for byte. Each prepared and warm recipient had zero Gradle configurations, Tooling API calls and import callbacks. Each cold or index-only recipient had one of each. The prepared median saved 5.445 seconds against index-only (16.9%) and 10.444 seconds against cold (28.1%). The three prepared recipients logged `CURRENT` and wrote no Gradle import log bytes. The scan and bulk indexing counts matched the first batch for all four conditions.

## Original release and legacy archives

As a separate baseline, the unmodified 0.0.5457 CLI and Host prepared, exported and restored the same fixture three times. Each producer passed the two-caller check. Each recipient configured the root once, imported once and queued zero files from its opening scan. All three reports said `complete=true` while returning zero uses for `record`. The same incorrect JSON had SHA-256 `d9c85a1e4bb7bd657950ef9870729f8ce87c9cc759fdc0a81afde73334476a3f`. The index-only timings above measure the corrected path with the candidate's default export.

| Release trial | Archive bytes | Export | Import | Ready | First affected | Time to incorrect result | Correct first report |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| 1 | 55,591,319 | 7.404 | 2.322 | 23.852 | 3.341 | 29.515 | No |
| 2 | 55,732,565 | 7.763 | 2.333 | 22.446 | 2.591 | 27.370 | No |
| 3 | 55,861,597 | 7.567 | 2.392 | 21.542 | 2.220 | 26.154 | No |

The candidate subsequently imported each of the three original files unchanged. All three first reports matched the reference. Each recipient did one configuration, one Tooling API call and one successful import callback, then requested reindexing of the two source roots. The second replay issued the affected command without a separate readiness check. These replays are correctness checks and are excluded from the timing tables.

For an additional pair of tests, the recipient reset the edited files to the original lengths and modification times recorded by the old ZIP. Reindexing alone left a stale caller count in both reports. On a same-path transfer from a legacy snapshot that still has cached content, Kast now detaches that content and invalidates the checkout timestamps in the unpublished recipient. This leaves the shared snapshot intact. If the repair fails, Kast discards the transfer and prepares a clean workspace. After the fix both reports matched their respective fresh imports. Each recipient configured Gradle once and queued zero library or JDK files.

## Compatibility and fallback

In separate direct checks, I recreated the store directory itself with just the installed runtimes, shared JDKs and Gradle home. Import created no container, IDE profile or trust record. After the Kotlin edit the first command was `kast-recipe affected --base HEAD --json`. The result was identical to a fresh import. The prepared run had no configuration, Tooling API invocation or import callback. The fresh run had one of each.

Each row below used a fresh recipient. Counts are for the recipient only. Each configuration coincided with one Tooling API call and one successful import callback. The first reports matched the relevant fresh run, including the listed build script for the two build edits.

| Change relative to the producer | Host reuse outcome | Configurations |
| --- | --- | ---: |
| Kotlin edits only | `CURRENT` | 0 |
| Edited a Kotlin method and changed a caller with the producer's file sizes and timestamps preserved | `CURRENT` | 0 |
| Added a build setting to the root build script | `DIRTY` | 1 |
| Changed root build script text with the original length and timestamp | `DIRTY` | 1 |
| Changed an external Gradle user property with the original length and timestamp | `DIRTY` | 1 |
| Changed the import environment with a declared nonsecret variable | `IMPORT_IDENTITY_CHANGED` | 1 |
| Declared the producer's JBR again in `org.gradle.java.home` | `CURRENT` | 0 |
| Switched that declaration to Temurin 25 | `DIRTY` | 1 |
| Moved the checkout to `/tmp/ledger-elsewhere` | `NO_IMPORTED_MODEL` | 1 |
| Removed `project.dat` from the published seed | `NO_IMPORTED_MODEL` | 1 |

Gradle daemon logs confirmed that the JVM switch actually executed the build with the second JDK. Changing the launcher setting `KAST_GRADLE_JAVA_HOME` alone did not change the managed Gradle JVM in this setup. The relocated checkout queued ten module files and zero library or JDK files.

The Host still checks trust before opening the checkout and evaluates the saved model through `ManagedGradleImportReuse`. The seed supplies no trusted path or profile. Only a matching canonical root and donor ID can select project storage from the installed snapshot. A different checkout can select its `caches` and `index` directories. The artifact digest covers the selected project files and detects accidental changes. It does not authenticate the producer. Import archives only from trusted sources.

## Missing and malformed storage

Removing `project.dat` from a stopped producer caused `--include-project` to export a version 1 index with neither project directory. A clean recipient of that ZIP imported once and returned the reference result. In a separate test I repeated export three times from one stopped producer, restoring the original files between runs. Removing the SDK declaration, writing an empty module or deleting the library entries each produced a version 1 archive with no project entries.

Six separate CLI imports exercised archive admission. Changing the donor ID returned `MANIFEST_INVALID`. A traversal name and a version 2 entry for the raw VFS content store each returned `ENTRY_REJECTED`. A missing declared model and changed model-cache bytes each returned `STORAGE_INCOMPLETE`. A manifest with a different IDE digest, store path and Gradle home returned `MISMATCHED` and named all three. Each import failed before workspace creation. Repeating all six after installing a valid seed left its published record unchanged, with no staging directories left over. The following affected request used that seed, logged `CURRENT`, configured nothing and returned the reference result.

Five more imports used the real project files with altered archive entries. An extra `trusted-paths.xml` under the private `.idea` directory and a live `state/host-exit.json` record each returned `ENTRY_REJECTED`. An unrelated component injected into `workspace.xml`, a missing project SDK and an empty module each returned `STORAGE_INCOMPLETE`. For the last two, I recomputed the manifest digest after changing the files to test the structural checks independently. All five preserved the previous seed record and project digest, left no staging directory and created no workspace. The next affected request reused that seed with zero configurations and matched the fresh report.

## Verification scope

The management CLI ran 430 tests successfully. Fourteen macOS-only cases were skipped on Linux. The hosted runtime ran 541 tests successfully. The CLI scoped checks, hosted runtime formatting and static analysis, architecture, verification graph, 603 JSON contract fingerprints and documentation glossary passed. The repository's 28 portable test suites, 373 documentation tests, local Mintlify strict prebuild and link checks also passed.

The separate IntelliJ native test fixture distribution and test framework were unavailable from the JetBrains repository in this environment. The installed managed distribution supplied the pinned IDE libraries for the source checks and the actual IDE for the command runs. The Mintlify client could not reach its online validation service. These measurements cover Linux and this two-module build with preinstalled dependencies. They exclude dependency downloads and network transfer of the archive.
