# Reusing a Gradle model at a different cloud checkout path

On a fresh Kast checkout, the private archive reduced median time from local ZIP import through readiness by **72.21 seconds (50.8%)** compared with a portable index, a 2.03× speedup. With the same generated Kotlin sources already present in both workspaces, it saved **69.49 seconds (48.0%)**.

The producer and recipient used different checkout names and directory depths. The original path was absent. Store, Gradle home, dependency caches and IDE paths stayed fixed. The public cloud image still carries a portable index. The faster path uses a private archive exported with `kast index export --include-project`.

## Fresh checkout

Each cell gives the median in seconds and the median absolute deviation across six measured rounds. Each endpoint uses its own measurements.

| Archive | ZIP import | After import to ready | ZIP to ready | ZIP to first complete query |
| --- | ---: | ---: | ---: | ---: |
| Portable index v1 | 16.27 ± 0.81 | 125.42 ± 2.40 | 142.10 ± 4.00 | 145.73 ± 4.07 |
| Fixed-path model v2 | 18.08 ± 0.53 | 125.35 ± 3.41 | 142.45 ± 3.85 | 145.96 ± 3.97 |
| Relocatable model v3 | 17.56 ± 1.52 | 52.33 ± 3.65 | 69.89 ± 5.46 | 73.08 ± 5.96 |

Compared with the portable index, relocation saved 62.64 to 84.40 seconds per pair through readiness. Compared with the older private archive, it saved 72.56 seconds at the median (50.9%). At a new checkout path the old archive could supply only the index. For an environment that has already imported the ZIP, the median saving over the portable index was 73.10 seconds.

## What changed at startup

IntelliJ had the source roots when it opened the relocated model. The Host checked 58 tracked inputs, synchronized the Gradle tracker and reported `CURRENT` on every relocated run. Each baseline ran Gradle once. No measured run queued a library or JDK file for indexing.

The table shows median elapsed seconds and file counts. Scans can overlap a sync. Adding the columns would count some time twice. The sync interval runs from IntelliJ's sync start through Kast's successful import callback.

| Checkout and archive | Sync through callback | Scan | Index | Module files queued | Content loads |
| --- | ---: | ---: | ---: | ---: | ---: |
| Fresh, portable | 70.46 | 11.78 | 24.15 | 6,537 | 11,758 |
| Fresh, fixed path | 68.59 | 11.42 | 25.18 | 6,537 | 11,758 |
| Fresh, relocated | Skipped | 12.20 | 16.11 | 5,996 | 5,996 |
| Generated files present, portable | 70.07 | 11.69 | 26.81 | 6,537 | 11,758 |
| Generated files present, relocated | Skipped | 12.34 | 18.16 | 6,537 | 6,537 |

The portable index starts without project roots. On first link Kast requests source reindexing to repair references that a scan before linking can miss. IntelliJ recorded a median of 5,221 files changed during indexing with the portable archive and 0 with relocation. A content load and a file placed on the scan queue are different measurements.

### Where the remaining time went

After ZIP import, a fresh checkout with the relocated model took 52.33 seconds to reach ready. The first 24.15 seconds covered the configuration check, Host startup and opening the project up to the first scan. In all six runs, Kast moved the model before the scan started and synchronized the Gradle tracker while IntelliJ was scanning. The scan took 12.20 seconds and indexing took 16.11 seconds. The wait returned 0.64 seconds after indexing finished. These are separate medians.

### Controlling for generated files

Gradle created 541 Kotlin DSL sources under `build-logic/build/generated-sources` during the baseline imports. Skipping Gradle left those files absent in a fresh checkout. The entire difference in module queue counts belonged to `build-logic.main`. A model stores source roots. It does not carry the generated files in those roots.

For four additional rounds, both sides started with the same 541 generated files from a separate portable run. File names and SHA-256 digests matched before and after each trial. The queue count of every module agreed. These medians exclude the time to supply those files.

| Archive | ZIP import | After import to ready | ZIP to ready | ZIP to first complete query |
| --- | ---: | ---: | ---: | ---: |
| Portable index v1 | 17.23 ± 0.87 | 127.69 ± 1.26 | 144.92 ± 2.18 | 150.63 ± 2.28 |
| Relocatable model v3 | 18.46 ± 1.55 | 56.98 ± 2.27 | 75.43 ± 4.05 | 78.10 ± 3.75 |

The four paired savings ranged from 62.27 to 77.06 seconds. When analysis requires files normally created by a Gradle import, restore matching files separately or use the portable index.

## Correctness checks

- Every trial returned one complete, exhaustive result for `KastDirectToolSession`, with the donor's name and location. A repeated query agreed. Diagnostics analyzed the recipient's absolute file path and returned no problems.
- After stopping the Host, the saved module, library, SDK, dependency and source-root inventories matched across all arms. The comparison covered 178 modules, 1,379 library class roots, 896 module dependencies and 134 source-root entries. It compared normalized inventories and selected answers. Other queries and build results remain unverified.
- A new Kotlin class present only on the recipient was discoverable with the relocated model. A fresh import agreed on its location and diagnostics.
- The two-module prepared-checkout fixture used Kotlin JVM 2.5.0 in each disposable copy. The branch opened in a deeper, differently named directory. Its first caller query found the added and retained callers and excluded the removed caller. An independent build-script counter recorded no evaluation during relocation. A fresh import returned the same callers and ran the build.
- Changing the checkout's `gradle.properties` kept only the portable index. Changing the Gradle user's properties preserved the checkout digest, then the Host reported `INPUTS_CHANGED` and synced. Both returned correct results.
- A producer under `/tmp` also moved to deeper paths under `/workspace`. One destination contained a space and an ampersand. An early build fell back to Gradle there because it wrote malformed XML. After the escaping fix the same archive passed the Host checks without a sync.

## Measurement scope

Measured on 2026-12-20 with local changes based on `78bcfba1a815bdaf9293e4bf2fe51942a1846489`. The fixture was a clean clone of that revision. A disposable installation of preview `0.0.5692` used the locally compiled management CLI, a retrained class archive and the updated Host relocation classes. All timed trials used the same binaries. The result describes a local candidate.

The machine ran Linux x86-64 with four CPUs, 16 GiB of memory, a 6 GiB Host heap, IntelliJ IDEA IU 263.8311.190, JetBrains Runtime 25.0.5.1, Gradle 9.9.4 and two Gradle workers. The dependency and build caches and the OS file cache stayed available. Installation, network transfer, export and checkout creation were outside the clock.

The three ZIPs came from one stopped workspace. All 831 index and cache entries and the library stamp table matched by decompressed content. Both prepared ZIPs had the same 186 model files. The relocatable ZIP was 438,755,216 bytes, 49 bytes larger than the older prepared ZIP. The portable ZIP was 436,845,118 bytes. Only the new prepared manifest carried the build-input digest.

For each comparison, each arm ran once to warm caches before measurement. The fresh comparison ran all six orders once. The generated comparison ran each order twice. Before each trial the harness cleared containers, snapshots, Hosts, Gradle daemons and checkout outputs. Only the matched comparison then restored generated files. All used local memory-backed ZIP storage. The [individual trials](relocatable-gradle-index.csv) include the warmups, marked separately.

## Repeating a trial

Use matching disposable environments and trusted private storage. Prepare the producer with `kast workspace wait`. Export the default index and a prepared archive with `--include-project` from that settled workspace. The older control came from the original preview. Confirm versions 1, 2 and 3 in the three export manifests. Open the recipient at another path with the same store and Gradle home paths.

```sh
kast index import --input "$ARCHIVE" --workspace "$PWD" --json
kast config show --workspace "$PWD" --json
kast workspace wait --workspace "$PWD"
kast query --workspace "$PWD" --name KastDirectToolSession --in kotlin/apps/control/src/main \
  --source-set main --fields name,location --max-results 2 --json
```

Time the local import with a monotonic clock. Start a second timer at the configuration command and record elapsed time at the end of the wait and again when the query returns. Add the import duration for the two ZIP endpoints. Then repeat the wait and query, run `kast diagnostic check` on the returned file and stop the Host. Check the Host logs, Gradle daemon records and IntelliJ indexing diagnostics before discarding the disposable workspace.
