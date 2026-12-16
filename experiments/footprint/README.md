# Measure a Kast development session on Linux

Use a disposable machine with cgroup v2 at `/sys/fs/cgroup`, readable procfs, a JDK 25 with `jcmd` and `jar`, Python 3.11+, Git, GNU du, curl and the checkout's supported Gradle toolchain. Use an ordinary user inside a disposable container or VM without a systemd user manager. A coordinator started by a separate supervisor escapes the observer's descendant tree. The runner checks for the Linux user manager socket and the result checker requires a sampled Host. Set `JAVA_HOME` and put that JDK first on PATH. Allow at least 12 GiB free disk per active trial plus the source build. Give each trial a new, short absolute path under a private directory. Keep it outside your own project and Kast installation.

The runner creates an isolated HOME, installs the developer release for HEAD and builds a disposable two-module Kotlin/JVM project using the checked-in prepared-checkout fixture and Gradle wrapper. It changes the Kotlin plugin to 2.4.21, uses Maven Central, adds a JUnit test for the initial ledger balance and increments an external counter each time the root build script executes. Each trial runs real commands. There is no mocked index or alternate semantic service.

## Inputs

Pass a **trusted, quiescent, credential-free** Gradle home containing `wrapper/`, `caches/` and optionally `gradle.properties`. The benchmark copies these into the new Kast store to control dependency availability, including the transforms and unrelated cached artifacts. Supply all dependencies for offline `clean test`, including JUnit Jupiter and Platform Launcher 6.1.3. A new install and an empty workspace are separate conditions. This is a cold workspace with populated dependencies and uncontrolled OS caches. Use the same inputs for each variant. Do not edit any developer's Gradle configuration. Treat the resulting home, stored logs, caches and exported projects as private.

Use the SHA of the release under test as the base checkout. The runner records the Git revision and version, checks the installation receipt and compares the version with `kast --version`. To reuse previously downloaded archives, pass `--downloads /private/saved/.kast-downloads`. The installer verifies its own new copy. Omit this flag to measure a new download. For an unpublished change, build the local JARs at that base and leave HEAD on the base revision. Keep exactly one main JAR per module in each build/libs directory, or use the build’s standard Git-derived filename.

```sh
./gradlew :distribution:managed:jar :headless:launch:jar :runtime:hosted:compileKotlin
bench=experiments/footprint
seed=/path/to/gradle-home
classes=$PWD/kotlin/host/intellij/build/classes/kotlin/main
python3 "$bench/trial.py" /tmp/main1 --gradle "$seed" --mode session
python3 "$bench/trial.py" /tmp/local1 --gradle "$seed" --mode session --candidate --host-classes "$classes"
python3 "$bench/evidence.py" /tmp/local1
python3 "$bench/storage.py" /tmp/local1
python3 -m unittest discover -s "$bench"
```

`--candidate` substitutes the two local Control libraries, repeats the installer's class-data sharing training and updates the disposable file inventory. `--host-classes` overlays the classes of HostProgressRecords.kt in the trial's private plugin. Omit either flag to measure the other change alone. The runner records the digests. These trials cannot qualify a release. Neither flag edits the checkout, distribution cache or a user's installation.

When comparing this branch with the released base, use `--commit 8e736a8a82ba4c3b51f92dc10cb67cd85b7ac5ab` on both non-upgrade invocations. The default release lookup uses HEAD and a review branch need not have an installable release. The local classes and libraries must still be built from the branch. For an upgrade, `--commit` names the older release and HEAD must name a published destination. The [preliminary comparisons](../../docs/reviews/development-footprint.md) identify the versions, workloads and trial names.

## Workloads

Repeat each condition at least three times, alternating the order. Use `taskset -c 0,1` before Python for a two-CPU run on a machine with those CPUs available. Use an externally delegated cgroup or a separate VM to vary physical memory. The sampler reads the process-visible root cgroup. Its totals include the sampler and unrelated activity in that cgroup.

The three-minute candidate uses checkpoints at one, two and four minutes for a settled measurement. The one-minute pilot used one and two minutes. `--import-minutes 1` reproduces the pilot timing with the corresponding earlier build. This argument controls the observation schedule and expected daemon lifetime. It never changes JVM options.

- `idle` prepares, checks both cross-module callers, samples 1, 5, 15, 30 and 60 minutes without issuing Kast requests, checks both callers again and stops the Host. During a quiet interval after readiness, use `python3 "$bench/threads.py" /tmp/main1 --seconds 90` for per-thread tick deltas, context switches and watcher counts. Earlier trials recorded only ticks. Thread names can be shared or truncated by Linux. Threads that terminate between observations can be missed.
- `session` measures cold preparation, first and warm callers, source edits, project export, a fresh-import reference, same-path prepared restoration, diagnostics, restart and a changed Gradle project version. It moves only stopped trial containers and seeds aside between recipients. The coordinator stays available. It compares stdout byte for byte and checks the caller locations, counts and completeness. The benchmark records the configuration counter and native import/reuse markers independently. The counter is cumulative across recipients. The log counters are local to the current set of containers.
- `short` uses the existing five-minute idle setting and measures at 1, 5 and 6 minutes. The last point allows for a polling interval and shutdown.
- `probe` measures JVM counters before and after the idle window, requests a full GC for a live-set estimate, checks a class histogram, rechecks callers and stops. Use `--free-ratios` for G1 free ratios of 20 and 40. Use `--periodic-gc` to also request a periodic G1 collection after 60 seconds. `--page-cache 120` tests a smaller bound on IntelliJ's native cache. `--page-size 2` tests smaller native pages on a fresh disposable profile. Use only fresh disposable profiles for these experiments. With `--trim-native`, the probe also asks the Linux JVM to trim its C heap after GC, recording before and after PSS.
- `retention` extends the probe to 400 callers queries and 101 edited affected reads. It repeats full collections and histograms after 1, 5, 10 and 20 batches. Shallow class sizes exclude reachable object graphs. The probe and retention modes collect both JVMs.
- `lifecycle` starts ten successive Hosts on the same indexed workspace after changing the source. Each must observe a current model, report the edit exactly, resolve both callers after reverting, then stop. This mode measures and then collects the coordinator after zero, one, five and ten restarts.
- `profile` uses 90 s of Flight Recorder after the idle window. Each recording lasts slightly longer because it starts and stops sequentially. Keep weighted allocation samples separate from execution samples and direct-buffer capacity. A first allocation sample can include activity preceding the recording. The later recordings also report weights with each thread’s first sample removed and observed byte deltas of live Java threads from five-second snapshots. Threads with only one observation contribute no delta. The temporary recordings include private machine information and are discarded after aggregating the selected events.
- `buildsrc` compiles a Kotlin build convention during model import. It verifies a Kotlin compiler process descended from an importing Gradle daemon, samples four minutes idle, checks source-only impact and observes processes 30 s after stop. The separate `--compiler-native` diagnostic enables NMT in both build JVMs in the disposable Gradle home. It changes daemon compatibility, so exclude this run from ordinary build timing.
- `change` adds a new module to a live workspace after two minutes and a second immediately after the first reimport. The three-minute series adds a third module after a further four-minute idle period to measure a live reimport following expiration. Each new declaration must resolve to its caller in the ledger module.
- `private` uses the distribution-only seed described below. It checks the wrapper digest, points the disposable checkout at that local archive and copies only proxy host, port, trust-store and JDK paths from the controlled Gradle settings. It checks the selected private path, daemon expiry and affected report.
- `external` selects the disposable developer Gradle home through `GRADLE_USER_HOME` for both tools. Compare the developer daemon PID, timeout and shutdown log with the dedicated homes in `development`.
- `multiplatform` builds and checks a JVM and JS library with a generated common source. It checks cross-module callers, clean, deliberately broken and corrected diagnostics, source-only impact and restoration.
- `repository` checks out the current Git revision into the isolated profile. It resolves a caller in the managed distribution module, renames the target 25 times with a repeat read each time, reverts, stops and checks resolution again. Use `--project-setup` only with a trusted Groovy script to be applied from the root build in the disposable clone. An external `--gradle-init` script in the trial Gradle home is a negative control for the reuse check. This mode also measures live heap. Add `--repository-impact` to commit the local build setup only in the clone and change the body of `excludedModuleEntry`. The affected result must contain its one real caller on line 197, and the exact result must survive restart. This expectation is specific to the measured checkout. `--heap 1024` and `--heap 1536` select existing Host settings for dedicated experiments. All JVM diagnostic results include instrumentation cost.
- `development` runs Gradle tests before Kast, then alongside an affected query. It exercises sustained queries and edits, index-only transfer, a Git worktree, a separate repository, concurrent reads and a post-stop build. The developer Gradle home is a separate new copy. Only that private trial home receives a Gradle stop command after builds finish. This mode, probe, retention and repository add Native Memory Tracking and GC logging to the disposable Host.
- `upgrade --commit OLD_FULL_SHA` prepares the older compatible release and upgrades it to the HEAD release. Both release transactions use unmodified files. With local flags the runner applies the changes only to the destination, after upgrade and before the first restored query.

`--bundled-jdk` omits the seed's `org.gradle.java.home` line in the new managed Gradle home. The developer copy keeps its own JDK. The external-home trial can additionally run with `--us-english` on a machine with the `en_US.UTF-8` locale. This exercises JVM compatibility when the developer JVM and the IDE both use US English.

### Capture several trials with automatic cleanup

Use `capture.py` in place of `trial.py` to run the same arguments under a new private directory in /tmp. It verifies the evidence, inventories storage, checks the copied results and uninstalls only that trial. It keeps a failed trial for diagnosis. Use `trial.py` directly for passive thread sampling or to stage a VM image.

```sh
mkdir -m 700 results
for number in 1 2 3; do
    python3 "$bench/capture.py" "results/main$number" --mode session --gradle "$seed" --bundled-jdk || break
    python3 "$bench/capture.py" "results/local$number" --mode session --gradle "$seed" --bundled-jdk \
        --candidate --host-classes "$classes" || break
done
python3 "$bench/report.py" --median results/main{1,2,3}
python3 "$bench/report.py" --median results/local{1,2,3}
```

When using `trial.py` directly, retain the data subdirectory and use the trial's own executable and HOME to uninstall the isolated installation. Never point cleanup at your normal home. Stop and investigate failed commands before discarding evidence. No installed command, source cache or trusted project should be shared with other work in this trial home.

## Measurements

`events.jsonl` contains stage durations in seconds, process counts, CPU seconds, major faults, block I/O and disk bytes, process snapshots and sampled peaks. `samples.jsonl.gz` contains the time series. Process memory is KiB from smaps_rollup. The sampler sums simultaneous PSS and records private clean plus dirty, shared clean, anonymous, file and swap separately. Shared clean overlaps between processes. File-backed PSS overlaps the filesystem cache. Never add either to PSS. Group memory counters are bytes. `inactive_file` is a reclaimability indicator. It does not guarantee what the kernel will evict.

The runner becomes a Linux child subreaper to retain detached descendants. It identifies processes by PID and start tick. The first asynchronous sample targets 25 ms, then 150 ms plus procfs costs during commands and ten seconds during idle periods. The current sampler uses Linux pidfds. Earlier pilots polled with a 150 ms timeout and can overstate short paired-command latencies. CPU, faults and I/O use differences of per-process counters, including the initial counters of newly observed processes. Short-lived commands, the final fraction before exit and peaks between samples can be missed. Command time includes process creation, excludes the final sample and includes contention from the observer. The idle milestones use a monotonic clock. Compare intervals using their recorded lengths. `threads.json` uses the kernel's shortened thread names. The GC logs contain individual pause durations. JVM performance counters are cumulative and can include concurrent work.

`evidence.json` extracts bounded Gradle lifecycle and native index counts. `storage.json` counts allocated regular-file blocks once per inode, logical bytes and matching content by SHA-256. Identical bytes are an upper bound on potential duplication. Neither du nor file hashes prove physical duplication on copy-on-write filesystems. Never hard-link writable indexes, native state or a Gradle cache.

## Make the input caches

A smaller input pool can be produced with only this fixture. The following example starts at the repository root. On a machine that needs a proxy, configure the disposable Gradle home before the first build. An initial diagnostic run in this environment could not resolve services.gradle.org in the IDE's wrapper downloader. For the empty dependency-cache runs, we supplied the official distribution ZIP matching the wrapper's SHA-256 under `wrapper/dists`, with no extracted distribution and an empty `caches` directory.

```sh
base=$(mktemp -d)
export base
mkdir -m 700 "$base/home" "$base/gradle"
PYTHONPATH=experiments/footprint python3 - <<'PY'
import os
from pathlib import Path
from trial import fixture
base = Path(os.environ["base"])
fixture(base / "ledger", base / "count")
PY
(
  cd "$base/ledger"
  export HOME="$base/home" GRADLE_USER_HOME="$base/gradle"
  unset GRADLE_RO_DEP_CACHE
  ./gradlew --no-daemon --max-workers=2 clean test
  ./gradlew --no-daemon --max-workers=2 --offline clean test
)
seed=$base/gradle
```

For the distribution-only variant, create a separate seed with `mkdir -p "$base/dist/caches"`. Repeat the wrapper's relative directory below `$base/dist/wrapper/dists` using the name from the populated seed. Place the verified ZIP in it. Leave out the extracted directory and the `.ok` and lock files. A live network is necessary for missing dependencies.

## Summaries

Run `evidence.py` before uninstalling a trial. The independent checker needs the resulting counters. It reads both the original workspace and nested runtime generations. For an upgrade, the destination log must show a current model without a new import or observed Gradle daemon during the query.

```sh
python3 experiments/footprint/check.py /tmp/local1 /tmp/local2 /tmp/local3
python3 experiments/footprint/report.py --median /tmp/local1 /tmp/local2 /tmp/local3
python3 experiments/footprint/report.py --series --median /tmp/local{1,2,3}
python3 experiments/footprint/report.py --roles /tmp/local1
python3 experiments/footprint/report.py --gc /tmp/probe1
python3 experiments/footprint/report.py --jvm --median /tmp/probe{1,2,3}
```

The `--gc` report separates diagnostic collections from the rest. The latter include any JBR shrinking collection and periodic G1 pauses. Exit timestamps give a per-minute rate where available.

Use `--series` for median, nearest-rank p95 and maximum latency within each trial, then `--median` for an unweighted median across trials. The paired-command fields give the completion times of the foreground request and simultaneous build separately.

The `accounted` fields use command boundaries. After waiting for the foreground processes, the runner reaps exited orphans. It combines waited child resource usage with living processes' CPU, including their waited children, and Linux block I/O, which already includes their waited children. This catches commands shorter than one PSS interval. Do not add these figures to the sampled deltas. The report uses boundary accounting where present (`boundary_accounting=1`). Earlier pilot captures have only sampled deltas. They omit block I/O in the report, because a parent's Linux I/O counters can incorporate a waited child's previously sampled work. For example, the coordinator's write counter in i2 rose by about 379 MiB when the Host exited, including its earlier writes. The raw sampled counters remain available for inspection. Processes can start, exit or reparent during a procfs scan. Treat small differences and very short stages with caution.

Use `--roles` to see the CLI, coordinator, Host, filesystem watcher, Kotlin and Gradle contributions. Only `at_total_peak_mib` describes the same sample across roles in one trial. The peak of each process role is independent. Per-role CPU uses only CPU ticks of processes observed at consecutive samples. It is useful for quiet intervals with long-lived processes. Use the boundary accounting for foreground commands. The mapping breakdown groups VM regions by path and can include private, modified pages in a named region. Use the kernel backing counters to distinguish anonymous and file memory. The heap parser combines both generations for Parallel and Serial GC, and takes the whole heap reading for G1. Total metaspace from `VM.metaspace` includes class space. Do not add it to NMT categories. The code-cache parser selects the JVM total once when the JVM also lists component heaps. For early captures, `--jvm` uses recorded components if available and omits ambiguous totals.

The `pss_mib_seconds` column integrates sampled PSS over each interval using a trapezoid. Dividing the sum by total sampled seconds yields time-weighted mean PSS. This is most useful for comparing long idle windows, where the uncertainty in an exit time is up to one ten-second sampling interval. The `prior_processes_end_mib` column follows the exact PID and start tick pairs present before installing Kast. A newly started developer worker is part of the other-process column. Use the process roles and daemon log owners for attribution.

The `matched_across` storage counters compare distinct runtime roots, JDK roles, workspace states, snapshot and writable modules, and Gradle homes. These comparisons overlap. Each one counts additional identical copies across its own domains and excludes matches confined to a single domain. They are logical bytes, without filesystem allocation rounding.

## Local IntelliJ artifacts for the repository test

Normally the source build resolves its declared Maven dependencies. In the measured environment the JetBrains repositories refused the connection. For this case only, `platform_input.py` creates an isolated classpath and Gradle scripts from a trusted, unmodified installation of the pinned release. It verifies 582 JARs against the admitted runtime manifest, builds the local distribution input and excludes the independent serialization and Ktor utils libraries from the 284-JAR compile classpath. It makes no substitutions for test-framework or test-runner. Compiling production classes this way does not qualify the complete native fixture suite.

```sh
# Start with a new isolated installation of the base release, before any class overlay.
python3 "$bench/platform_input.py" /path/to/installed/runtime /tmp/ideinputs
./gradlew -I /tmp/ideinputs/idea.init.gradle :distribution:managed:jar :headless:launch:jar :runtime:hosted:compileKotlin
python3 "$bench/trial.py" /tmp/large1 --gradle "$development_seed" --mode repository \
    --project-setup /tmp/ideinputs/idea.project.gradle --candidate --host-classes "$classes"
```

Use a populated seed for building Kast itself. The script path and verified input files must remain fixed during a trial. The setup is applied only in the separate clone, whose Kotlin sources start at HEAD. The optional external init script changes the inputs visible to IntelliJ. It can result in `INPUTS_UNAVAILABLE`, forcing a fresh model import even when no source changed. The positive restoration check rejects that result.

## Offline memory limits in QEMU

Use a disposable Debian 13 amd64 environment with uid 1000, busybox-static, btrfs-progs, linux-image-cloud-amd64, cpio, xz-utils, QEMU system x86, Python 3.13, lsof and DejaVu fonts. The measurement used Linux 6.12.117+deb13-cloud-amd64 and QEMU 10.0.13. Allow at least 20 GiB of scratch storage. Only use trusted binaries, trusted inputs and a credential-free staging home. The guest builder runs ldd on those inputs. Keep the disk, console, stage and scratch files private.

First capture a passing session on the same revision for its fresh report. Use the fixture-only seed from above. Each boot starts with the same private installation and two separate cached Gradle homes. The guest strips the original Gradle properties and uses the staged copy of the JDK for the developer build. It has loopback networking, a child cgroup for measurement and no swap. One disk is a temporary overlay of the clean system. The other is a new 128 MiB file for the tar stream with the status and data. Both are private to QEMU. Never use a physical disk. The boot script and kernels run inside the VM.

```sh
umask 077
stage=/tmp/vmbench
vm=$(mktemp -d)
kernel=6.12.117+deb13-cloud-amd64
export KERNEL=/boot/vmlinuz-$kernel
export BUSYBOX=/usr/bin/busybox BTRFS=/usr/bin/btrfs
python3 "$bench/trial.py" "$stage" --gradle "$seed" --mode image --bundled-jdk \
    --candidate --host-classes "$classes"
bash "$bench/guest-root.sh" "$vm/root" "$stage" /tmp/local1/data/reference.json
truncate -s 8G "$vm/clean.img"
mkfs.btrfs -q -f -r "$vm/root" "$vm/clean.img"
bash "$bench/guest-boot.sh" "/usr/lib/modules/$kernel" "$vm/boot.gz"
for run in 1 2 3; do
    bash "$bench/guest-run.sh" "$vm" "$vm/result$run" 4096 || break
done
```

Each run requires a new results directory. Change the memory parameter and run names for another tier. The VM reports usable MemTotal, child cgroup memory.peak, CPU, anonymous and file pages and system-wide OOM and swap counters. The physical limit applies to the whole guest, including the OS. The cgroup observes processes in that OS. A successful build before preparing Kast, a simultaneous build and affected read, a verified restart and a post-stop build are required.

The guest has one virtual CPU and TCG instruction counting with a one-nanosecond shift-zero clock. Idle timers use the guest clock. The public preparation wait is set to `indefinite` to allow for emulation. Use these trials for capacity and correctness. Do not compare their guest or wall-clock seconds to native measurements.
