# Kotlin semantic coverage inventory

> [!WARNING]
> The product now builds against IntelliJ `263.8311.190` with Kotlin plugin compiler `2.5.0-ij263-59`.
> This pin still records the `262` evidence below.
> The inventory gate checks compiler and distribution identity. The old pin cannot prove correspondence for `ij263`.
> The execution gate independently checks current JUnit reports against `cases.tsv`.
> The default build skips these gates; see `config/ci/semantic-fixture-tasks.txt`.

## Recorded 262 distribution

The recorded inventory gate passed for 164 declared FIR identities. Its strict check used the published `ij262-34` FIR source evidence.

The recorded adapter used the Kotlin plugin from `ideaIC:262.9437.185`. Its Analysis API and FIR classes reside in `kotlin-plugin.jar`. Its compiler resource reports `2.4.20-ij262-34`.

The separate bundled command-line compiler reports `2.3.20-release-208`. The Gradle Kotlin version is `2.4.21`. These identities describe different compiler consumers.

The upstream pin names `build-2.4.20-ij262-35` at `7342188118e8c24e12b5447f4430730ccc9c1989`.
JetBrains publishes the binary and source archives for `kotlin-compiler-fir-for-ide:2.4.20-ij262-34`.
All 4,486 published classes equal their unchanged bundled plugin entries.
All 1,809 published source files equal the pinned upstream Git blobs under `compiler/fir`.
The published visitor also equals the preserved visitor source.
This proves exact correspondence for the audited FIR source scope.

The producer POM, SPDX record, checksums, and complete source map reside in `upstream/provenance`.
The strict gate needs both peer archives and the actual bundled JARs.
The gate rejects a declared `EXACT_SOURCE` label without admitted source evidence.
No public `ij262-34` Git tag resolved during this work.
The entire compiler's build commit and non-FIR source correspondence remain unproved.

The adapter enum declares `ZERO`, `AT_MOST_ONCE`, `EXACTLY_ONCE`, `AT_LEAST_ONCE`, `MORE_THAN_ONCE`, and `UNKNOWN`. The delivery scope names four standard-library invocation kinds. `ZERO` and `MORE_THAN_ONCE` remain separate, unproved adapter cases.

## Artifacts

- `pin.toml` records compiler identities, upstream identities, hashes, and the unresolved correspondence.
- `upstream/FirTree.kt` preserves the full upstream declaration inventory.
- `upstream/FirVisitor.kt` provides an independent upstream generator result for the element population.
- `upstream/commit.txt` preserves the Git commit object. Its Git object identity must equal the pin.
- `upstream/binary-fir-elements.txt` records the 164 visitor identities from the adapter binary.
- `inventory.tsv` keeps every extracted element, category, declaration property, and source line.
- `classifications.tsv` assigns exactly one disposition, reason, and evidence reference to each element.
- `upstream/resolver-source-index.tsv` records 1332 upstream resolver source identities and their Git blob identities.
- `selected-fixtures.tsv` pins six source fixtures and 18 upstream expected artifacts.
- `inventory-evidence-cases.tsv` records two independently assigned R0 case IDs. The recorded baseline supplies their actual result identities.
- `compiler-facts.tsv` is a research ledger, not a gate input. A row that cites a JUnit report or a `build/test-results/` directory describes one local run, so it is historical.

The `inputs` gate derives the historical rows from those citations and reports their count.
It rejects `cases.tsv`, `classifications.tsv`, or `inventory-evidence-cases.tsv` when one of them names a historical fact.
Current native evidence comes from the `nativeFixtureTest` and `semanticCoverageFixtureTest` reports of the run under review.
CI retains them in the `ci-source-reports-*` artifact.

The selected upstream files preserve their bytes, directives, file and module markers, diagnostic markers, and expected output. Their hashes protect this preservation. The audit does not adapt or run these upstream fixtures.

`FirBlock` has the traversal-only disposition. The recorded native lazy fixture keeps the exact `InterestRatesClientImpl` constructor occurrence inside its callback block. This proof covers that scoped fixture only.

The other 163 entries remain unsupported because they lack item-specific executable evidence for the declared relation. An unsupported disposition records an unproved obligation. It cannot satisfy the required trace-completion gate.

Implemented and traversal-only dispositions need passing evidence for their declared case IDs. A manifest entry alone supplies no execution evidence. The execution gate rejects missing, duplicate, unexpected, skipped, failed, erroneous, and zero result populations.

## Commands

From `config/kotlin-semantic-coverage/tooling`, run the checks:

```sh
uv run --locked ruff format --check .
uv run --locked ruff check .
uv run --locked pyright
uv run --locked pytest
uv run --locked --script inventory.py --self-test
```

The tests audit the recorded evidence against `tooling/fixtures/recorded-catalogue.toml`, the catalogue that the pin describes.
They do not read the live `gradle/libs.versions.toml`. Against the live catalogue, the gate reports `COMPILER_PIN_DRIFT` until the pin records `263` evidence.

For the recorded R0 evidence, run the accounting gate:

```sh
uv run --locked --script inventory.py audit \
  --required-cases ../inventory-evidence-cases.tsv \
  --junit ../evidence/baseline/hosted/TEST-io.github.amichne.kast.runtime.hosted.NativeScopedCacheManagerTraceTest.xml
```

For the actual adapter inventory, add the live binary inputs:

```sh
uv run --locked --script inventory.py audit \
  --require-element-correspondence \
  --plugin-jar /path/to/extracted/kotlin-plugin.jar \
  --compiler-common-jar /path/to/extracted/kotlinc.kotlin-compiler-common.jar \
  --javap /path/to/javap \
  --required-cases ../inventory-evidence-cases.tsv \
  --junit ../evidence/baseline/hosted/TEST-io.github.amichne.kast.runtime.hosted.NativeScopedCacheManagerTraceTest.xml
```

The tool hashes the actual JARs and reads their version resources. It runs `javap` against an owned snapshot of the admitted plugin bytes. The live visitor population must equal the upstream population. A replacement plugin fails even when the catalogue stays unchanged.

For the strict FIR source claim, add both published archives:

```sh
uv run --locked --script inventory.py audit \
  --require-correspondence \
  --plugin-jar /path/to/extracted/kotlin-plugin.jar \
  --compiler-common-jar /path/to/extracted/kotlinc.kotlin-compiler-common.jar \
  --fir-binary-jar /path/to/kotlin-compiler-fir-for-ide-2.4.20-ij262-34.jar \
  --fir-sources-jar /path/to/kotlin-compiler-fir-for-ide-2.4.20-ij262-34-sources.jar \
  --javap /path/to/javap \
  --required-cases ../inventory-evidence-cases.tsv \
  --junit /path/to/the/current/R0/junit/report.xml
```

Get the exact [binary archive](https://packages.jetbrains.team/maven/p/ij/intellij-dependencies/org/jetbrains/kotlin/kotlin-compiler-fir-for-ide/2.4.20-ij262-34/kotlin-compiler-fir-for-ide-2.4.20-ij262-34.jar) and [source archive](https://packages.jetbrains.team/maven/p/ij/intellij-dependencies/org/jetbrains/kotlin/kotlin-compiler-fir-for-ide/2.4.20-ij262-34/kotlin-compiler-fir-for-ide-2.4.20-ij262-34-sources.jar).
The admitted witness keeps their hashes, the upstream revision, source-map identity, and matched populations.
Missing archives, changed bytes, duplicate entries, source omissions, mismatched coordinates, and reused proof from another pin reject.
The archives serve as comparison inputs. They do not replace the compiler or alter the installed IDE.

For the complete executable manifest, run the execution gate with reports from the actual run:

```sh
uv run --locked --script inventory.py execution \
  --required-cases ../cases.tsv \
  --junit /path/to/the/selected/actual/junit/reports
```

The manifest needs `case_id` and `test_result_id` columns. A result identity has the form `classname#method`. Each case needs a distinct result identity. The parser keeps `PASS`, `FAIL`, `ERROR`, `SKIP`, and `NOT_RUN` separate. A suite-level error remains a separate setup or suite failure. A test case error remains `ERROR` without an inferred cause.

## Frozen semantic resources

The separate input gate covers 53 immutable semantic resources. R1 supplies 25 resources. R2 supplies 26 resources. The reviewed R4 table supplies two resources.

The authored case manifests define the expected sources. The R1 identity table supplies hashes for its shared source inputs. The R2 manifest supplies its own source hashes. The separate R4 table preserves the two directly referenced control inputs.

```sh
uv run --locked --script inventory.py inputs
```

The gate rejects changed bytes, missing resources, duplicate identities, extra identities, extra source files, and mismatched hashes between independent manifests.
Assertion files remain outside the resource population. Changes to assertion files do not change these source identities.

For reviewed request, scope, and budget carriers, pass a separate table:

```sh
uv run --locked --script inventory.py inputs \
  --reviewed-carriers /path/to/reviewed-carriers.tsv
```

That table needs `artifact` and `sha256` columns. Each artifact names a file relative to the repository. A declared carrier must exist and match its reviewed hash. Duplicate or empty carrier tables fail.

A changed carrier fails with `CARRIER_CHANGED`. The report lists its reviewed and current hashes in `changed_carriers` and names the command that records the change. Review the change first. Then record the current hash of each reviewed carrier:

```sh
mise run semantic-carrier-review kotlin/adapters/intellij/relation/src/nativeTest/kotlin/io/github/amichne/kast/relation/intellij/NativeReviewedValueFixture.kt
```

The command updates the digests of the named carriers and matching `source_fixture` rows in `cases.tsv`. It leaves identities, outcomes, scopes and oracles unchanged. A missing file or unknown carrier is rejected before any write. `mise run module` runs the input checks for each owner.

Every case pins the complete bytes of its declared source. `SOURCE_CHANGED` reports a stale `input_sha256`. Review the source and its expected behavior first. For a source outside the carrier table, record its reviewed SHA-256 in each matching case. A change to a shared fixture can affect several cases.

Each native owner also checks `verifySemanticDeclarations` during `check`, `scopedCheck` and before its dedicated semantic suite. The check compares public JUnit 3 methods in the compiled fixture classes with the owner's manifest rows. It uses the same whole-class and exact-method selections as the suite and runs even when the optional semantic execution is disabled. A rename requires reviewing both the case identity and its oracle. Only the execution gate can establish a passing result.

A carrier hash protects the entire file. It does not isolate semantic values from assertions in the same file. The integrator owns the reviewed carrier selection.

The resource gate proves file identity and population accounting. It does not prove compiler success, fixture consumption, current workspace admission, or trace completion. The exact native case gate supplies separate behavior evidence.

## Evidence limits

The validation tests prove rejection of negative controls. A live control adds one archive entry while it keeps the original visitor bytecode. The changed archive fails with `DISTRIBUTION_CHANGED` under the unchanged catalogue. They do not provide new native semantic results. The copied baseline remains evidence of the recorded run only.

The audit keeps the full FIR population. It does not use relevance classifications to prune descendants. The selected upstream fixtures remain `NOT RUN` through Kast. The recorded FIR source correspondence applies only to the pinned distribution. Other compiler source scopes remain unproved.

The tool reads owned inventory files, declared source files, adapter JARs, and selected JUnit reports. It uses an owned temporary snapshot for the binary read. It does not change an installed IDE.

## Upstream provenance and license

The source comes from [JetBrains Kotlin at the pinned commit](https://github.com/JetBrains/kotlin/tree/7342188118e8c24e12b5447f4430730ccc9c1989). The [upstream generator guide](upstream/Readme.md) identifies `FirTree.kt` as its element inventory.

The extraction used a shallow Git checkout of `build-2.4.20-ij262-35`. `git ls-tree -r HEAD analysis/analysis-api/testData/components/resolver` supplied the independent resolver index. `git show HEAD:<path>` supplied every copied upstream artifact. `javap -classpath <adapter-plugin.jar> org.jetbrains.kotlin.fir.visitors.FirVisitor` supplied the independent binary element population.

The original source notices remain in the copied files. [Apache License 2.0](upstream/LICENSE.txt) governs the upstream source and fixtures. The upstream source names JetBrains and Kotlin contributors as copyright owners.
