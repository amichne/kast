# Kast in a development session

Measured on Linux x86-64. The primary comparison uses developer release `0.0.5490`, main at `8e736a8a82ba4c3b51f92dc10cb67cd85b7ac5ab`. The initial work began on `0.0.5484` at `625ae2b5730adf09e17b1cf43073f8107a4382d7`. Main advanced during the investigation. Tables for the earlier release are labeled separately. The [runner and checks](../../experiments/footprint/README.md) describe how to repeat the measurements.

## Preliminary review snapshot

The review branch contains the Gradle lifetime and progress changes. The measurements below distinguish the three-minute candidate from the one-minute pilot. Native heap and index page release are experiments only. More repetitions, larger builds, constrained environments and the full raw archive are still in progress.

### First one-hour pair on 0.0.5490

The developer release and the same installation with both changes each ran for an uninterrupted hour without a Kast request after the first verified query. These are **one observation per version** (`ib1` and `ia1`). Both were in one shared cgroup alongside other developer workloads. The five-to-fifteen minute window had no other native preparations. These values are useful for comparison across investigations. Treat them as preliminary.

| Time after query | Main PSS MiB | Candidate PSS MiB | Main anonymous MiB | Candidate anonymous MiB | Main / candidate processes |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 1 min | 2,785 | 2,336 | 2,185 | 2,043 | 4 / 4 |
| 5 min | 2,332 | 1,716 | 2,194 | 1,458 | 4 / 3 |
| 15 min | 2,272 | 1,650 | 2,199 | 1,460 | 4 / 3 |
| 30 min | 2,251 | 1,612 | 2,202 | 1,462 | 4 / 3 |
| 60 min | 286 | 253 | 274 | 238 | 1 / 1 |

Gradle recorded an idle timeout of 10,800,000 ms on main and 180,000 ms on the candidate. The new daemon expired 181.4 s after the import. From minute five to fifteen the trees used 17.25 and 9.55 CPU seconds respectively, or 2.88% and 1.59% of a core. Hourly time-weighted PSS was 1,309 and 992 MiB. Both Hosts exited after the default idle period. The coordinator stayed resident. The next correct query took 17.00 and 17.22 s respectively with the saved model and one cumulative configuration on each. Do not assign the entire difference in PSS to the daemon. The JVMs committed different amounts and the kernel reclaimed file pages during concurrent work.

### Price of a live build change

One follow-up pair (`cb4` and `ca4`) measured a real addition to the dependency graph after two minutes, an immediate second addition, then a third addition after four more minutes. Each query had to resolve the newly introduced symbol across modules and diagnostics had to be clean.

| Time to verified caller | Main s | Three minutes s | Main CPU s | Three minutes CPU s |
| --- | ---: | ---: | ---: | ---: |
| After two minutes | 7.82 | 6.67 | 19.08 | 16.95 |
| Immediate next change | 6.26 | 6.40 | 15.46 | 17.25 |
| After another four minutes | 6.07 | 21.98 | 14.33 | 50.06 |

The first three imports used one daemon on the candidate. The last needed a second process. All four used one daemon on main. An expired daemon has a substantial cold-start cost for build changes, even though source-only affected analysis continues to work. If a tool intentionally uses a developer's Gradle home, check JDK identity and locale before assuming the existing daemon will be reused. An external-home run with matching JVM criteria used one PID for four Gradle builds and the import. A pressure run with different criteria lost a developer daemon to Gradle's own memory-pressure policy and failed the PID-continuity check.

### Open investigations

- In an instrumented Host, an idle JBR shrinking collection reduced the committed heap from 514 to 279 MiB. Anonymous PSS fell by 236 MiB. The pause took 590 ms. In another trial, flushing cached index pages reduced the NMT Other category by about 252 MiB without a corresponding fall in anonymous PSS. Both observations need replication and a larger-workspace latency check.
- A 4 GiB offline guest ran the build, indexed, returned the expected caller and affected answers and passed the concurrent test. Its staging script had left an empty external Gradle properties file. The native tracker has no usable checksum for that file and refused reuse on restart. The corrected staging script removes the file in the offline copy. The validation rule is unchanged. Capacity is still being measured.
- The full Kast checkout had 4,501 Kotlin files. An initial run with an external Gradle init script required another import on reopen. The next experiment puts the platform input setup inside the measured checkout. Both this script and the zero-checksum file are important controls when comparing restoration results.
- All worktrees on one shared Gradle home use the same import daemon. After the daemon expires, the first import of each new worktree starts a new daemon. The memory saving therefore occurs once, and the start cost can occur once for each worktree. Before you keep three minutes, measure a burst of new worktrees that starts after an idle interval longer than the daemon lifetime. The [worktree measurements](workspace-startup.md#first-worktree-while-the-original-host-runs) used builds without this lifetime. The runner has no mode for this burst yet.
- The matching developer release logged a Kotlin scripting registrar error for `CollectAdditionalSourcesExtension` on both versions. The tested answers were checked separately. These trials do not establish scripting-plugin compatibility.

The focused JVM suites passed 587 tests across managed launch, distribution and Host. The portable checks passed 28 suites. The IntelliJ native fixture suite is unverified because the matching test framework could not be downloaded. No release qualification is implied.

## What changed

- The managed launch selects the existing IntelliJ external system idle timeout for a Kast-owned shared or private Gradle home. Gradle expires a newly started daemon after three idle minutes, subject to its own periodic checks. Gradle controls the transition and checks for work. Kast sends no new stop request, probes no registry and writes no Gradle properties. A caller-selected external home keeps its connector settings. Ownership comes from the admitted profile and its recorded home, independently of the availability of a dependency snapshot.
- Managed Host progress still observes preparation, external resolution, scanning and dumb mode every 500 ms. Only scanning or indexing an open project uses the estimated queue size. Avoiding the flow subscription while SMART removes up to 120 queue observations per project per minute. Unchanged facts reuse the previous successful record without requesting a timestamp. A failed write remains retryable.
- The model fingerprint, file refresh, import, readiness, trust, workspace locks and query code are unchanged. So are the heap policy, collector, idle Host deadline, coordinator lifetime, runtime contents and store formats.

The Gradle setting reaches the connector through IntelliJ's `ExternalSystemExecutionSettings`, Gradle connector parameters and `GradleConnector.daemonMaxIdleTime`. The daemon log records its actual timeout and reason for exit. Compatibility with a future platform version should be checked from that log. This setting cannot shorten the lifetime already chosen by an existing daemon. Shutdown of a Host can still close its Gradle connections earlier.

## Experiment design

The machine exposed five logical CPUs with a four-CPU cgroup quota and 16 GiB of cgroup memory. It ran on overlayfs without file cloning. Kast used IntelliJ 263.8311.190 and JBR 25.0.5.1. The native Gradle homes included proxy and trust store settings. The primary comparison used the shared JBR for imports and Temurin 25.0.4 for a developer build. The external-home and first release experiments used Temurin for both. A caller's own Gradle build used a separate copy unless the experiment selected an external Gradle home. The fixture is a real Gradle 9.9.2 project with two Kotlin/JVM 2.4.21 modules. The test task compiles and runs a JUnit Jupiter 6.1.3 test. The fixture's root script appends to an external file on configuration. Native import callbacks and current model markers provide independent checks.

Each trial used a new private HOME, release installation, Git checkout and workspace store. The dependency-controlled trials copied the same quiescent Gradle wrapper and cache inputs to each home. The primary seed covers just this fixture after two clean test runs. A separate development seed of about 1.7 GiB includes dependencies and transforms for other builds. The raw trial list identifies the seed. These bytes count toward the footprint of this machine. The installer and initial preparation are separate. No trial drops the kernel page cache. The installed Control libraries were replaced in the candidate's disposable installation and its class data archive retrained. The local Host overlay contains only classes built from `HostProgressRecords.kt`. The platform libraries for local compilation came from the matching verified distribution because JetBrains artifact downloads returned HTTP 403.

### Attribution and units

- Memory and storage use binary MiB and GiB. Memory is proportional set size (PSS) from Linux procfs, summed across processes sampled together. The peak is the largest simultaneous observation in one stage. A separate child subreaper follows detached JVMs, native launchers, Gradle, Kotlin, workers, the coordinator and file watchers. PID and start tick identify a process. The sampler is outside the measured tree.
- Private clean plus dirty includes clean private file mappings. Anonymous and file-backed PSS describe how pages are backed. File-backed PSS overlaps filesystem cache. Shared clean counts are per mapping. Do not add these quantities to the PSS total. A stopped Host can release private pages while the OS keeps clean file pages cached. Reserved virtual address space, JVM committed memory and resident memory answer different questions.
- The cgroup covers the entire environment, including the sampler, concurrent experiments and unrelated services. Its current usage, anonymous memory, file cache, inactive file pages, kernel memory and CPU provide context and a pressure check. Inactive files are potential reclaim, with no guarantee of eviction. No root cgroup delta is billed exclusively to Kast.
- The sampling target was 150 ms during commands and ten seconds during idle intervals, plus procfs overhead. Process and thread maxima and PSS peaks are lower bounds. Timings include command startup and observer contention. Idle CPU is a percentage of one core over the preceding interval. Disk reads and writes describe kernel block I/O. Page-cache hits can yield zero reads. Waited child accounting captures CPU and block I/O of many short-lived commands missed by samples. The earliest pilots can undercount CPU. Their sampled I/O can double count a child when its parent waits for it, so the summaries leave those I/O cells blank. Directory totals use allocated blocks. Content hashes only bound possible duplication.
- Diagnostic runs use Native Memory Tracking (NMT), GC logging and selected `jcmd` observations. Attaching, especially requesting a full collection, perturbs latency. Ordinary session and idle runs avoid those interventions. The separate forced collection is a diagnostic of reachability at a point in time.

## Storage and ownership on 0.0.5484

The initial release installation used 2,250 MiB with no resident Kast processes. The download store held 597 MiB, the frontend and Control 106 MiB and the runtime 1,547 MiB. Of that runtime, regular files in IntelliJ plugins accounted for 817 MiB, libraries 462 MiB, the bundled JBR 181 MiB and Kast's plugin directory 42 MiB. Those categories omit directories and smaller components. Kotlin, Gradle and Java alone were about 444, 207 and 107 MiB respectively. The bundled plugin list also included JNA, test runner, version control, properties, structure view, XML, artifact resolution and Gradle for Java. A plugin that does little during this fixture may still be a dependency of supported project models. No evidence established that a removable component was large enough to justify a new distribution.

The initially empty dependency cache grew into a 614 MiB Gradle home after the first import. This included the extracted wrapper distribution (147 MiB), the module cache (44 MiB), transforms (174 MiB), generated Gradle API JARs, Kotlin DSL caches and ancillary files. The 129 MiB distribution ZIP used to prime the wrapper was gone. Gradle owns that installation. The initial workspace used about 337 MiB, including 137 MiB for the index directory, 157 MiB for system caches and 42 MiB for the profile. Model data under `system/projects` was below 1 MiB. The prepared import added a shared seed of about 229 MiB, and the next workspace creation had enough local data for the 44 MiB dependency snapshot. The temporary producer, reference and user-selected ZIP are separate from the installed store.

On the compatible upgrade from developer `0.0.5481` (`bfe9df2f4b6fba31b3882357c6ec45982b2fe9ea`) to `0.0.5484`, all three new generations recorded `CURRENT`. Each reindexed 61 files with content loading, versus 28,389 initially. No new Gradle process was sampled during the first query on the new build. Both callers resolved correctly.

| Upgrade measurement | Before | After | Additional |
| --- | ---: | ---: | ---: |
| Runtime store, MiB | 1,547 | 3,095 | 1,547 |
| Workspace states, MiB | 336 | 673 | 337 |
| Shared project JDK, MiB | 182 | 182 | 0 |
| Download store, MiB | 597 | 597 | <1 |
| Whole installation and store, MiB | 4,833 | 6,718 | 1,885 |

These are medians after a query on the old release and after stopping the new release. With concurrent compilation during the upgrades, the upgrade command took 33.6 s and the first verified new query took 34.9 s at the median. This is a storage and compatibility test. It has no candidate upgrade result.

The third inventory found 1,488 MiB of identical logical bytes across runtime roots and 181 MiB between the runtime JBR and shared SDK roles. The two generations of the workspace shared 30 MiB of identical index files, 65 MiB of identical cache files and 27 MiB of identical profile files. These are overlapping upper bounds. The [Go installer](../../control-go/internal/install/runtime.go) already looks for matching content in stored runtimes, tries a filesystem clone and verifies the destination against the new manifest. The [workspace seed implementation](../../kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/WorkspaceSeedClone.kt) also tries native cloning. The measured filesystem refused reflinks. A single file with two hard links would expose writes and permission changes across trust and repair boundaries.

The [shared JDK store](../../kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/SharedJdkStore.kt) gives a JDK with the same content a stable path across runtime generations. This preserves project SDK identity and reduces avoidable changes of Gradle daemon criteria. The [read-only Gradle snapshot](../../kotlin/distribution/managed/src/main/kotlin/io/github/amichne/kast/distribution/managed/SharedDependencyCache.kt) validates the source generation around the copy. Pointing a read-only reader at the live writable tree would discard that guarantee. A snapshot made from an already populated development cache matched about 320 MiB of writable modules by content. A new empty cache had no such snapshot at first indexing.

Runtime provenance includes the component archive. The active download store contained a 456 MiB base ZIP, a 102 MiB setup archive, a 39 MiB component ZIP and a qualification receipt. Keeping the active generation supports offline reuse and recovery. Old workspace generations and recorded runtimes require reachability checks under lifecycle coordination before removal. A worktree path that is temporarily unavailable does not prove abandonment. No automatic deletion or archive retention change is included.

## Fidelity checks

The two-module fixture starts with `kast workspace wait` and a complete compiler-resolved callers query. The query requires both `Kept.kt` and `Removed.kt` in the other module with their exact qualified identities, no omissions and no failed evidence. The edit changes the body of `Ledger.record` and inserts `bonus` with a call to `record`. Each `kast-recipe affected --base HEAD --json` must return both changed functions, the two unchanged production callers on line 5, one in-diff use and no incomplete items. The independent reference is a new workspace on the edited checkout with the stopped producer and all of its seeds moved aside.

| Stage in a single session | Root script executions, cumulative | Successful imports in the selected store | Evidence |
| --- | ---: | ---: | --- |
| Fully indexed producer | 1 | 1 | Both callers resolved |
| Source edit | 1 | 1 | Complete affected report |
| Empty recipient with edited sources | 2 | 1 | Fresh import, reference bytes |
| Import prepared ZIP into another empty store | 2 | 0 | No active project yet |
| First affected read after restoration | 2 | 0 | Current model, same bytes |
| Stop and repeat | 2 | 0 | Current again, same bytes |
| Change Gradle project version and prepare | 3 | 1 | Dirty model, import required |
| Commit only the build input and query the remaining source edit | 3 | 1 | Same report |

The complete fixture report, including its trailing newline, has SHA-256 `147e221ce670e72a5c39c8194fe410f77e23f4ac030fdab98738caf442f0883a`. A saved model avoids another Gradle run only while its checks pass. The first read still opens the project and verifies the native state. A scan with no files loaded for content indexing is a measured outcome of those checks. A portable index alone does not establish a current project model in a different checkout.

## Empty dependency cache on 0.0.5484

The earlier release trials below used the one-minute pilot timeout.

These are medians of three alternating pairs (`n1–3`, `t4–6`), with no preinstalled release. The Gradle wrapper ZIP was present and verified, with no extracted distribution or cached dependencies. The Host downloaded the dependencies. The installer had no candidate modifications at install time. This series ran alongside other idle Hosts. Its timings include CPU and cache contention. The data support the restoration advantage, with insufficient evidence to attribute small wall-clock differences to either change. Warm results use each trial's median of five verified queries.

| Step | Main s | Local s | Main peak MiB | Local peak MiB | Main CPU s | Local CPU s |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Install | 39.57 | 40.72 | 233 | 240 | 31.93 | 32.64 |
| Cold workspace ready | 67.04 | 66.28 | 2,893 | 2,915 | 193.97 | 194.09 |
| First callers | 4.08 | 3.14 | 2,991 | 2,997 | 11.50 | 6.99 |
| Warm callers | 0.248 | 0.185 | 3,000 | 3,015 | 0.49 | 0.50 |
| Affected after edit | 0.803 | 0.712 | 3,022 | 3,043 | 1.96 | 1.45 |
| Prepared export | 8.80 | 8.73 | 3,214 | 3,238 | 12.18 | 11.91 |
| Fresh import to affected | 36.89 | 39.35 | 2,630 | 2,734 | 124.35 | 130.75 |
| Load prepared archive | 2.02 | 1.90 | 449 | 462 | 3.32 | 3.07 |
| First affected after load | 15.06 | 15.29 | 1,464 | 1,475 | 34.11 | 34.24 |
| Affected after stop | 15.07 | 14.30 | 1,311 | 1,465 | 28.28 | 28.91 |
| Invalidate and prepare | 31.87 | 35.32 | 2,137 | 2,324 | 76.01 | 86.86 |
| Affected after import | 3.34 | 3.55 | 2,197 | 2,364 | 6.09 | 5.57 |

The archive plus first correct affected result took **17.08 s on main and 17.18 s locally**. Each archive was about 53.5 MiB. All six initial producers indexed 28,389 files with content loading. The recipients' native logs recorded scans of 30,941 files across the measured opens with zero content loads. Every affected result matched the fresh import. The default and local runs issued the same number of imports. Invalidation after a stop was 3.45 s slower at the local median in this set. Both variants needed a new daemon, since both had already stopped the importing Host. This comparison cannot measure the cost of expiring a live Host's warm daemon.

For the local runs, installation wrote 2,260 MiB of accounted block I/O, initial preparation 1,192 MiB and the prepared archive import and first read 229 MiB and 341 MiB respectively. Reopening after a normal stop wrote 2.2 MiB, the edited affected call about 0.2 MiB. Warm reads usually reached the page cache. The total store after the first query was 3,382 MiB on both variants. The local maximum thread count at cold readiness was 236 at the median, with a median maximum of five simultaneous processes during preparation and seven during edited affected analysis.

## One-hour pressure trials on 0.0.5484

The earlier three trials per version (one-minute pilot) used separate installations, a larger development cache and concurrent experiments in the same memory cgroup. The six Hosts exited by themselves 1,810–1,830 seconds into the hour, to the resolution of the ten-second sampler. These runs show the distinction between memory that the kernel can evict and private anonymous memory. The medians in each column are independent.

| Minute | Main PSS MiB | Local PSS MiB | Main anon MiB | Local anon MiB | Main Gradle MiB | Local Gradle MiB |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 2,697 | 2,021 | 2,107 | 1,647 | 572 | 0 |
| 5 | 2,315 | 1,761 | 2,113 | 1,577 | 573 | 0 |
| 15 | 2,141 | 1,671 | 2,115 | 1,580 | 573 | 0 |
| 30 | 2,150 | 1,622 | 2,128 | 1,585 | 574 | 0 |
| 60 | 261 | 265 | 252 | 254 | 0 | 0 |

One local import daemon was still present at one minute. Gradle recorded expiration at 60.8, 65.7 and 69.5 seconds after import. Median time-weighted PSS over the full hour, including the coordinator after Host exit, was 1,241 MiB on main and 1,019 MiB locally. The first successful cross-module query after the hour took 16.10 s and 16.39 s respectively. All six workspaces retained one root script execution. File-backed memory fell substantially under pressure. Main's anonymous PSS stayed near 2.1 GiB until the Host exited.

## Selecting the Gradle lifetime on 0.0.5490

The first implementation asked for a one-minute lifetime. Its three daemons expired 61.3–68.5 s after finishing their imports. This saved memory during a two-minute pause, but it made a short sequence of build edits expensive. To test that case, each trial added a new Gradle subproject, a dependency and a Kotlin call into that module. The stopwatch covers both `kast workspace wait` and resolving the new caller, since the first request alone could finish before the new module was usable. The caller had to resolve in the right file with clean diagnostics. The subsequent change added another subproject immediately.

| Median of three | Main, cb1–3 | One minute, ca1–3 |
| --- | ---: | ---: |
| Gradle PSS after two minutes, MiB | 677 | 0 |
| Affected after a source edit, s | 1.58 | 1.16 |
| First build edit to correct result, s | 6.44 | 20.80 |
| First build edit, CPU s | 16.03 | 48.27 |
| Next build edit to correct result, s | 8.99 | 5.92 |
| Next build edit, CPU s | 16.46 | 14.99 |
| Imports per daemon in each trial | 3 | 1, 2 |

All six produced the fresh reference bytes after the source edit and still had one root configuration at that point. The first build change took 5.65–18.91 s on main, including a contended trial alongside another preparation. It took 17.54–21.91 s locally. CPU time and the log of actual Gradle invocations show the penalty more clearly than the wall time. The immediate second import used a warm daemon in every trial. This motivated a three-minute grace period. A build change after expiry still pays the cold-daemon cost. Source changes alone do not have this penalty.
