# Kast startup with a downloaded or saved index

On the first checkout, a **433 MB optional download** saved **84.332 seconds** through the first complete affected report on the Kast repository. This includes downloading, verifying and importing the index. Use it once if the cloud paths match and the store has no useful snapshot. A compatible local index avoids the download.

For a new worktree while the original Host was running, retaining a local index cut the median time to readiness from **190.404 to 71.253 seconds**. With either type of portable index, a new path still requires a Gradle import.

At the same checkout path, the first complete affected report took **54.536 seconds** with a private prepared archive, **98.040 seconds** with a portable index and **213.042 seconds** with neither. An already running Host took 6.674 seconds. These medians include local ZIP import when applicable and exclude downloading.

**Keep dependency timestamps intact.** With the same private archive, advancing only the timestamps on 745 library JARs by one minute raised the median to 158.755 seconds. Kast's build now uses the [Cloud Native Buildpacks timestamp](#reproducible-intellij-libraries) for freshly extracted IntelliJ SDK libraries. [Three matching dates](#choosing-the-clock) gave similar results. At a [new worktree](#checking-out-a-new-worktree) the portable index provided most of the saving even when Gradle had to extract those libraries again.

The [trial data](workspace-startup.csv) contains 125 measurements at full precision. Use series, condition and trial to identify a row. Times are in seconds. Empty cells indicate that a measurement was unavailable or did not apply. The operation column distinguishes a wait followed by analysis, a direct request, a symbol lookup and a standalone operation. Export time is a separate producer cost. Setup covers ZIP import, the optional download command or an upgrade. Git worktree creation has its own column.

## Final comparison at one checkout path

The private archive saved **158.506 seconds (74.4%)** over a cold workspace and **43.504 seconds (44.4%)** over a portable index. The extra 1,903,237 compressed bytes hold project-specific state. Keep that archive private and use it at its original canonical path.

I rebuilt the CLI and Host changes through `45c38b011` on preview `0.0.5484` at `625ae2b57`. All 176 class files from the ten changed product sources matched the branch build byte for byte. I installed both JARs in a fresh copy of the preview and rebuilt the Java class archive. The checkout under analysis was Kast at `c3c46ca6a`, described below.

The producer took 230.324 seconds to reach readiness with a local SDK ZIP and no extracted SDK libraries. It resolved a Kotlin symbol and stopped with a settled index. Export took 47.837 seconds for the 439,689,628-byte private archive with 186 project entries and 38.073 seconds for the 437,786,391-byte portable ZIP. These are single observations. The [earlier export measurements](#first-affected-report-on-005481) repeated each format three times.

I varied the order of six conditions across three rounds. Each stopped case started with a fresh workspace store, keeping the runtime, JDKs and Gradle dependencies. The running Host had already answered a symbol query. I preserved the length and timestamp of the edited Kotlin file, ran `kast workspace wait` and timed `kast-recipe affected --base HEAD --json`. I checked diagnostics after the timer. Only the shifted cases changed the modification times of the 745 disposable JARs. Their paths, modes and contents matched across all runs.

The columns show independent medians in seconds. Ready includes ZIP import and the edit. Scan and index run during preparation. First refinement measures the first exact symbol refinement inside the affected command.

| Starting state | ZIP import | Wait | Ready | Scan | Index | First refinement | Affected | Total |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Cold workspace | – | 204.818 | 204.839 | 18.818 | 147.408 | – | 8.203 | 213.042 |
| Portable, matching | 9.705 | 82.153 | 90.568 | 7.169 | 23.761 | 4.849 | 7.471 | 98.040 |
| Portable, shifted | 10.363 | 78.558 | 86.941 | 6.971 | 22.096 | 4.131 | 6.900 | 93.687 |
| Prepared, matching | 10.481 | 35.909 | 46.732 | 9.049 | 10.339 | 5.083 | 7.601 | 54.536 |
| Prepared, shifted | 13.528 | 42.588 | 56.160 | 9.506 | 16.930 | 99.801 | 102.594 | 158.755 |
| Running Host | – | 1.211 | 1.235 | 0.000 | 0.000 | – | 5.468 | 6.674 |

| Starting state | Ready, trials 1–3 | Total, trials 1–3 | Content loads per run | Gradle configurations per run |
| --- | --- | --- | ---: | ---: |
| Cold workspace | 204.359, 204.839, 219.325 | 211.686, 213.042, 227.539 | 576,916 | 1 |
| Portable, matching | 95.897, 90.568, 86.294 | 102.651, 98.040, 94.866 | 18,481 | 1 |
| Portable, shifted | 86.941, 85.139, 99.686 | 93.687, 92.042, 109.037 | 18,481 | 1 |
| Prepared, matching | 45.057, 46.934, 46.732 | 52.448, 54.536, 55.129 | 6,576 | 0 |
| Prepared, shifted | 56.160, 48.740, 60.601 | 158.755, 148.460, 175.009 | 6,576–6,620 | 0 |
| Running Host | 1.206, 1.304, 1.235 | 6.674, 6.323, 7.416 | 0 | 0 |

Matching the timestamps saved **104.219 seconds** on a prepared restore. First refinement fell from 99.801 to 5.083 seconds. The portable index took 98.040 seconds with matching times and 93.687 seconds with shifted times. The [previous comparison](#which-archive-benefits-from-stable-timestamps) used different exports.

Every prepared restore loaded a current model with zero Gradle configurations, Tooling API calls, import callbacks and new daemons. With matching timestamps, the median after ZIP import included 16.186 seconds to the first scan, 19.388 seconds scanning or indexing and 0.433 seconds from the last index event to readiness. IntelliJ scanned 582,271 files and processed 6,519 changes during indexing. The [filesystem reference](#what-still-runs-on-a-prepared-restore) remains faster.

All 18 reports matched the fresh import byte for byte, with SHA-256 `72e9fdf332467ae7f2c1e23d1876346ec145ec588cba80000f2971591143d6c9`. All 18 compiler checks found one deprecation warning and zero errors in the edited file. The separate Kotlin scripting issue below limits what these checks establish.

## First comparison at one checkout path

The prepared archive saved **151.521 seconds (72.5%)** over a cold start and **36.264 seconds (38.7%)** over the portable index. Restoring a usable Gradle model added 1,903,120 bytes to the download in this comparison. That model belongs in private storage and works only at the original canonical path.

I applied the product changes through `e808007f5` to preview `0.0.5484` at `625ae2b5730adf09e17b1cf43073f8107a4382d7`. I installed the two locally built JARs and retrained the CLI's Java class archive. The project under analysis was Kast at the same upstream revision with the reproducible SDK extraction change from `763ab1ea2` and its tests, committed locally as `c3c46ca6afeb576d90d1f5b5475c5a11d0402911`. All 745 extracted JARs matched the producer in path, contents, permissions and modification time.

I rotated the order across three rounds. Each stopped case used a fresh store with the installed runtime, shared JDKs and Gradle home. Each warm case first restored a prepared workspace and completed a symbol query. I applied the same-length, same-timestamp Kotlin edit described below, ran `kast workspace wait` and then ran `kast-recipe affected --base HEAD --json`. After each report, I checked compiler diagnostics on the edited file, stopped the Host and checked its `SMART` exit. The last three checks were outside the timer.

Each column is a separate median of three trials, in seconds. Ready includes ZIP import and the edit. Scan and index are intervals inside the run.

| Starting state | ZIP import | Wait | Ready | Scan | Index | Affected | Total | Gradle configurations per run |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Cold workspace | – | 200.540 | 200.584 | 17.588 | 139.743 | 8.370 | 208.955 | 1 |
| Portable index | 9.685 | 75.409 | 85.792 | 6.975 | 22.174 | 7.905 | 93.698 | 1 |
| Prepared archive | 11.603 | 37.646 | 49.268 | 9.497 | 10.448 | 7.819 | 57.434 | 0 |
| Running Host | – | 1.266 | 1.293 | 0 | 0 | 5.685 | 6.978 | 0 |

| Starting state | Ready, trials 1–3 | Total, trials 1–3 | Content loads per run |
| --- | --- | --- | ---: |
| Cold workspace | 203.976, 191.660, 200.584 | 211.262, 201.081, 208.955 | 576,916 |
| Portable index | 87.201, 82.451, 85.792 | 94.660, 91.726, 93.698 | 18,481 |
| Prepared archive | 55.925, 47.204, 49.268 | 63.743, 54.646, 57.434 | 6,576–6,620 |
| Running Host | 1.441, 1.274, 1.293 | 7.393, 6.423, 6.978 | 0 |

Each recipient of a given format read the same ZIP. Export took 35.861 seconds for the 437,966,540-byte portable ZIP and 44.250 seconds for the 439,869,660-byte prepared ZIP. These are single export measurements from one stopped producer. The earlier comparison below repeated each export three times.

All 12 responses were byte-identical to the fresh-import reference with SHA-256 `72e9fdf332467ae7f2c1e23d1876346ec145ec588cba80000f2971591143d6c9`. Every compiler check found one deprecation warning and zero errors. Each prepared restore logged `CURRENT` twice and recorded zero Gradle configurations, Tooling API calls, import callbacks and new daemons. Both archive formats queued zero library and JDK files. The prepared restores still processed 6,519 changes during indexing. The separate scripting plugin error described below appeared in all four groups.

The working directory was already present in these trials. The [worktree measurements](#first-worktree-while-the-original-host-runs) start with Git. The [upgrade measurements](#runtime-assembly-during-a-linux-upgrade) include a separate end-to-end reference.

### What still runs on a prepared restore

The earlier same-path filesystem experiment reached readiness in about 15 seconds and returned the first report in about 30 seconds. The archive results here were slower. That experiment used a different restoration method, so the gap cannot all be attributed to ZIP import.

The median wait alone was 37.646 seconds. Each prepared run still scanned 582,271 files. Per trial I measured the following intervals from the index diagnostics, then took the median of each column.

| From the end of ZIP import to the first scan | Scanning or indexing | End of indexing to ready | First affected command |
| ---: | ---: | ---: | ---: |
| 16.733 s | 19.887 s | 0.450 s | 7.819 s |

The first interval includes the edit, workspace creation, Host startup and loading the project. The second counts overlapping work once. The Host still has to validate the model, reconcile files with the saved index and analyze the edited source. Skipping a Gradle import leaves that work in place. Preinstalling a compatible ZIP moves the 11.603-second median import cost outside the first request. For further improvements, measure project opening and the 6,519 changes processed during indexing separately. The gap between the last index event and readiness leaves little room for faster polling.

## Comparison with the released Host

On the earlier preview `0.0.5481`, both the release and the candidate read the same prepared archive. The release imported the Gradle model on all three runs. The candidate avoided all three imports, cutting the median from 75.405 to 48.613 seconds. An index alone took 85.772 seconds. A running Host took 6.725 seconds.

These measurements on December 15 and 16, 2026 compare preview `0.0.5481` with local changes through `f5af9ba555184474aa59ccae79f922621555e272`. The Kotlin project under analysis was a clean copy of Kast at `bfe9df2f4b6fba31b3882357c6ec45982b2fe9ea` in both cases. The Linux x86-64 machine had four CPUs and 16 GiB of memory. Its filesystem refused reflinks. Gradle 9.9.2 and its dependencies were already available. A cold workspace had no index or model. It still had the installed runtime, shared JDKs and Gradle home.

The disposable installation used IntelliJ IDEA IU-263.8311.190 and JetBrains Runtime 25.0.5.1. The candidate used the locally compiled management CLI and Host plugin in that installation. Both variants had their own Java class data sharing archive. I excluded preliminary candidate runs that used an archive trained against different JARs, retrained the archive and verified both variants with `-Xshare:on`.

The first compilation used libraries from the pinned runtime because the JetBrains Maven repository was unavailable. I later rebuilt against the full IntelliJ SDK from the verified dependency cache. All 1,291 CLI class files and 1,104 Host class files matched the benchmark JARs byte for byte. Only the source revision and tree in `kast-hosted-query.properties` changed. All 18 native tests for managed Gradle settings, project documents and refresh passed with that SDK.

### First affected report on 0.0.5481

The producer ran `kast workspace wait`, resolved a Kotlin declaration and stopped with a settled index. It exported both formats from the same state. These commands show the two alternatives.

```sh
private=$(mktemp -d)
kast index export --output "$private/index.zip" --json
kast index export --include-project --output "$private/prepared.zip" --json
```

The recipient comparison held the artifacts constant. Its portable ZIP was 436,945,830 bytes. The private ZIP was 438,847,990 bytes. The 186 project entries added 1,902,160 compressed bytes. I kept this pair from the preliminary producer and excluded its export times because of the Java archive warning. See [the archive review](prepared-gradle-index.md) for the storage selection and trust boundary.

I then timed both exports on each of three freshly indexed producers with working Java class sharing. Both commands started with the Host stopped. The first and third producers exported the portable index first. The second exported the prepared archive first. Each pair used the same stopped state.

| Archive | Bytes, trials 1–3 | Export seconds, trials 1–3 | Median seconds |
| --- | --- | --- | ---: |
| Portable index | 437,454,137 / 438,458,918 / 438,059,298 | 44.653, 36.794, 39.314 | 39.314 |
| Private prepared archive | 439,356,905 / 440,361,100 / 439,961,877 | 35.729, 45.661, 36.655 | 36.655 |

The median sizes were 438,059,298 bytes for the portable ZIP and 439,961,877 bytes for the private ZIP. The median increase was 1,902,579 bytes. The second export of either kind was faster on each producer. With this order effect, the medians do not establish a speed advantage for either format.

Each stopped recipient started with no workspace or seed, no running Kast process and no Gradle daemon. The ZIPs were in memory-backed storage. The clock started before `kast index import --input "$archive" --json` or immediately before the edit for a cold or running Host. Import created no workspace. I changed `kast_seed_source_reindex` to `kast_test_source_reindex` inside `reindexSeededSources` in `IdeLifecycleInitialImport.kt`, keeping the byte count and modification time. I verified that Git saw exactly one changed file. Each recipient then ran the following commands.

```sh
kast workspace wait
kast-recipe affected --base HEAD --json
```

Ready is elapsed time through the wait command. Total includes the first affected command. A warm trial began after the same prepared workspace had already returned a symbol query. The three cold, index-only and warm runs used the candidate. All times are seconds and each column is a separate median of three trials.

| Starting state | ZIP import | Wait | Ready | Scanning | Indexing | Affected | Total | Gradle configurations per run |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Cold workspace | – | 195.300 | 195.326 | 17.904 | 138.920 | 6.656 | 201.982 | 1 |
| Portable index | 8.058 | 70.106 | 79.194 | 7.164 | 21.571 | 6.711 | 85.772 | 1 |
| Prepared archive, release | 8.974 | 59.835 | 68.852 | 10.493 | 10.197 | 6.552 | 75.405 | 1 |
| Prepared archive, candidate | 9.756 | 31.868 | 41.653 | 9.014 | 8.739 | 7.227 | 48.613 | 0 |
| Running Host | – | 1.115 | 1.136 | 0 | 0 | 5.587 | 6.725 | 0 |

The corresponding trial times in seconds retain the order within each condition.

| Starting state | Ready, trials 1–3 | Total, trials 1–3 |
| --- | --- | --- |
| Cold workspace | 195.326, 194.712, 195.750 | 201.982, 201.365, 202.441 |
| Portable index | 79.194, 80.324, 77.937 | 85.772, 87.035, 84.891 |
| Prepared archive, release | 68.852, 78.867, 65.610 | 75.405, 84.951, 72.991 |
| Prepared archive, candidate | 40.916, 42.156, 41.653 | 48.143, 50.127, 48.613 |
| Running Host | 1.136, 1.087, 1.190 | 6.727, 6.725, 6.698 |

IntelliJ scan and index times count the union of each kind of diagnostic interval inside the measured window. They are part of the elapsed times. Scanning visits files even when the index is current. The cold runs queued 544,181 library files and 26,209 JDK files each. The seeded runs queued zero of either kind. The portable index queued 6,497 module files. Prepared runs queued 57 or 101 and still loaded content for 6,555 or 6,599 files. The warm trials recorded no indexing activity.

The fifteen JSON responses were byte-identical. Each was complete and resolved the production caller in `IntellijWorkspaceRefreshPort.kt` at line 334. Their SHA-256 was `e65394450fe37cc36782463f0a0ab6f37fc5f51a71c5f8367aaedc73e36b607c`.

For a separate check, I replaced the preceding comment with a new Kotlin function that called `reindexSeededSources`. I preserved the line count, file size and modification time. Both the cold and restored Host found the new function, one use in the diff and the caller outside it. Their complete reports matched byte for byte. The cold run took 200.664 seconds and configured the build once. The prepared restore took 44.891 seconds and configured it zero times.

An isolated Gradle init script counted root project configurations. The counts agreed with both Gradle Tooling API requests and Host import callbacks. The released Host logged `CURRENT` followed by `PENDING_MODEL_INPUTS` and a reload. The candidate logged `CURRENT` twice, started no new Gradle daemon and recorded zero configurations, requests and callbacks. It refreshed the files and checked the model again before acknowledging the pending events. A newer event still requires a reload.

For four direct checks I recreated the store directory with only the installed runtime, shared JDKs and Gradle home. One run used the original prepared ZIP and three used the timed exports. After import and the source edit I ran `kast-recipe affected --base HEAD --json` immediately. Elapsed times from ZIP import through the answer were 48.810, 50.627, 50.552 and 49.820 seconds. The median was **50.186 seconds**. All four returned the cold reference bytes. Each began with Gradle stopped, loaded the workspace model from cache and passed both input comparisons. There were no new Gradle daemon logs, root project configurations, Tooling API requests or import callbacks.

I sampled running processes every 150 ms during two further direct requests. Both started one Kast coordinator and one IntelliJ Host. The portable restore also started one Gradle daemon. The prepared restore started none. Daemon logs, the configuration counter, Tooling API requests and import callbacks all agreed with the process counts. Both reports matched the cold reference.

Both the release and the candidate logged a Kotlin scripting compiler plugin error loading `CollectAdditionalSourcesExtension`. No Gradle dependency resolution error appeared. These checks cover the Kotlin declarations and callers in this experiment. They do not establish that code requiring that scripting plugin works.

The earlier same-path filesystem experiment reached readiness in about 15 seconds and the report in about 30. The archive result here includes ZIP admission and publication. The Host still starts a JVM, checks trust and the model, refreshes the virtual filesystem, scans roots and indexes source content before resolving the first query. The two experiments used different starting states.

## Restoring across compatible versions

I applied the same code changes in a separate checkout of `625ae2b5730adf09e17b1cf43073f8107a4382d7` and rebuilt for preview `0.0.5484`. The analysis checkout moved to that revision at its original canonical path. The newer preview added fields to the affected report. I compared the two new answers to one another.

I ran `kast-recipe affected --base HEAD --json` directly after the same source edit in two fresh stores. The cold run configured Gradle once. The other run imported the private ZIP from `0.0.5481`, loaded the cached model, recorded `CURRENT` twice and started no Gradle daemon. It had zero configurations, Tooling API requests and model callbacks. Both reports were complete, with SHA-256 `72e9fdf332467ae7f2c1e23d1876346ec145ec588cba80000f2971591143d6c9`. Both logged the Kotlin scripting diagnostic described above.

This was a single compatibility check. The cold run regenerated local Gradle transforms and took 288.652 seconds. The restore used the regenerated files and took 113.343 seconds, including 9.757 for ZIP import and 67.608 for indexing. Those observations are separate from the performance comparisons.

The scan queued 5,462 files, including zero library files. IntelliJ then recorded 264,421 changes during indexing and loaded content 269,883 times. One virtual filesystem refresh logged 260,249 events. Its sample showed a JAR entry in the Gradle transform cache with an unchanged length and a different timestamp. The initial queue alone understated the work.

## When library timestamps change

On preview `0.0.5484`, a 60-second shift in the modification times of otherwise identical library JARs added **93.350 seconds** to the median first answer. All six direct requests returned the cold reference bytes with zero Gradle configurations, Tooling API requests, import callbacks or new daemons.

I prepared a clean producer, queried a Kotlin symbol and stopped its Host with the index settled. Exporting its version 2 ZIP took 42.757 seconds and wrote 440,242,024 bytes. Each recipient imported this one ZIP and applied the same Kotlin edit, then called `kast-recipe affected --base HEAD --json` without a separate wait.

The disposable Gradle home contained 745 JARs extracted from the IntelliJ distribution, totaling 1,288,874,021 bytes. I kept the original modification times or shifted every one forward by 60 seconds while both Gradle and Kast were stopped. In each pair I checked that the paths, modes, lengths and SHA-256 values stayed identical. The second pair began with the shifted times. I restored the original metadata and checked the digests again after the last trial.

| JAR times | Total seconds, trials 1–3 | Median total | Median ZIP import | Median scanning | Median background indexing |
| --- | --- | ---: | ---: | ---: | ---: |
| Original | 51.501, 49.265, 50.927 | 50.927 | 9.273 | 9.452 | 9.526 |
| Shifted | 162.721, 141.159, 144.277 | 144.277 | 9.517 | 9.038 | 15.753 |

Both conditions queued zero library and JDK files. The module counts were 57, 57 and 101 in each group. A thread sample in the first shifted run showed IntelliJ updating the file index and building Kotlin class stubs during symbol resolution. I collected Kast's phase timings for the last two pairs. Refining the first symbol took 4.854 and 4.588 seconds with the original timestamps and 89.165 and 93.131 seconds with the shifted timestamps. These times are part of the total. Measuring background indexing alone missed the largest cost.

Preserve the files and metadata of a compatible Gradle cache when possible. Changing the recorded times of existing files to force reuse could conceal a real change.

## Reproducible IntelliJ libraries

Kast's own Gradle build extracts its compile libraries from a pinned IntelliJ SDK. The new transform sets each JAR's modification time just after copying it out of the distribution. It uses the [Cloud Native Buildpacks convention](https://github.com/buildpacks/lifecycle/blob/3329005509d324f9d24a26e5c35b704fd10f028e/archive/writer.go#L10-L13) of `1980-01-01T00:00:01Z`. The JAR contents, including signatures, stay intact. No operation changes the times of existing cache entries, project files or Gradle properties.

Gradle selects a different transform directory when the SDK archive changes. A TestKit test changed the contents of a same-name, same-length library and verified two separate paths and the bytes at both paths. Changing the transform implementation itself also changed the directory names in the experiment. The producer and recipient must use the same transform. An index made before the change can need a one-time library refresh.

### Why extraction bypasses the build cache

Setting the time during extraction alone failed. Gradle 9.9.2 unpacked all four transform outputs from its build cache and assigned 438 distinct modification times. The paths, bytes, lengths and modes of all 745 JARs still matched, but **zero timestamps matched**. The next direct prepared restore took 106.462 seconds including 68.108 seconds of indexing. Gradle did not configure the build. IntelliJ loaded file content 264,472 times.

The change disables build-cache packing only for `ExtractIdeaLibrariesTransform`. Gradle can still reuse a completed transform in its own home. With `--build-cache` enabled, a second resolution of `:workspace:intellij-read`'s compile classpath reused all 745 files with unchanged inodes and change times. Gradle stored and loaded zero build-cache entries for this transform. A second TestKit regression covers two local Gradle homes sharing a build cache.

### Restoring a freshly extracted SDK

For the next experiments I applied the library transform and tests from `763ab1ea2` to the clean `0.0.5484` subject at `625ae2b57` and committed the fixture locally. The installed CLI and Host stayed the same as in the compatibility check. The Gradle home held the pinned IntelliJ IDEA IC `263.8311.190` ZIP with SHA-256 `85baa66d86744ba8fe9e594bfaace71c39d3b056f9c6b774fb5dcf4f7a54e29d`.

After exporting both formats, I moved the four transform directories aside and checked that there were no packed copies of those outputs. A fresh Gradle import extracted 745 separate files. Their paths, permissions, lengths, SHA-256 values and modification times all matched the producer. The cold request took 218.423 seconds through the complete answer.

I then restored the private archive into a fresh Kast store against those files. I kept the SDK files untouched and verified all 745 inodes and change times again at the end. With the same Kotlin edit and no separate wait, the first report took **54.860 seconds** including 11.549 seconds to import the ZIP. The Host loaded content 6,576 times and refined the first symbol in 5.501 seconds. The response matched both fresh-import references on this preview byte for byte. There were no Gradle configurations, new daemons, Tooling API requests or import callbacks.

### Reproducing the comparison

Use a disposable checkout of `625ae2b5730adf09e17b1cf43073f8107a4382d7` with just the transform and tests from `763ab1ea239326f9877b54d0a1e6198c9fe42e73` committed on top. Keep the CLI and Host versions constant. Index the checkout, stop the Host and export both ZIPs before editing. Give each recipient a fresh store at the original path with the same JDK and Gradle paths. Use the [same edit and commands](#first-affected-report-on-005481) in every case.

To compare results across experiments, distinguish checkout creation from ZIP import, and time the first correct report as well as readiness. Record the number of JARs with matching timestamps separately from their contents. A portable seed can avoid library indexing at a new path while still importing Gradle. A prepared seed can skip Gradle yet still spend most of the first query updating indexes.

### Choosing the clock

To isolate the date itself, I also prepared two controls. With Kast and Gradle stopped, a test driver set just the 745 disposable output times to the Unix epoch or the SDK ZIP's common time of `2026-12-03T11:30:28Z`. Each producer indexed identical JARs, resolved the same symbol and stopped before export. All three producers queued 544,181 library files and 26,209 JDK files and loaded content 576,916 times.

| Clock | Prepared ZIP bytes | Export seconds |
| --- | ---: | ---: |
| Buildpacks | 439,869,660 | 44.250 |
| Unix epoch | 439,377,252 | 46.035 |
| SDK ZIP | 442,345,471 | 43.018 |

Each recipient used its producer's times. I rotated the order across three rounds, checked the file hashes before and after every trial and restored the Buildpacks times at the end. Each trial started with a fresh Kast store and used the direct affected command. The first Buildpacks trial was the untouched independent extraction above. Affected time includes Host startup. Refinement is part of the query. Times are seconds and the summary columns are independent medians.

| Matched time | ZIP import | Scan | Index | First symbol refinement | Affected | Total, trials 1–3 | Median total |
| --- | ---: | ---: | ---: | ---: | ---: | --- | ---: |
| Buildpacks | 10.365 | 9.244 | 9.435 | 3.821 | 38.576 | 54.860, 48.963, 45.646 | 48.963 |
| Unix epoch | 9.632 | 9.891 | 9.291 | 4.460 | 40.631 | 54.091, 47.983, 50.277 | 50.277 |
| SDK ZIP | 9.426 | 8.806 | 9.254 | 4.160 | 38.518 | 50.423, 47.700, 47.016 | 47.700 |

All nine answers matched the cold reference. Every run loaded content 6,576 or 6,620 times and logged `CURRENT`. None started a Gradle daemon, configured the build, requested the Tooling API or recorded an import callback. Eight runs needed the second model comparison. One needed only the initial comparison.

The ranges overlap. The measurements support making timestamps repeatable. They give no clear reason to prefer one date for speed. The Buildpacks convention works independently of the archive's timestamp metadata and avoids zero, which Java's `File.lastModified()` also returns for a missing file.

### Checking out a new worktree

A new path needs its own Gradle import. The portable index still saved about **119 seconds** through the first affected report, even when Gradle had to extract the JARs again.

I ran three rounds of five conditions in varying order on preview `0.0.5484` with the changes through `e808007f5`. Each started with the Kast and Gradle processes stopped, no workspace or snapshot, a local SDK ZIP and the same revision as the producer. All seeded runs imported the same 437,966,540-byte portable ZIP. I then created a detached worktree at a different path, made the same Kotlin edit, checked the Git diff, waited for readiness and ran the affected command.

In the shifted condition I advanced just the 745 disposable JAR timestamps by 60 seconds. In the two extraction conditions the JARs were absent at checkout. After import, I verified that all 745 files were new and matched the producer in path, length, permissions, content and timestamp. There was no build-cache copy.

Checkout to ready starts at `git worktree add` and ends at `kast workspace wait`. Total also includes ZIP import when applicable and the first affected command. The archive was local. All times are seconds. Each summary column gives the median of the three runs.

| Starting state | ZIP import | Checkout to ready | Scan | Index | Affected | Total | Content loads |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| No index, JARs present | – | 211.667 | 17.993 | 139.681 | 7.322 | 218.990 | 576,916 |
| Portable, JARs match | 11.175 | 83.215 | 7.661 | 16.144 | 7.279 | 100.377 | 11,818 |
| Portable, times shifted | 9.228 | 80.419 | 6.894 | 14.875 | 7.204 | 97.581 | 11,818 |
| No index, extract JARs | – | 214.776 | 16.950 | 139.930 | 9.730 | 224.508 | 576,916 |
| Portable, extract JARs | 10.796 | 86.611 | 7.419 | 15.923 | 7.432 | 105.611 | 11,818 |

| Starting state | Checkout to ready, trials 1–3 | Total, trials 1–3 |
| --- | --- | --- |
| No index, JARs present | 274.180, 200.237, 211.667 | 284.002, 206.797, 218.990 |
| Portable, JARs match | 91.313, 83.215, 82.121 | 110.407, 99.977, 100.377 |
| Portable, times shifted | 80.419, 85.954, 80.027 | 97.581, 102.442, 95.938 |
| No index, extract JARs | 207.430, 214.776, 219.414 | 216.000, 224.508, 229.344 |
| Portable, extract JARs | 82.395, 93.697, 86.611 | 101.145, 111.296, 105.611 |

The first unseeded worktree was the slowest. I kept it in the results. With all JARs present the portable index cut the median total by 118.613 seconds. When Gradle extracted the JARs at import, the saving was 118.897 seconds.

All nine seeded runs queued 6,518 module files, zero library files and zero JDK files. IntelliJ processed another 5,300 changes during indexing. Those counts held for all three timestamp conditions. This test found no large benefit from matching timestamps on a new worktree.

All 15 runs configured Gradle once and returned the same complete JSON as the cold reference. Each diagnostic check on the edited file found the same deprecation warning and no compiler errors.

### Which archive benefits from stable timestamps

With a prepared model, matching the producer's timestamps saved **94.545 seconds (64.5%)** at the median. The median time to readiness changed by only 5.795 seconds. Refining the first Kotlin symbol went from 93.141 to 4.662 seconds. The time to a correct answer exposed work that the wait command missed.

I held the installed CLI, Host, canonical checkout path, source edit and SDK files constant. I used the same build through `e808007f5` and the same two ZIPs as in the [four-way comparison](#first-comparison-at-one-checkout-path). The only changes between recipients were the archive format and whether I advanced the 745 library timestamps by 60 seconds. Each recipient started with an empty workspace store apart from the runtime, JDKs and Gradle home. I varied the order across three rounds.

Times are independent medians in seconds. Ready and total include ZIP import. The first symbol refinement is part of the affected command. Content loads come from IntelliJ's background indexing diagnostics.

| Archive and JAR times | ZIP import | Ready | Scan | Index | First symbol refinement | Affected | Total | Content loads |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Portable, matching | 10.526 | 89.707 | 6.949 | 22.297 | 4.662 | 7.473 | 97.447 | 18,481 |
| Portable, shifted | 9.465 | 92.520 | 6.782 | 22.739 | 4.210 | 6.578 | 100.172 | 18,481 |
| Prepared, matching | 10.892 | 44.678 | 8.832 | 9.475 | 4.662 | 7.465 | 51.979 | 6,576 |
| Prepared, shifted | 10.075 | 50.473 | 9.270 | 15.604 | 93.141 | 95.858 | 146.524 | 6,576 |

| Archive and JAR times | Ready, trials 1–3 | Total, trials 1–3 |
| --- | --- | --- |
| Portable, matching | 97.383, 88.308, 89.707 | 104.856, 95.639, 97.447 |
| Portable, shifted | 92.520, 89.690, 95.608 | 100.172, 96.268, 101.987 |
| Prepared, matching | 46.135, 44.678, 44.384 | 53.601, 51.591, 51.979 |
| Prepared, shifted | 49.816, 50.666, 50.473 | 144.288, 146.524, 150.689 |

For the portable index the medians differed by 2.725 seconds and the trial ranges overlapped. With no saved model, every recipient imported the build once and IntelliJ processed 11,963 changes during indexing. Every prepared recipient logged `CURRENT` twice, processed 6,519 changes during indexing and started no Gradle daemon. The independent configuration, Tooling API and import callback counters were all zero on those six runs.

Neither format queued any library or JDK files. All 12 reports matched the fresh import byte for byte. The diagnostic checks again found one deprecation warning and no errors in the edited file. The separate Kotlin scripting diagnostic was present throughout.

On this project, use the private prepared archive at its original path when dependency files and their timestamps can be reproduced. If a cache transfer rewrites all the library times, the portable index can give a faster first answer despite importing Gradle. Those are separate observations from the comparison of three matching dates above.

## When Gradle cache files are missing

The settings tracker can report `CURRENT` after a required JAR has disappeared. On the same preview and source revision, I moved the four transform directories out of the disposable Gradle cache. I also tested an older prepared model whose 745 JARs had moved to new transform paths. In both cases the Host reused the saved model, ran no Gradle configuration and returned an incomplete affected report. The command exited successfully. A separate `kast diagnostic check --path "$edited" --json` found 23 compiler errors in the edited file, including nine unresolved imports and twelve unresolved references.

I added two checks. During workspace creation, Kast checks the Gradle cache paths it recognizes in the saved project library table. When a required JAR is missing it transfers only the portable index. This keeps the private model in the snapshot for a later compatible restore. The Host still decides whether an installed model is current. It checks the Gradle cache JARs used by project and module dependencies. Missing sources, documentation and unbuilt project outputs do not force a reload.

I rebuilt the management CLI and Host on `625ae2b57` with these checks and retrained the CLI's Java class archive. The following individual observations use the direct affected command and the same edit as above. Total includes ZIP import. The compiler check ran after the timer. Every response matched the fresh-import reference and every compiler check reported zero errors.

| Files at restore | ZIP import | Gradle configurations | Library files queued | Content loads | First report, seconds |
| --- | ---: | ---: | ---: | ---: | ---: |
| Same library paths and files | 8.573 | 0 | 0 | 6,576 | 50.778 |
| Absent, Gradle recreated the original paths | 9.237 | 1 | 0 | 18,481 | 100.115 |
| New paths, model from before the transform change | 10.885 | 1 | 257,889 | 276,370 | 164.554 |

The last two starts used only the indexes from the prepared ZIP. Restoring the version 1 ZIP with missing files took 100.632 seconds in a separate control. With matching transform paths and times, recreating the JARs during the initial Gradle import still saved the expensive library indexing pass.

### If the workspace was already open once

In an intermediate build I checked for missing binaries in the Host alone. Gradle recreated all 745 missing files, but the same 23 errors remained. A probe found that IntelliJ's local file system could see none of the recreated JARs after import. Refreshing those paths made all 745 visible and triggered another scan. That run took 192.941 seconds through the matching report. The early check avoids discarding library indexes during project open.

For the installed workspace check I first restored with all libraries present, waited for readiness and stopped the Host. I then moved the transform directories aside and started the timer. On opening the existing project, the Host logged `CACHED_LIBRARY_UNAVAILABLE`, imported once and refreshed the 745 recreated JARs. IntelliJ queued 257,889 library files. The correct answer took **174.604 seconds** including indexing. The edited file had zero compiler errors. The initial restore and the diagnostic check were outside the timer.

## Other reasons to import again

Each row below was a separate run on the `0.0.5481` candidate. I used the log of the first comparison to make the late edits while the Host was still opening. In each case the Host reached readiness and the next symbol query found the correct declaration and name offset.

| Change | Managed checks in order | Gradle configurations |
| --- | --- | ---: |
| Keep the existing Gradle user properties intact | `CURRENT`, `CURRENT` | 0 |
| Change an existing Gradle user property after the first check, keeping size and modification time | `CURRENT`, `INPUTS_CHANGED` | 1 |
| Create a previously absent Gradle user properties file after the first check | `CURRENT`, `USER_PROPERTIES_UNAVAILABLE` | 1 |
| Change the project's Gradle properties after the first check | `CURRENT`, `INPUTS_CHANGED` | 1 |
| Change the project's Gradle properties before restoration | `DIRTY` | 2 |
| Edit `build.gradle.kts` before restoration | `DIRTY` | 2 |
| Change a Gradle import environment variable before restoration | `IMPORT_IDENTITY_CHANGED` | 2 |
| Add `org.gradle.java.home` to a build first linked with the default JBR | `DIRTY` | 2 |
| Restore a build originally linked with an explicit, unchanged `org.gradle.java.home` | `CURRENT`, `CURRENT` | 0 |
| Change that declaration from JetBrains Runtime to Temurin 25.0.4 | `DIRTY` | 2 |
| Open the same revision in a worktree at a different canonical path | `NO_IMPORTED_MODEL` | 1 |
| Restore a portable fallback exported with the project's Gradle cache missing | `NO_IMPORTED_MODEL` | 1 |

Where two configurations are shown, a genuine import was followed by another reload after a late event. The extra comparison applies only to an open that started with a verified saved model. It does not acknowledge pending events on behalf of a new import.

Changing a property and changing the JVM were separate tests. Adding `org.gradle.java.home` to a project first linked with a fixed JetBrains Runtime SDK invalidated the model, but the existing IntelliJ link still chose that SDK. I prepared a second archive with the property present from the first import. Its link recorded `#GRADLE_JAVA_HOME`. Changing that declaration started the Gradle daemon on Temurin, as confirmed by its log, and queued 42,747 JDK files for indexing.

The relocated worktree retained the original model in the shared snapshot but received only the index. When I removed the stopped producer's Gradle cache before export, `--include-project` produced a 437,099,844-byte version 1 ZIP with no project storage. Both recipients queued 6,497 module files and zero library or JDK files.

I also ran six invalid archives through `kast index import` after installing a valid prepared seed. A changed IDE digest, store root or Gradle home each produced `MISMATCHED`. A traversal entry and a trust file each produced `ENTRY_REJECTED`. Removing the declared Gradle `cache.data` file produced `STORAGE_INCOMPLETE`. The seed record and hashes of the installed indexes stayed unchanged. No failed import left a workspace or staging directory.

## First worktree while the original Host runs

Saving a local index cut the median from **190.404 to 71.253 seconds**. No index download was involved. Each trial began by preparing and stopping the original checkout and removing the disposable store's snapshot. I reopened it, confirmed that its Host was ready, then timed `git worktree add --detach` through `kast workspace wait` in a new checkout at the same revision. The same original Host was still running after stopping the worktree's Host. Both groups returned the expected file and name offset for `KastDirectToolSession`.

| Original Host at checkout | Ready, trials 1–3 | Median ready | Median scan | Median index | Median next symbol query |
| --- | --- | ---: | ---: | ---: | ---: |
| Release, no snapshot | 182.218, 202.131, 190.404 | 190.404 | 17.081 | 132.258 | 1.713 |
| Candidate, saved copy | 70.987, 71.253, 71.411 | 71.253 | 6.545 | 14.344 | 1.675 |

Each new path needed one Gradle import and queued 6,497 module files. Without a snapshot, it also queued 544,181 library files and 26,209 JDK files. All three local copies produced `SNAPSHOT_SEEDED` with zero library and JDK files queued.

The original checkout paid the capture cost on restart, before the worktree timer. From staging-directory creation through publication, filesystem events measured 3.898, 3.351 and 3.825 seconds. The median time to reopen the original checkout was 21.451 seconds with capture and 20.523 without. Capture is part of the reopen interval. Each copy contained 828 files under `system/caches` and `system/index`, totaling 990,287,579 to 990,320,043 bytes. The names and SHA-256 of every file matched the stopped source. The storage was recently read. Slower disks may take longer.

The fallback runs only when cloning is unsupported and a usable snapshot is missing. It skips a copy over 1 GiB or half the available space. A running Host that has never stopped cannot provide a local snapshot. For that case, import a compatible index before opening the worktree.

## New worktree with a stopped sibling's model

A new worktree can start from the imported Gradle model of a stopped sibling. In one trial the worktree Host was ready in **14.2 seconds** instead of 42.0 and 47.0 seconds, because it did not run Gradle sync.

The CLI copies the sibling's selected project files beside its index and writes a relocation record. Before the project opens, the Host moves every path from the sibling's root to the new root, including the binary external model. IntelliJ then loads the modules from the moved module files. It has no workspace model cache, so its project tracker marks the project dirty and keeps no input checksums. The Host compares the current Gradle inputs with the sibling's checksums instead. When they match, it tells the tracker that the project is synchronized.

I ran the trial on installed build `0.0.5497`, with the Host and distribution contract JARs of this change in the worktree container. The worktree was at the same revision as the sibling. A script did the CLI step on the stopped worktree: it removed the worktree's own project storage and wrote the sibling's model files and the record. I then timed `kast workspace wait` to readiness.

| Start | Reuse outcome | Gradle sync | Ready |
| --- | --- | ---: | ---: |
| No model | `NO_IMPORTED_MODEL` | 26.6 | 42.0 |
| No model | `NO_IMPORTED_MODEL` | 29.2 | 47.0 |
| Moved sibling model | `CURRENT`, from 58 moved checksums | – | 14.2 |
| Next restart of the same worktree | `CURRENT`, from the tracker | – | 11.9 |
| The worktree's own model | `CURRENT`, from the tracker | – | 12.1 |

After the moved open, `kast find admitManagedImportReuse` returned the declaration and both uses.

These are single trials, and the CLI step was a script. Unit tests cover the CLI copy. If the sibling's Host runs, the new worktree receives the model that the repository snapshot slot saved at the sibling's last stop. The Host compares that model's build inputs with the worktree's, as for a stopped sibling. The moved model can name build-output JARs that a fresh worktree does not have yet. In this repository it named 734 such JARs under the relation adapter's native test output. IntelliJ treats them as missing roots, and the next real import drops them.

## Optional download for the first checkout

The optional index cut the median time to the first complete report from **201.237 to 116.905 seconds** including the download. That saved 84.332 seconds (41.9%). The public image contained a 432,804,764-byte index layer. The command accepted it under the 1,000,000,000-byte limit and skipped every Gradle layer.

I used preview `0.0.5481` for both groups in a Linux x86-64 container with `HOME=/root` and the default store and Gradle paths. The checkout was at `/lab/work/kast`. The Gradle distribution and dependencies were present. I used a separate dry run to prepare the local transforms and checked that the cold reference still matched. The machine kept its installation, JDKs and Gradle home between trials. Workspaces, snapshots and running processes were cleared. I varied the order. The first and third pairs began with the download. The second began without it.

```sh
CLOUD_SEED_IMAGE=ghcr.io/amichne/kast-cloud-seed:bfe9df2f4b6fba31b3882357c6ec45982b2fe9ea \
  config/cloud-seed/kast-cloud-seed restore-index /lab/work/kast
```

The script downloaded the index from GitHub Container Registry and invoked the installed `kast index import`. It left the Gradle properties intact. I checked that there was one portable snapshot, no project model and no workspace before the request. I disabled networking for each analysis and used the same Kotlin edit, wait and affected commands. Times below sum the optional command and the interval from the edit through the response. They exclude installation and container startup.

| Condition | Download and import | Wait | Ready | Scanning | Indexing | Affected | Total |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| No index | – | 194.379 | 194.388 | 17.945 | 131.239 | 6.845 | 201.237 |
| Public index | 34.175 | 75.906 | 110.094 | 8.004 | 15.566 | 6.811 | 116.905 |

| Condition | Download and import, trials 1–3 | Ready, trials 1–3 | Total, trials 1–3 |
| --- | --- | --- | --- |
| No index | – | 190.463, 194.388, 198.125 | 197.004, 201.237, 205.633 |
| Public index | 34.175, 39.861, 22.580 | 110.094, 119.392, 97.628 | 116.905, 126.646, 103.967 |

The script separately reported 20, 21 and 11 whole seconds for transfer and verification and 9, 12 and 8 for ZIP import. The elapsed command times above also include registry requests, unpacking the layer and cleanup.

All six reports matched the cold reference. Each configured Gradle once and queued 6,497 module files. The public index cut the library and JDK queue from 570,390 files to zero. The Host still scanned the roots.

The savings within each pair were 80.099, 74.591 and 101.666 seconds. The headline saving of 84.332 seconds is the difference between the two group medians.

Once the snapshot was available, the median time through analysis was 82.730 seconds. On this machine the download pays for itself on the first checkout when the **whole restore command** takes under about 119 seconds. A local snapshot avoids the transfer altogether. One compatible import can serve several worktrees.

This registry comparison used the same library transform on both sides. A published seed made before the timestamp change can still need to index the new transform paths. The [older model control](#when-gradle-cache-files-are-missing) shows the cost of that transition. The new build and its archives stayed local.

Readiness came from `kast workspace wait`. The sampled progress file sometimes still showed indexing when the command returned. Each retained trial required a complete report and a `SMART` Host exit record. I excluded a setup failure with no `uv` executable and two early measurements stopped by assertions on the progress file. One stopped before the query. The other returned the correct report but stopped before saving the full timing record. I repeated both.

## Runtime assembly during a Linux upgrade

In three trials per condition, copying verified local runtime files saved **9.494 seconds** at the median. This is one step of an upgrade. It excludes the download, activation and workspace preparation.

| Source of runtime files | Seconds, trials 1–3 | Median seconds |
| --- | --- | ---: |
| Release ZIPs | 18.167, 14.874, 13.043 | 14.874 |
| Verified local copies with ZIP fallback | 8.396, 4.502, 5.380 | 5.380 |

The installer's `composeRuntime` assembled preview `0.0.5481` from verified release archives. Preview `0.0.5469` was its only donor. The two shared 942 of 947 regular files by path, SHA-256 and executable flag, or 1,564,140,686 of 1,579,099,703 bytes. I used a fresh destination for each trial and alternated which condition ran first in each pair. One condition returned the previous Linux result, `ErrUnsupported`, for every copy attempt. The other used the production Linux implementation.

All six trees matched the installed release by name, contents, mode and symlink target. The check ran outside the timer. The installer still checks each copied file against the target manifest inside the timer. With no matching runtime, or when the kernel cannot open the source safely, it extracts from the verified archive.

### Full upgrade reference

An earlier run on the same machine measured `kast upgrade --commit` through `kast workspace wait` on Kast at `5038d1d0a9d96e51a54ce103326b0c1327ce3799`. These upgrades went from preview `0.0.5468` to `0.0.5469` before the installer changes. Gradle dependencies were available. Each run then resolved `KastDirectToolSession`.

| Starting state | Ready in seconds, trials 1–3 | Median ready | Median scan | Median index | Gradle imports per run |
| --- | --- | ---: | ---: | ---: | ---: |
| No workspace or installer cache | 215.185, 300.293, 227.598 | 227.598 | 15.439 | 131.031 | 1 |
| Saved workspace and cached runtime base | 52.658, 54.850, 56.928 | 54.850 | 12.113 | 0.623 | 0 |

Both the installer cache and workspace changed between groups. The runtime assembly saving above applies to a single stage with a compatible local donor. Subtracting it from these earlier end-to-end results would mix different releases and starting conditions.
