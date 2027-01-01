---
type: Engineering Guide
title: "Develop Kast"
description: "Read to set up the toolchain, choose a focused check, install a checkout or upgrade the IntelliJ platform."
resource: "repo://guidance/development.md"
tags: [kast, guidance]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: config/ci/tasks/dev.toml
  - path: gradle/libs.versions.toml
  - path: mise.toml
  - path: packaging/internal/composition/composition_platform.py
  - path: packaging/internal/composition/composition_recipe.py
  - path: packaging/internal/product/local_product_install.py
  - path: packaging/internal/verification/composed_host_boot.py
  - path: packaging/internal/verification/harness_launchd.py
  - path: packaging/internal/verification/local_acceptance.py
---

# Develop Kast

## Prepare the toolchain

- Run `mise install`. [mise.toml](../mise.toml) pins the JDK, Go, Node, uv and jq.
- In a shell without mise activation, run Gradle as `mise run gradle <task>`. The task uses the pinned JDK.
- In a cloud session, follow the [cloud session guide](../config/cloud-session/AGENTS.md).
- To change a tool version, edit `mise.toml` and run `mise lock --platform linux-x64,linux-arm64,macos-arm64`.
- `mise run hooks` installs the optional pre-commit and pre-push checks.
- A Build Scan is public. Publish one only after the user accepts the Gradle terms with `kastBuildScanTerms=yes`.

## Choose a focused check

Start with the smallest check that can fail. Name several modules to check them together.

| Change | Command |
| --- | --- |
| Any uncommitted change | `mise run fast` |
| A Kotlin module | `mise run module :query:service` |
| One Kotlin test class | `mise run gradle :coordinator:test --tests '*SavedConfigurationIngressTest'` |
| Build logic | `mise run gradle -p build-logic :test --tests '*VerificationGraphTaskTest'` |
| Go Control | `mise run frontend` |
| One offline packaging suite | `mise run suite packaging/tests/test-managed-bootstrap.py` |
| One packaging test case | `mise run packaging-python packaging/tests/test-installer-entrypoint.py <Class.test>` |
| Composition code | `mise run composed:lint`, then `mise run composed:tests` |
| A page, a guide or a claim | `mise run knowledge` |
| Generated files | `mise run generated` |

- For `:relation:intellij`, `:symbol:intellij` and `:runtime:hosted`, the module check starts the pinned IntelliJ Platform. For a faster loop, select one class with `--tests` on `nativeFixtureTest`.
- Most script suites run in a copy that holds only their declared files. When such a suite misses a file, declare the file in its `sealedInputs`.
- For a dependency update, compare each new checksum in `gradle/verification-metadata.xml` with the publisher. Keep verification strict.
- When you add or upgrade a shipped library, declare its terms in `config/third-party-notices`. After a Go dependency or toolchain change, run `mise run frontend-notices`.
- When a caller is missing from an answer, test one expected pair in [relation](../kotlin/engine/relation/AGENTS.md). Then check the limits in [traversal](../kotlin/engine/traversal/AGENTS.md), and then the retained page in [query](../kotlin/engine/query/AGENTS.md).

## Install a checkout as an isolated managed product

This procedure needs macOS ARM64 and a clean committed checkout. It never replaces the installation of the user.

```shell
mise run local-product install --root ~/.local/share/kast-local/my-branch --source /path/to/checkout
cd /path/to/workspace && ~/.local/share/kast-local/my-branch/bin/kast query --name MyClass --json
mise run local-product remove --root ~/.local/share/kast-local/my-branch
```

- Always start the product with `bin/kast` below the root. That command binds `HOME`, the XDG directories and `KAST_INSTALL_ROOT` to the root.
- Other variables pass through, including `GRADLE_USER_HOME` and each `KAST_*` setting. The product does not read your global Git or Gradle configuration.
- Use the `remove` command to delete a root. It stops each Host and retires the launchd jobs first.
- To list leaked launchd jobs of a test harness, run `mise run harness-launchd`. Add `--retire` to remove them. It never selects the real installation.
- The receipt `local-product.json` gives no release qualification.

## Upgrade the IntelliJ platform

Some checks that find platform defects are off by default. Do these steps in order before you land the upgrade.

1. Change these pins in one commit:
   - `idea-platform-build` and `idea-kotlin-compiler` in [libs.versions.toml](../gradle/libs.versions.toml).
   - `BUILD` in [composition_recipe.py](../packaging/internal/composition/composition_recipe.py).
   - `DONOR_ORIGIN`, each donor `archive_sha256` and the platform lines in [composition_platform.py](../packaging/internal/composition/composition_platform.py).
   - `DONOR` in [local_product_install.py](../packaging/internal/product/local_product_install.py) and the `donor` values in [composed-linux.yml](../.github/workflows/composed-linux.yml).
2. Take each donor from the `idea/<version>` release of `JetBrains/intellij-community`. The license of the unified IntelliJ IDEA download forbids redistribution, and composition rejects that archive with `PROPRIETARY_DONOR`.
   On `UNREVIEWED_BUILD_TERMS`, read the new terms. Then change `REVIEWED_BUILD_TERMS` in [composition_notice.py](../packaging/internal/composition/composition_notice.py).
3. Keep every older line in `RECORDED_PLATFORM_LINES`. Installed products on those lines must still upgrade, stop and uninstall. The list must include the line of `platformBuild` in [acceptance-baseline.json](../config/ci/acceptance-baseline.json).
4. Run `mise run generated --write platform-lines`. Search for the old line and donor names, for example with `git grep -nE 'idea-263|idea-2026\.3'`, and update each match that is not a recorded line.
5. Run the scoped check of each module that compiles against the platform:

   ```shell
   mise run module :protocol:contract :workspace:gradle-android :workspace:intellij-read \
     :symbol:intellij :source:intellij :relation:intellij :diagnostic:intellij \
     :change:intellij :runtime:hosted
   mise run gradle verifyKastArchitecture
   ```

   On `CARRIER_CHANGED`, review the change and run `mise run semantic-carrier-review <artifact>`. On `STALE_GRAPH`, regenerate `verification-graph`.
6. Run the semantic fixtures. On `DISTRIBUTION_CHANGED`, run `mise run semantic-pin-refresh`. Never copy the vendored files by hand.

   ```shell
   KAST_SEMANTIC_FIXTURES=true mise run gradle verifyKotlinSemanticInventory verifyKotlinSemanticCoverage
   ```

7. Run `mise run generated`, `mise run json`, `mise run closed-flow`, `mise run composed:lint` and `mise run composed:tests`.
8. On macOS ARM64, commit the work. Build a candidate with a `0.0.N` version, boot its Host and run both acceptance parts. `$CANDIDATE` and `$BOOT_EVIDENCE` must name new directories.

   ```shell
   mise run local-product build --output "$CANDIDATE" --version "$VERSION"
   mise run packaging-python packaging/internal/verification/composed_host_boot.py \
     --runtime "$CANDIDATE/payload/kast-runtime-v$VERSION-macos-aarch64.zip" \
     --target macos-aarch64 --version "$VERSION" --evidence "$BOOT_EVIDENCE"
   mise run local-acceptance --part fresh --candidate "$CANDIDATE"
   mise run local-acceptance --part upgrade --candidate "$CANDIDATE"
   ```

9. On `UNREVIEWED_NATIVE_LOOKUP`, read the calling class. Add the name to `LINUX_SYSTEM_LOOKUPS` or `LINUX_UNADMITTED_LOOKUPS` in [composed_host_probe.py](../packaging/internal/verification/composed_host_probe.py), with the reason in a comment. The local build scans only the macOS donor.
10. [Land the pull request](../.github/scripts/ci/AGENTS.md#land-a-pull-request). Then verify the product qualification on `main`, because only that run observes the Linux product.
