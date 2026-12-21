# Develop and validate Kast

Use this guide to change Kast itself, select tests, and prepare a reviewable commit.
For a first query in your Kotlin project, use [Find a declaration and its uses](public/find-uses.mdx).

Choose the route that matches your change:

- To find the code behind a behavior, follow the [repository map](repository-map.md).
- For code, start with [one behavior](#test-one-behavior-at-a-time), then use [the scoped edit loop](#use-the-scoped-edit-loop).
- For prose, use [the documentation policy](internal/documentation-structure.md) and its separate prose and terminology procedures.
- For a local product, read [build and installation](#build-and-install-the-checkout) before changes to your existing installation.
- For a new IntelliJ platform build or bundled Kotlin compiler, follow [the platform upgrade runbook](#upgrade-the-intellij-platform).
- For release evidence, read [CI candidates and developer publication](#ci-candidates-and-developer-publication).

## Prepare the toolchain

For the full build and IntelliJ tests, use JDK 25 and the Python version in [`.python-version`](../.python-version).
The project [mise configuration](../mise.toml) pins Temurin 25.0.4 and Go 1.27.5 and sets
`JAVA_HOME` to that JDK. With mise shell activation,
entering this checkout selects the JVM automatically. For scripts and shells
without activation, run commands through mise:

```shell
mise install
mise run gradle :app-server:check
mise tasks
```

The Control executable is a Go binary. `control-go/go.mod` selects its Go release, and
`:buildControlExecutable` cross-compiles it for the `-PkastControlPlatform` target, so
any host assembles any target's Control archive. Installed Control and the IntelliJ
Host run on the private JetBrains Runtime supplied with Kast. You can keep your
project's Gradle JDK and toolchains. Installing Kast requires no system JDK upgrade.

### Check Java compatibility

The [Kotlin convention](../build-logic/src/main/kotlin/kast.kotlin-library.gradle.kts)
limits production bytecode and the JDK APIs available to the compiler.

| Component | Bytecode target | Runtime requirement |
| --- | --- | --- |
| Engine, protocol and shared libraries | Java 17 | Java 17 or later |
| Control, management and broker | Java 21 | Java 21 or later for virtual threads and native calls |
| IntelliJ adapters and Host | Java 21 | The pinned IntelliJ indexer loads Java 25 classes on its bundled runtime |

To check a lower JDK, put Git, Python 3 and uv on `PATH`. Gradle looks
up uv even when the selected tests do not run it. Set `JAVA_HOME` to
the JDK under test and invoke the wrapper directly. The explicit Gradle
property selects the same JDK for the daemon even when your Gradle home
sets a different default.

```shell
# JDK 17
./gradlew -Dorg.gradle.java.home="$JAVA_HOME" :kernel:test :protocol:wire:test

# JDK 21
./gradlew -Dorg.gradle.java.home="$JAVA_HOME" :app-server:test :distribution:cli:test :cli:assembleControlLibraries
```

`mise run launcher` checks class versions in the assembled Control libraries,
including transitive dependencies as Java 21 would load them.

Read [AGENTS.md](../AGENTS.md) before making changes.

Use the opt-in [topology impact report](topology-impact.md) to find declared production consumers of changed Kast modules.
Each consumer includes a shortest dependency path for source review and focused tests.

## Build offline in the development image

The development image builds a Kast checkout with Gradle and no network access.
It is a Linux x86-64 image, published from `main` as `ghcr.io/amichne/kast-dev`.
Each image has the tag of the commit it was built from, and `latest` names the newest one.
Use the image with a checkout of its own commit. Other commits can need dependencies that the
image does not have.

The image contains these parts:

- The Temurin JDK that [`mise.toml`](../mise.toml) pins, in `/opt/jdk`. Gradle may use only this JDK.
  The image's `~/.gradle/gradle.properties` turns off toolchain detection and download.
  A build that requests another Java version fails and downloads nothing.
- The Gradle distribution that `gradle/wrapper/gradle-wrapper.properties` pins, in the wrapper's
  usual place under `~/.gradle`. The wrapper checks its recorded SHA-256 when the image is built.
- Every external dependency that the build's resolvable configurations declare at that commit,
  in `/opt/gradle-ro-dep-cache`. The image resolves them from the build definition alone: the
  Gradle scripts, `gradle/`, `build-logic/`, `buildSrc/`, the wrapper, and the few files that
  configuration reads. `kast-dev-build dependencies` runs the `resolveImageDependencies` task
  that `config/dev-image/dev-image.init.gradle.kts` adds. The image build then builds the commit
  with `--offline`, so a dependency that this step left out stops the image build. This
  directory is Gradle's
  [read-only dependency cache](https://docs.gradle.org/current/userguide/dependency_caching.html),
  and `GRADLE_RO_DEP_CACHE` selects it. Gradle marks this feature as incubating.
  Gradle reads the cache without locks. It puts a dependency that is not in the cache in the
  writable `~/.gradle`, which needs the network.
- `git` and `python3`, which the build calls, and the uv that `mise.toml` pins. Gradle configuration
  requires uv on `PATH`; these tasks do not run it.
- The non-root user `kast`.
- Kast, installed with `install.sh` from the stable release that the Dockerfile's
  `DEV_IMAGE_KAST_RELEASE` names, with `kast` on `PATH`. Raise that argument to update it.
  Kast rejects every `KAST_` environment variable that is not one of its settings, so the image's
  own variables and build arguments start with `DEV_IMAGE_`.
- A checkout of the image's commit in `/home/kast/kast`, built with `./gradlew assemble
  testClasses` and a task from the same init script that resolves each JVM project's test runtime
  classpath (`kast-dev-build build`). It keeps its build
  outputs, Kotlin incremental caches, and Gradle configuration cache, and `~/.gradle` keeps the
  transformed artifacts, such as the unpacked IntelliJ platform. Kotlin and the configuration cache
  record absolute paths,
  so the checkout stays at this path. Its `.git` holds one commit with a fixed identity and date,
  so the commit id depends only on the source tree.
- The Kast Host's index and Gradle model of that checkout. The image build trusts the checkout,
  starts a Host, waits until it answers a compiler query, and stops it with a settled stop that
  records a fully indexed (`SMART`) index. A Host in a container starts from that state.

Strict dependency verification stays on. The image checks the same
`gradle/verification-metadata.xml` as any other build.

Build the image of the committed `HEAD`, then build that commit in a fresh container of it
without a network:

```shell
mise run dev-image:build
mise run dev-image:check
```

Both tasks send `git archive HEAD` to Docker, so uncommitted changes are not included.
The check runs the image with `--network none` and runs `kast-dev-check verify`.
`kast-dev-build build` puts that tree in place of the checkout's tracked files and runs the same tasks
with `--offline`. A dependency that is not in the image stops the build, and Gradle's error names
it. The image build rebuilds the unchanged tree a second time and records the tasks that still run,
such as tasks that declare no outputs. The check fails with `BUILD_STATE_NOT_REUSED` and names
each task outside that settled set, so a fresh container redoes no work the image already holds.
It prints the task counts, whether Gradle reused the configuration cache, and the elapsed seconds.
The check then starts a Host in a second fresh container without a network and runs
`kast-dev-index verify`. The Host must answer the same compiler query and the IDE must queue no
file for indexing; otherwise the check fails with `INDEX_NOT_REUSED` and the number of files.
It prints the scans, the queued files, and the seconds until the Host answered. On the GitHub
Linux x86-64 runner, the image build's Host queued about 578,000 files and answered after 186 to
911 seconds; a fresh container's Host queued none and answered after 71 seconds.
An image layer keeps only whole-second file modification times, and the IDE indexes again any
file whose time differs from its index's record. Each layer that writes files the Host can see
runs `kast-dev-seconds`, which truncates their times to whole seconds before the Host records its
index. Without it, a Host in a pulled image queued 463,709 files.
The
[development image workflow](../.github/workflows/dev-image.yml) runs both tasks on Linux x86-64
when a build input changes. On `main` it also publishes the checked image. On another
platform, such as macOS ARM64, these tasks build and check an image for that platform. That
result is a local smoke test, not the CI result.

The Dockerfile orders the layers by how often their inputs change: system packages, the JDK and
uv, the installed Kast, the Gradle distribution, the dependencies, the build outputs, and the Host
index. The dependency layer reads only the build definition, so a commit that changes only source
repeats the last two layers. The image carries its layer cache inline. The workflow runs
`mise run dev-image:store`, which switches the runner's Docker to the containerd image store, and
builds with `DEV_IMAGE_CACHE_FROM=ghcr.io/amichne/kast-dev:latest`. The build reuses each layer of
the latest image whose inputs did not change, with the same digest, so the push skips it and a
pull of the new image downloads only the changed layers. A local build reads that cache only when
it names `DEV_IMAGE_CACHE_FROM`, and only Docker's containerd image store can read it.
After each publish, the workflow keeps the 30 newest image versions and deletes older ones.

To work in the image, start it in its checkout:

```shell
docker run --rm -it --network none ghcr.io/amichne/kast-dev:<commit> ./gradlew --offline :kernel:test
```

A volume mounted at `/home/kast/kast` hides the image's checkout and its build outputs, so the
first build makes them again. To build other source in place, send its tree to
`kast-dev-build build`, as `mise run dev-image:check` does. Files that the tree no longer contains
are removed. Ignored build state stays.

The image deliberately leaves these out:

- Task outputs of tasks other than `assemble`, `testClasses`, and the test classpath task, such
  as test results.
- The Gradle build cache. It would only repeat the checkout's outputs.
- An index for any checkout other than `/home/kast/kast`. A Host on another path builds its own.
- Node, Go, jq, mise, and the Python environments that uv provisions. Checks that need
  them, such as `mise run fast`, `:buildControlExecutable`, the documentation checks, and the
  `:cli` tests that call `jq`, do not pass in the image.
- Dependencies that no configuration declares, such as tools that a task resolves only when it
  runs.
- Linux ARM64 and macOS images.

### Start a Host from the nearest published image

On a Linux x86-64 Docker host, start a container on your committed `HEAD`:

```shell
git fetch origin main
mise run dev-image:run
```

The launcher uses `HEAD`'s own image when one is published. Otherwise it takes the newest
published image of a first-parent `origin/main` commit at or below `HEAD`'s merge base whose
`gradle/libs.versions.toml` equals `HEAD`'s. That image's Host indexes only the files that differ.
The container receives `HEAD`'s tree, starts a Host, and waits for a complete compiler query. It
prints the image's commit, the number of changed files, the files the Host queued for indexing,
and the seconds until it answered, then runs `bash` in the checkout. Pass another command after
the task name, such as `mise run dev-image:run ./gradlew --offline :kernel:test`. Set
`DEV_IMAGE_TREE` to a commit to send its tree in place of `HEAD`'s, and `DEV_IMAGE_BASE` to a
commit to start from that commit's image.

The launcher sends only committed files. The container's checkout holds `HEAD`'s tree as one
commit without history. The launcher removes the container when the command ends, so copy out
any work you want to keep first. The container has a network, so a tree whose build definition
differs can resolve its new dependencies.

On 2026-12-06, Hosts started from the image of `9a367f91e1` on a GitHub Linux runner:

| Tree | Files changed | Files queued | Seconds until the Host answered |
| --- | --- | --- | --- |
| `9a367f91e1`, the image's own commit | 0 | 0 | 57 |
| `632b7007d3`, same libraries | 15 | 53 | 59 |
| `2174295515`, same libraries, different build scripts | 113, 38 of them Kotlin or Java | 53 | 84 |
| `5c2e0d1ef1`, before the IntelliJ 263 move | 341 | 665,184 | 1,121 |

A full index of the checkout took 186 to 212 seconds on the same kind of runner. When the
libraries differ, the Host indexes them again, so a commit on another IntelliJ platform line
takes far longer than a full index. The launcher therefore refuses such an image. When no image
qualifies, it stops with `IMAGE_UNAVAILABLE`. Images of commits before `9a367f91e1` keep
fractional file times, so their Host indexes every file again, and the launcher skips them.
The [launch workflow](../.github/workflows/dev-image-run.yml) runs the launcher on chosen commits
on a GitHub Linux runner.

### Start a Claude cloud session from the cloud seed

A Claude cloud session restores the [cloud seed](../config/cloud-seed/README.md) in its setup script.
The seed supplies a Gradle home and the portable index of a recent `main` commit. Its first query
can skip the Gradle download and library indexing. A session with a trusted
[private archive](../config/cloud-seed/README.md#reuse-a-private-gradle-model-at-another-checkout-path)
can also reuse the Gradle model when its checkout path changes.

## Test one behavior at a time

Kast's default testing approach is to virtualize the dependencies of one named
behavior and run its real production implementation. A behavior is an externally
meaningful rule or transition; it can span several functions. Start with its minimum
facts, explicit effects and an independently specified expected result. The
[root testing rules](../guidance/testing.md#rules) apply to every module; domain-specific
fixtures add only the authority needed for their assertions.

### Choose the execution boundary

Use the smallest boundary that can establish the claim. Declare its dependency
budget next to the fixture, including any reason it needs a wider boundary.

| Claim | Required boundary | Example |
| --- | --- | --- |
| Pure parsing, resolution or policy | Explicit values and production types; no filesystem, child, socket, clock or network | Configuration value, provenance and typed rejection |
| Interpretation of an external observation | Required injected boundary with strict scripted observations | Child exit, I/O failure or deadline mapped to the existing retirement outcome |
| Filesystem or process-adapter semantics | One private root with the necessary files, links, locks or trivial child | Canonical-path admission, before/after identity checks, invocation arguments and environment |
| Compiler or platform semantics | Existing compiler/IntelliJ fixture for the required model and operation | Symbol resolution or a platform-owned project transition |
| Native product composition | Explicitly disposable, authorized environment | Actual IDEA/plugin lifecycle or service registration; routine tests do not establish this |

Build tools, compilation and the test runner are outside the operation's dependency
budget. A filesystem-free Kotlin case still needs a JVM and its declared build
dependencies. Controlled environment variables and PATH limit process inputs;
they do not constitute an OS security sandbox.

### Keep the rule and its evidence real

Use existing contract/service types and owner-local JUnit or unittest fixtures.
Let a double supply file bytes, a child result or another external observation;
let production code decide precedence, ownership, admissibility and failure.
Scripted boundaries must reject undeclared requests, excess calls and unused
expected interactions. A behavior that retries must declare its expected sequence. Check fixture violations separately so a caught exception
cannot make an invalid experiment pass as a product rejection.

Keep each case's state independent. Pass environment/configuration explicitly and
create only the necessary resources under a private root. Use a read callback to
replace an alias between observations; script a timeout result without waiting.
Use a clock or scheduler only when time itself affects the rule. Never borrow a
developer installation, credentials, service domain or IDE profile for answers.

Assert selected values and provenance, closed failures, effect order and protected
state. A rejected operation may legitimately write observation or transition
evidence. An independently specified oracle must distinguish those allowed effects
from destructive changes. Scripted success does not prove native integration or
authorize cleanup that still needs ownership receipts.

Retain already-small tests. When a coupled case needs revision, split its starting
states and move outcome-only assertions to the lower boundary. Keep adapter and
composition checks that establish distinct facts. Reuse runners and local helpers;
a dependency seam does not require a new framework, module, command or production
test flag. Unrelated test cleanup belongs in a separate change.

### Run focused checks, then widen by ownership

From the repository root, examples using the existing runners are:

```shell
mise run gradle :distribution:contract:test \
  --tests 'io.github.amichne.kast.distribution.contract.configuration.KastConfigurationResolutionTest'
mise run gradle :app-server:test \
  --tests 'io.github.amichne.kast.appserver.SavedConfigurationIngressTest'
mise run suite packaging/tests/test-installation-recovery.py
mise run packaging-python packaging/tests/test-installer-entrypoint.py InstallerEntrypointTest.test_obsolete_component_options_reject_before_effects
```

These selectors require no product assembly, release download or native acceptance.
Repeat a unittest selector to inspect two independent instances, or step through a
case with the existing debugger. Widen to affected test files and direct consumers,
then run the repository-required guards for changed contracts, architecture and
documentation. Full build/release gates remain separate evidence; these focused
checks do not replace them.

### Gradle configuration and Build Scans

The build enables Isolated Projects, the configuration cache, and the local build cache.
Each module publishes its own architecture facts and generated outputs.
Root tasks consume those artifacts without access to another project's mutable Gradle model.
An ordinary `help` command does not collect module facts or compile module sources.

Use `--no-isolated-projects` to compare behavior during a Gradle plugin investigation.
Keep the task selection and cache state identical for timing comparisons.

Build Scans go to the public service at scans.gradle.com, and anyone with a scan's link can read it.
Agreement to the [service terms](https://gradle.com/help/legal-terms-of-use) decides publication.
GitHub Actions agrees for the repository, so every CI Gradle invocation publishes a scan.
The `setup-gradle` job summary links each one.

Locally, publication is a personal opt-in.
After you accept the terms, add `kastBuildScanTerms=yes` to `~/.gradle/gradle.properties` to publish every build.
Skip one build with `--no-scan`.
Without the opt-in, request a single scan with:

```shell
mise run gradle help --scan -PkastBuildScanTerms=yes
```

Any value other than `yes` or `no` fails the build.
The public service receives build metadata, dependency details, task input fingerprints, and console output.
The settings redact the username, host names, and IP addresses.
The scan records the source revision, a `CI` or `local` tag, and in CI the run identifiers and a link to the run.
An uncommitted edit still needs a separate diff record for exact source identity.

For build-logic edits, select the needed test class:

```shell
mise run gradle -p build-logic test --tests '*VerificationGraphTaskTest'
```

The `test` task excludes the separate JSON parser suite.
The build-logic `check` task still includes both suites.

### Use the scoped edit loop

Run the module's Gradle `scopedCheck` task. It continues after a failure to collect independent failures:

```shell
mise run module :distribution:cli
```

The task includes formatting, both file-length guards, `Detekt`, and the module's unit tests.
It does not assemble the product or compile the native command.
In `:relation:intellij`, `:symbol:intellij`, and `:runtime:hosted`, it also runs the module's complete native fixture suite.
That suite starts the pinned IntelliJ Platform headless.
The relation and hosted suites run as shards (`nativeFixtureShard1`, `nativeFixtureShard2`, and so on) in parallel IDE processes, because the relation suite alone takes about 11 minutes in one process.
`nativeFixtureTest` runs the same classes in one process. Select one class with `--tests` on `nativeFixtureTest` for a faster edit loop.
CI runs the same suites, as the [native compiler fixture gate](../.github/scripts/ci/README.md#native-compiler-fixture-gate) describes.
Use fully qualified module paths, and name several to run them together.
Repeat the same command after each source change.

For a change to prose, run the glossary task:

```shell
mise run prose
```

The glossary task examines current prose and generated views without the tooling tests.
The full `check` and `productBuildGate` tasks still include `documentationToolingTest`.
Reports for deterministic script tasks reside in `build/reports/validation/`.
Unchanged inputs reuse their reports through Gradle task history.
Source, policy, tool, environment, and report changes rerun their consumers.
Failed commands preserve their diagnostics and remain failures on later invocations.

Most script suites run sealed, so another checkout, worktree, or CI run restores their results from the build cache.
A sealed suite runs in a temporary copy of only its declared repository files, outside the repository.
If it reads an undeclared file, that file is absent and the suite fails, whichever process makes the read.
A suite that names the repository by absolute path is refused before it starts.
Repository directories are removed from its `PATH`.
When a sealed suite fails on a missing file, declare that file in its `sealedInputs`.
Host tools stay outside the seal: the executable, runtime files, `PATH`, `HOME`, and operating system version are part of the cache key.
`frontendTest` and the documentation checks with host environments keep local task history only.
Go's own test cache already reuses `frontendTest` work across worktrees.

The scoped loop supplies local evidence for selected owners.
Before a push, the optional pre-commit hooks run affected source obligations on the committed source.
Live installation and release-catalog reads keep their existing freshness rules.

### Run one suite or one generator check

Some packaging suites import modules that only their runner puts on the module path.
Run one or more of those suites through the portable runner, which supplies the module path and an owned home:

```shell
mise run suite packaging/tests/test-managed-bootstrap.py
```

Each argument must name a `packaging/tests/test-*.py` suite; the runner rejects any other path.
A suite that starts without its module path exits with a message that names this command.
`test-install-checkout.py`, `test-managed-bootstrap.py`, and `test-managed-build-record.py` carry this guard.

Each generator has a `--check` mode that rejects stale output without changing files:

```shell
mise run bootstrap-generate --check
mise run query-generate --check
```

The first command compares the root `install.sh` with the bootstrap template.
The second command compares the public query projections with the authored tool schema.

The `ci:source` and `affected` tasks need a clean committed tree, so they cannot check work before a commit.
Before a commit, run `mise run fast` and the `module` task for each changed module.
Add the single-suite and generator checks above for the files that you changed.

Run all offline packaging suites in an isolated Linux container with:

```shell
mise run ci:portable
```

The runner mounts the checkout read-only, disables network access, and gives each
test process an owned home, executable temp directory for fixture scripts, and
tool path. Installer policy tests supply a private `uname` observation for the
supported macOS case and separately assert rejection of Linux. It includes every
remaining `packaging/tests/test-*.py` suite. Platform-specific installer cases remain
gated to macOS; the Linux container does not qualify them. The runner rejects
unexpected skips and reports the expected platform skip count (currently 15 on
Linux, zero on macOS arm64).
CI runs this container suite on a disposable Ubuntu runner when the plan selects portable checks.
Main pushes and GitHub `merge_group` events retain the macOS product checks when enabled.

Run the same offline inventory without Docker using
`mise run suite`; add suite paths to [run only those suites](#run-one-suite-or-one-generator-check). A container pass proves the offline installer contract
and process tests on Linux. It does not establish native IDEA or Codex behavior.

Report the command, observed result and evidence level: pure policy, private
filesystem/process adapter, compiler/platform fixture or native composition. Name
skips and anything not verified. The [configuration and retirement verification
record](reviews/behavior-sized-testing.md) contains a concrete migration inventory,
complete selectors, resource reductions and observed limits.

## Investigate bounded impact reads

Retained result pages construct at most the admitted result grant, capped at 100
items per page. Follow the returned cursor and retain the original impact closure;
finishing a presentation does not close unresolved semantic obligations.

The default query checkpoint is 32 MiB, within a 128 MiB total continuation
retention budget. The total includes independently owned checkpoints, retained
results and fitted output pages. Already conservative checkpoint byte charges
are added once to each owner that retains them. The conservative storage accounting includes
physically retained proof objects and references. Equal callable proofs can share
storage only when their authority, scope, constraints and compiler evidence all
match; independent paths, invocations and observations remain distinct.

If a larger investigation reaches checkpoint capacity, inspect its typed stop and
qualified findings. The configuration catalogue exposes
`KAST_READ_QUERY_CHECKPOINT_BYTES` and its IDE property
`kast.read.query.checkpoint.bytes`. A configured checkpoint must fit the total
continuation retention grant. Increasing a result-page grant does not enlarge it.

## Run cheap checks before building

Run the local feedback loop while editing, including on an uncommitted tree:

```shell
mise run fast
```

Mise provides uv 0.12.9. The task selects Python 3.12 and locked test dependencies.
The first invocation can download that environment. After provisioning it, set
`UV_OFFLINE=1` to reject dependency downloads.

The command runs CI decisions, candidate and release rules, and the portable
packaging inventory. Each stage reports its outcome and elapsed time. A failed
stage stops later stages. The tests use private home and temporary directories
without caller credentials, Git repository variables, or user test filters.
This command starts no Gradle build, native compilation, or release-catalog query.
It does not require a clean commit or authenticate to GitHub.

Passing these checks does not qualify Kotlin source, a Linux container, native
binaries, or a release. Continue with the focused module checks for changed code.
The [CI policy](../.github/scripts/ci/README.md#ci-validation-and-cache-policy)
describes the separate source and product gates.

## Build and install the checkout

Gradle provisions the pinned Python dependencies for its schema tests in
`build/python-tests/env` with `uv sync --locked` from the uv project in `config/python`.
The build does not depend on the active shell's Python packages or the interpreter search
path retained by an existing Gradle daemon.

The retired Kast push dispatcher still exits without local qualification.
The repository instead declares opt-in [pre-commit](https://pre-commit.com) hooks in
`.pre-commit-config.yaml`:

```shell
mise run hooks
```

A commit that touches CI or release files runs the CI decision suites.
A push runs affected source obligations against `origin/main` with the local Gradle caches.
When the push changes documentation, it also runs the documentation contract checks from the CI documentation job.
The source hook needs a clean committed tree, like the source gate.
Use `git push --no-verify` to skip the hooks for one push.

Run complete local qualification explicitly.

```shell
mise run pre-push
```

The `pre-push` task starts the product gate after the cheap checks pass.
The product gate needs a clean committed checkout and uses version `0.0.0`.
Its receipt identifies the source revision and tree. Release candidates use
their own explicit version and qualification.

### Disposable local installed acceptance

On macOS ARM64, use `packaging/internal/verification/local_product_probe.py` to exercise the installed
product without a published two-target release candidate. This contributor path
does not change release admission or grant release qualification.

Build a positive candidate version such as `0.0.1`. Assemble its matching Control
and Host with `packaging/internal/composition/composed_release.py assemble --full-native-archives`.
Keep the other required assembly arguments. This option retains a full runtime
archive instead of splitting a shared base; the default release path is unchanged.
Run `packaging/internal/composition/composed_release.py qualify` with those exact archives.
Qualification verifies archive identity and passive Control discovery; it does not start a compiler Host.
Installed acceptance exercises compiler queries through the shipped Control, without a separate native test binary.

Supply the resulting component receipt, pinned interpreter inputs, and an explicit
macOS sandbox profile to the local probe. Use a fresh evidence directory.

```shell
mise run product-probe \
  --bundle "$BUNDLE" --runtime "$RUNTIME" --qualification "$QUALIFICATION" \
  --private-python-archive "$PRIVATE_PYTHON_ARCHIVE" \
  --private-dependency "$PRIVATE_DEPENDENCY" --sandbox "$SANDBOX" \
  --trials 4 --evidence "$EVIDENCE"
```

Each trial installs into an owned temporary HOME, releases three cold queries
concurrently, and checks a shared compiler lifetime with a warm query.
Uninstall separates the trials. The final trial damages an owned runtime file
while its Host is live. Repair uses the packaged coordinator and real retirement
child, then checks restored bytes and a fresh Host. The probe checks protected
files before final removal.

Local acquisition uses a schema fixture with no Linux payload or real CI producer.
Its report explicitly records `releaseQualification=NOT_ESTABLISHED`. It does not
prove public network acquisition, `kast upgrade --repair` selection, a different-build
upgrade, Linux behavior, or complete product qualification. Failure retains the
disposable root named in `disposable-root.txt`; inspect it before cleanup.

### Retire leaked harness launchd jobs

A harness that overrides HOME still submits its semantic coordinator to your own
`gui/<uid>` launchd domain. The local product probe and the installed-product
lifecycle probe retire every `io.github.amichne.kast.semantic.*` job under their
disposable root, after a failure too. Then they check that no such job remains.
A job that leaked before this check, or from a one-off experiment HOME, keeps a
headless Host resident. To list such jobs, run:

```shell
mise run harness-launchd
```

Add `--retire` to boot out the listed jobs. The command selects a job only when
its job definition, executable and working directory all lie under one recognized
harness root:

- `~/.cache/kast-exp-home*`
- `~/.local/share/kast-local/<name>`
- `kast-installed-native-*` and `kast-local-installed-*` in the temporary directory
- `/private/tmp/kast-local-install-*` and `/private/tmp/kn -*`

It never selects the real installation under `~/.local/share/kast`. A kept
`kast-local` product starts a new coordinator on its next query.

### Install a checkout as an isolated managed product

On macOS ARM64, `packaging/internal/product/local_product_install.py` installs one clean committed
checkout as a managed product you can keep using. Use it to run a branch with
private workspace containers before release. It never replaces the user installation.

```shell
mise run local-product \
  install --root ~/.local/share/kast-local/my-branch --source /path/to/clean/checkout
cd /path/to/workspace && ~/.local/share/kast-local/my-branch/bin/kast query --name MyClass --json
```

The first semantic request in a workspace creates its private container automatically.

The command admits the source with the release source check and rejects staged,
uncommitted and untracked changes. It builds the checkout's own CI release tasks
under a fresh `0.0.N` version and assembles full native archives. Component assembly
qualification runs in a macOS sandbox that denies access to your home directory.
The command admits the source again, then installs through the production
activation. Only release acquisition reads local files, as in the disposable probe.
Pinned donor, interpreter and dependency inputs are cached by digest under
`~/.cache/kast-local-product`.

The root holds an isolated HOME, the qualification receipt, and a `local-product.json`
receipt with the exact source and archive digests. Run `bin/kast` from the root to use
the product. It binds HOME, XDG directories and `KAST_INSTALL_ROOT` to the root. Other
variables pass through, including `GRADLE_USER_HOME` and `KAST_*` settings. Because
HOME changes, the product does not read your global Git or Gradle configuration
unless you set them explicitly.

Remove the root with `local_product_install.py remove --root ROOT`. It stops every
Host, uninstalls, and retires any semantic coordinator launchd job whose files lie under the root.
It checks that no such job and no process remains below the isolated HOME, then deletes the root.
A failed stop or uninstall still retires those jobs and keeps the root. A failed install keeps its work directory under `/private/tmp`
and reports the failed stage and its log. The receipt records
`releaseQualification=NOT_ESTABLISHED`.

## Upgrade the IntelliJ platform

An IntelliJ platform upgrade changes the donor IDE, its bundled Kotlin compiler, and the launch line.
Some checks that find its defects are off by default locally, and others run only on `main`.
The 263 move found its defects in ship and in seven failed `main` CI cycles; issue #1567 records them.
Run the steps below in order before you land the upgrade. Each step names its command and the failure that it catches.

### 1. Move the pins together

Change these declarations in one commit:

- `gradle/libs.versions.toml`: `idea-platform-build` and `idea-kotlin-compiler`.
- `packaging/internal/composition/composition_recipe.py`: `BUILD`.
- `packaging/internal/composition/composition_platform.py`: the donor `archive_sha256` of each `HostPlatform` layout, and the platform lines.
- `packaging/cloud/pins.json`: the `idea` entry.
- The donor file names: `DONOR` in `packaging/internal/product/local_product_install.py` and the `donor` values in `.github/workflows/composed-linux.yml`.

`composition_platform.py` declares two kinds of platform line.
`LAUNCH_PLATFORM_LINE` is the line that new products are composed and launched on.
`RECORDED_PLATFORM_LINES` lists the lines that an installed product may already carry.
Keep every recorded line readable, so that installed products can still be upgraded, stopped, retired, and uninstalled.
That list must include the line of `platformBuild` in `config/ci/acceptance-baseline.json`; source tests reject a reader that does not admit it.
Regenerate the Kotlin `LaunchPlatformLine` and `RecordedPlatformLine` from that declaration:

```shell
mise run generated --write platform-lines
```

Some release asset names still spell the line, such as `kast-managed-headless-v<version>-idea-263.zip`.
Search for the old line and donor release, here for 263 and 2026.3, and update each match:

```shell
git grep -nE 'idea-263|idea-2026\.3'
```

For new dependency checksums, follow [build evidence and dependency trust](#build-evidence-and-dependency-trust).

### 2. Run the scoped check of every changed module

Name each module that compiles against the platform, and every other module that the upgrade changes:

```shell
mise run module :protocol:contract :workspace:intellij-read :symbol:intellij :source:intellij \
  :relation:intellij :diagnostic:intellij :change:intellij :runtime:hosted
```

The task runs file length, Detekt, formatting, and unit tests.
It runs the native fixture suites of `:relation:intellij`, `:symbol:intellij`, and `:runtime:hosted` against the new distribution.
It also runs the reviewed carrier gate, `verifyKotlinSemanticInputs`, and the verification graph check first.

- A stale graph fails with `STALE_GRAPH`. It happens only when a module dependency or source root changes. Run `mise run generated --write verification-graph`, then review the diff of `config/ci/verification-graph.json`.
- A changed fixture carrier fails with `CARRIER_CHANGED` and prints its reviewed and current digests. Review the change, then run `mise run semantic-carrier-review <artifact>...`. This also updates the source digests for that carrier in `cases.tsv`.
- `SOURCE_CHANGED` identifies stale case input bytes. Review the [case and carrier rules](../config/kotlin-semantic-coverage/README.md). Each native owner also compares the compiled fixture methods with its manifest in `verifySemanticDeclarations`. A passing declaration check says nothing about whether the IDE ran the test.

The scoped check does not run the architecture policy. After a Kotlin compiler change, run it once:

```shell
mise run gradle verifyKastArchitecture
```

Effect allowances name source members, so a new compiler's class names alone do not change the result.

### 3. Run the semantic fixtures

The three `semanticCoverageFixtureTest` suites and their report consumers are off by default.
Enable them for the upgrade:

```shell
KAST_SEMANTIC_FIXTURES=true mise run gradle verifyKotlinSemanticInventory verifyKotlinSemanticCoverage
```

The first task audits the bundled Kotlin plugin against the coverage pin in `config/kotlin-semantic-coverage/pin.toml`.
A new plugin fails with `DISTRIBUTION_CHANGED` until that pin names it.
The [coverage inventory guide](../config/kotlin-semantic-coverage/README.md) describes the pin and its evidence.
The second task requires every declared semantic case to pass.
A run with skipped fixtures supplies no compiler behavior evidence.

### 4. Check generated files and contracts

```shell
mise run generated
mise run json
mise run composed:lint
mise run composed:tests
```

`mise run generated` proves every generated file current, including the platform lines and the verification graph.
The composition suites run on this host's platform.
They require the recipe `BUILD` and the catalog's `idea-platform-build` to be on the launch line.

### 5. Build a local product and boot its Host

On macOS ARM64, build a candidate from a clean committed checkout.
Commit the work in progress first: the build rejects staged, uncommitted, and untracked changes.
Choose a version of the form `0.0.N` and a new output directory:

```shell
mise run local-product build --output "$CANDIDATE" --version "$VERSION"
```

Composition reads the donor's descriptors and rejects a defect class before it writes the Host.
`UNPROVIDED_MODULE` names a required platform module that no donor plugin provides.
`AMBIGUOUS_ALIAS` names an alias that two selected descriptors declare.
`UNREVIEWED_NATIVE_LOOKUP` names a native library that step 7 reviews.

Then boot the composed runtime headless and import the static callback fixture:

```shell
uv run --locked --project packaging python packaging/internal/verification/composed_host_boot.py \
  --runtime "$CANDIDATE/payload/kast-runtime-v$VERSION-macos-aarch64.zip" \
  --target macos-aarch64 --version "$VERSION" --evidence "$BOOT_EVIDENCE"
```

`$BOOT_EVIDENCE` must not exist yet.
The smoke reads the Host log and writes `host-boot.json` there.
It rejects a missing essential plugin (`MISSING_ESSENTIAL_PLUGIN`), an unresolved module (`UNRESOLVED_MODULE`), and an empty platform kind list after the Gradle import (`PLATFORM_KIND_LIST_EMPTY`).
A pass proves that this runtime boots and imports this fixture. It proves no installed lifecycle or semantic read.
Complete-product qualification runs the same smoke with `mise run composed:boot --target <target>` after `composed:qualify`.

### 6. Run the fresh and upgrade parts locally

Run both installed acceptance parts on the candidate against the pinned baseline:

```shell
mise run local-acceptance --part fresh --candidate "$CANDIDATE"
mise run local-acceptance --part upgrade --candidate "$CANDIDATE"
```

The task downloads the baseline that `config/ci/acceptance-baseline.json` pins, so it needs an authenticated `gh`.
It admits the baseline's provenance and recorded platform build as CI does.
The `upgrade` part queries the baseline, upgrades it to the candidate, and removes it.
The `fresh` part runs every other acceptance case, then removes the product and installs it again.
A reader that rejects a recorded line fails here, for example with `RUNTIME_MISMATCH`, instead of in `main` CI.
Each part writes `observation.json` beside its evidence.
The result is a local single-target observation, not CI qualification.

### 7. Review the Linux native library allowance

Composition scans the selected donor jars for native library lookups by constant name.
A name outside the probe's allowance fails composition with `UNREVIEWED_NATIVE_LOOKUP`, the library name, and its jar.
`packaging/internal/verification/composed_host_probe.py` owns the allowance:

- `LINUX_SYSTEM_LOOKUPS` maps each name that a Linux Host may map from the system library directories to its admitted file names.
- `LINUX_UNADMITTED_LOOKUPS` records each reviewed name that the probe does not admit outside the runtime.

Read the calling class to decide which set the name belongs to, and record the reason in a comment.
Then run the composition checks again:

```shell
mise run composed:lint
mise run composed:tests
```

The local build scans the macOS donor's jars.
Complete-product qualification scans the Linux donor in `composed:assemble` on a Linux runner.
The scan cannot name a computed library name; it counts those calls.
Only Linux installed acceptance observes the libraries that a running Host actually maps.

### 8. Land the upgrade

A platform upgrade changes the product.
Review the upgrade in a [pull request](../.github/scripts/ci/README.md#land-a-pull-request) and verify product qualification on the resulting `main` commit.
`mise run ship` checks source only, and leaves product qualification to `main` CI.
When a ship check fails, ship prints the fix of each matching known failure, as the [ship guide](../.github/scripts/ci/README.md#ship-committed-work-to-main) describes.

## CI candidates and developer publication

CI selects its plan from the exact diff.
Reviewed documentation paths can use the `DOCUMENTATION` plan without a product candidate.
Installer examples, new paths, and unclassified changes keep full validation.
The [CI policy](../.github/scripts/ci/README.md#ci-validation-and-cache-policy) owns the complete plan table and selection rules.

The `PRODUCT` and `FULL` plans build and qualify a complete Control/Host pair.
CI fixes the candidate version to `0.0.<CI run number>` before compilation.
Retries retain that version and record the producer attempt separately.
The identity record retains the full run ID; the version uses an installer-compatible integer.
The candidate contains the installable payload and a typed identity record.
The record retains the build commit, Git tree, toolchain, platform, and every file digest.
CI retains candidates for 30 days.

Main CI builds a fresh candidate for every product run; it does not reuse pull-request payloads.

Successful main CI from a push triggers the developer publication workflow automatically.
A `DOCS_VALIDATED` result leaves the developer product pointer unchanged and publishes no candidate.
Product publication needs the exact run's `PRODUCT_VALIDATED` record.
It downloads the retained candidate and runs no Gradle build.
A separate promotion record binds the build commit to the merged commit and successful main run.
The immutable developer release contains both records.
If main advances before publication, the publisher retains the existing latest pointer.
`kast versions` lists qualified main builds from the published catalog.
`kast upgrade --channel preview` selects the latest qualified development build.

If current main has no qualified product candidate, start full CI manually:

```shell
gh workflow run ci.yml --ref main -f rollout=none -f rollout_case=all
```

Wait for that exact run to succeed with `PRODUCT_VALIDATED`.
Manual CI does not trigger developer publication automatically.

To publish that candidate or retry publication for current main, supply its successful CI run ID:

```shell
gh workflow run developer-release.yml --ref main -f run_id=<successful-main-CI-run-ID>
```

The publisher verifies the source and producer again.
An existing release must retain the same source and exact file digests.
A failed producer or expired artifact cannot authorize publication.
Older candidates without the identity record require a fresh main build.

Stable full and component releases retain their explicit semantic versions.
Those versions currently change compiled Kotlin, the native executable, and plugin metadata.
A different release version therefore requires a separate build.
Developer promotion never renames or edits a tested payload.

### Bootstrap release

The bootstrap is the Go frontend that `install.sh` downloads and verifies by digest for a preview dry run.
Every other selection uses the Python engine, which also admits older build records.
Its release is separate from every product release and from the preview channel.
Build the two executables from the module's bytes and its `toolchain` line:

```shell
mise run bootstrap:build --output build/bootstrap
```

The frontend gate builds them from two directories and compares the bytes.
The output also holds the third-party notices of those executables.
After a Go dependency or toolchain change, regenerate the notices:

```shell
mise run frontend-notices
```

The gate rejects notices that differ from the packages in the executable.
The Control product carries them in `share/kast/licenses/frontend`.
They do not cover the JVM libraries of a product.

Publication is a manual dispatch from `main`:

```shell
gh workflow run bootstrap-release.yml --ref main
```

The workflow runs the gate, builds the files, and creates the pre-release `bootstrap-<12 hex>`.
The tag names the Git tree of `control-go/`, so a repeated run with the same files changes nothing.
Other files, an incomplete draft, or a tag without a release stop the run.
A bootstrap never becomes the latest release, because the stable channel reads that pointer.
Pin the published digests in a separate pull request, after a local build produces the same digests.
Edit `packaging/internal/bootstrap/bootstrap_release.py`, then regenerate `install.sh`:

```shell
mise run bootstrap-generate
```

A new build record version needs a new bootstrap release and pin, because a bootstrap reads one version.

### Build evidence and dependency trust

CI pins Temurin 25.0.4 and retains Gradle task outputs.
The repository secret `GRADLE_ENCRYPTION_KEY` enables encrypted configuration-cache storage.
Fork workflows do not receive the key.
The process adapter records success, process failure, or execution refusal in `build/reports/ci/build-execution.json`.
Gradle profiles remain in `build/reports/profile`.
These reports support comparisons on matched source, toolchain, options, and runner capacity.

```shell
mise run build
mise run gradle assembleRelease
```

Dependency verification uses the checked `gradle/verification-metadata.xml` in strict mode.
IDE source and Javadoc attachments are trusted by artifact name so IDEA can import and
index dependencies without requiring a checksum update for each optional attachment.
This includes the Gradle distribution source archive. Compiled artifacts and dependency
metadata still require checked SHA-256 values. Source attachments are not checked for
tampering; do not treat them as evidence for release provenance. For an intentional
dependency update, review newly generated checksums against the publisher before
committing the metadata; keep verification enabled for builds and IDE sync.
A successful CLI build does not establish that IDEA imported the Gradle model.

### Installer policy

Keep the public installation path simple: select the latest qualified development build and replace Kast-owned assets.
Kast owns all directories for its installed assets, including Control, Host, and bundled agent guidance.
Replace stale contents within those directories.
End active Kast sessions when necessary to complete replacement.
Keep source workspaces, the IDEA application, and unrelated agent assets outside that ownership.

Artifact identity, checksums, contracts, and finite failure outcomes remain necessary.
A rollback or recovery result does not complete an update to the latest build.
After recovery succeeds, resolve the latest build again and complete its installation and Host activation.
The [installation reference](public/reference.mdx#install-and-update) covers the remote installer. See [updates and removal](public/updates.mdx) for restart behavior.

### Install a local build

Use [Install a checkout as an isolated managed product](#install-a-checkout-as-an-isolated-managed-product) for contributor builds.
That tool admits a clean committed checkout, assembles and qualifies its product, then uses the production activation owner.
It does not replace the user's installation. The desktop checkout scripts and Gradle `installLocal` task are retired.

Producer tooling retains independent component release inputs and package tasks:

```shell
mise run gradle assembleControlRelease -PcontrolVersion=0.50.0
mise run gradle assembleHostRelease -PhostedPluginVersion=0.49.0
```

A control release requires the canonical hosted contract and no host archive.
A host release packages its own runtime dependencies. `assembleRelease` remains
one fresh-install convenience for a selected pair. Changing a control version
does not change the host version or hosted contract.

Installation retires the previous release's semantic coordinator before it
switches the active release. The next semantic request starts the new one.

## Validate documentation

Kast uses one Mintlify site. Give each major reader question a page and list it in the appropriate sidebar group. Keep the README focused on what Kast does and the default installation path.

From the repository root, run:

```shell
mise run docs:mintlify-install
mise run docs:mintlify-validate
mise run docs:mintlify-links
mise run docs-preview --port 3000
```

Open `http://localhost:3000` and follow the sidebar, [question guide](public/use.mdx) and [CLI reference](public/reference.mdx) to each changed guide. Edit the MDX pages and `docs.json` together. Use the [documentation policy](internal/documentation-structure.md) for page purposes and source owners.

For an interrupted installation, rerun the installer: it resumes the recorded replacement journal or reports `RECOVERY_REQUIRED`.

### Installer development inputs

`packaging/internal/bootstrap/generate_bootstrap.py` owns the generated root `install.sh` and retained installer support membership.
Gradle's `generateInstallerSupport` projects that support and produces target-specific dependencies before packaging.
The producer uses uv with locked hashes and binary wheels. Installed setup copies admitted dependency files; it never runs a package manager.

The bootstrap downloads pinned private Python and XML dependency bytes. Self-contained setup is not offline setup.
The retained `install-candidate.sh` adapter uses only that private interpreter for upgrade, recorded recovery, and product removal.
Missing or changed support rejects before lifecycle execution. Historical installations keep their recorded compatibility contracts.

Product fixtures use a bounded local release source with production parsing and activation.
Contributor tooling can require Python and uv; installed lifecycle commands do not.
Restricted-PATH fixtures prove only their exercised process contracts, not native downloads, Host readiness, or release qualification.

`installedProductTest` consumes complete candidate and baseline directories, not a staged Control/Host pair.
The baseline must have a different qualified composition. The task does not assemble replacement artifacts.
One run exercises one part. The `upgrade` part upgrades a queried baseline and removes it.
The `fresh` part covers every other acceptance case, then removes the product and installs it again.
Each run writes a part receipt. Only the producer joins both parts into the complete receipt.
Supply pinned interpreter inputs, the native target, the part, and new evidence and receipt paths:

```shell
mise run gradle installedProductTest \
  -PkastAcceptanceCandidate="$CANDIDATE" -PkastAcceptanceBaseline="$BASELINE" \
  -PkastAcceptancePythonArchive="$PRIVATE_PYTHON_ARCHIVE" \
  -PkastAcceptanceDependency="$PRIVATE_DEPENDENCY" -PkastAcceptanceTarget="$TARGET" \
  -PkastAcceptancePart="$PART" \
  -PkastAcceptanceEvidence="$EVIDENCE" -PkastAcceptanceReceipt="$RECEIPT"
```

The evidence directory keeps `host-logs/`, which holds the last 512 KiB of each Host `idea.log` and `launcher.log`, at most 16 files.
It also keeps `stage-timings.json`, which records the elapsed milliseconds and exit code of each installation and command, up to 256 stages.
A stage that raised records no exit code.
Each command's `<case>.stderr-timeline.json` lists when each line of `<case>.stderr` arrived, in milliseconds from the stage's start, for up to 4096 lines.
The product's lifecycle events carry no timestamps, so these offsets show which event a slow command waited on.
The probe captures them before uninstall removes the logs on success and after the failure stop otherwise.

Version-pinned archives must match the installer contract. To stage historical
archives that require retired setup inputs, use their matching tagged installer.
The adjacent-patch acceptance helper supports archives with the current contract.

## Workspace readiness proof boundary

The [workspace recovery proof](reviews/workspace-readiness-recovery-989.md)
records ownership decisions, policy properties, production mutations and native
validation limits for issue #989.

`WorkspaceCapabilityReadiness` reports detached facts for `MODEL_PREPARATION`.
The IntelliJ query adapter validates the selected open, initialized project,
exact canonical root, complete current cached Gradle model, smart indexing,
K2 mode, and compatible running host. It then observes the existing retained
project epoch source. A ready observation carries the root, endpoint incarnation,
and opaque epoch. Missing or conflicting evidence produces an unavailable,
pending, or blocked outcome with a finite reason and supported next action.

This preparation observation grants no semantic execution authority. Semantic
queries still capture and validate the operation's source ownership, module,
dependency, compiler, content, PSI, and index requirements through their existing
admission boundaries. `validateWorkspaceEpoch` is the pure same-source final
freshness rule consumed by passive VFS admission. It rejects moved epochs,
different incarnations, and unavailable observations before a capability can be
issued. Retaining a ready snapshot or receiving a successful refresh callback
does not satisfy a later freshness check.

The query lifetime also exposes detached native execution settlement. Cancellation
and caller deadlines preserve each invocation's permit and diagnostic identity
through cleanup. Retirement denies new admission and late publication while
retaining outstanding invocation observations until their native work terminates.
Preparation reports pending native work with the retained model observation and
active operation identities. A retired endpoint incarnation remains blocked and
requires a newly attached host; it does not imply the live project was disposed.

The query owner retains its last successful preparation observation for the same
native project identity. If refresh or observation cancellation makes current
model checks unavailable, inspection still shows the earlier observed model and
the current rejection separately. History never substitutes for a new ready
observation or a final semantic freshness check.

The associated IntelliJ modules own the truthfulness of these observations and
native settlement guarantees. Pure tests establish the decisions conditional on
those guarantees; synthetic observations do not qualify IntelliJ behavior.
`WorkspaceEpochValidationTest` enumerates bounded sequences of model movement,
disposal, reopening, readmission, and irrelevant metadata changes. Its independent
oracle tracks fixture state and rejects deliberate stale-snapshot, retirement,
and incarnation-bypass mutations. `HostedWorkspaceReadinessTest` exercises the
production adapter projection with detached epoch sources and no native project,
filesystem, Git, import, or registration fixture.

## Compare complete engineering tasks

Use this procedure for a controlled budget comparison, after the ordinary [change review](public/review-changes.mdx) succeeds.
It defines a comparison, without a claim of measured time, heap use, or a completed native trial.

Keep source revisions, requests, fixtures, and host conditions fixed.
Restore only the disposable fixture between runs.
Keep response limits equal across profiles.

Record each measure for the whole task:

| Measure | Record |
| --- | --- |
| Share of tasks that complete | Tasks with the expected answer and passing project tests, divided by all trials. |
| Whole-task time | Time from discovery through the final test, with retries and recovery. |
| Extra steps | Extra calls, manual budget changes, and unresolved decisions. |
| Response size | Actual encoded bytes across all calls and pages. |
| Memory | Host heap use and charged checkpoint bytes as distinct measures. |
| Editor response | Editor responsiveness and cancellation settlement during the task. |
| Coverage and current state | Original completeness summaries, identity evidence, and stale-state rejection outcomes. |

Include controls for a smaller work grant, a stale reference, and caller cancellation.
Keep a typed rejection distinct from a completed task.
Do not raise retention quotas without memory evidence.
