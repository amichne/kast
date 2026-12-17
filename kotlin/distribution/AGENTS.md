---
type: Module Guide
title: "Kast distribution"
description: "Defines installation contracts, the management command graph, managed filesystem effects, and independent component releases."
resource: "repo://distribution"
tags: [kast, navigation]
timestamp: "2026-12-12T17:41:18Z"
source_revision: cc71160286471269817810a953186868cecc202d
code_sources:
  - path: kotlin/apps/management/build.gradle.kts
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/KastManagementMain.kt
  - path: kotlin/distribution/contract/build.gradle.kts
  - path: kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/configuration/ConfigurationSchemaDocument.kt
  - path: kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/configuration/KastConfigurationCatalogue.kt
  - path: kotlin/distribution/managed/build.gradle.kts
  - path: kotlin/distribution/managed/src/main/kotlin/io/github/amichne/kast/distribution/managed/ManagedHeadlessInstallation.kt
  - path: kotlin/adapters/headless/launch/src/main/kotlin/io/github/amichne/kast/distribution/managed/ManagedHeadlessLaunch.kt
  - path: kotlin/platform/filesystem/io/src/main/kotlin/io/github/amichne/kast/platform/filesystem/HostLaunchFiles.kt
  - path: kotlin/platform/process/src/main/kotlin/io/github/amichne/kast/platform/process/HostProcessPlatform.kt
  - path: kotlin/distribution/managed/src/main/kotlin/io/github/amichne/kast/distribution/managed/ManagedInstallationOwnedTree.kt
  - path: distribution/release/component_release.py
  - path: distribution/release/plugin-release.gradle.kts
x-slopsentral-claims: |
  claim schema-defaults "`ConfigurationSchemaDocument` defaults to operation `config-schema`, status `complete` and an empty list of operational limits."
    in kotlin/distribution/AGENTS.md#scope
    pins symbol kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/configuration/ConfigurationSchemaDocument.kt::ConfigurationSchemaDocument
---

# distribution

## Scope

Trace configuration through `contract` before changing installation effects. For component identity see [release admission](../../distribution/release/AGENTS.md).

`ConfigurationSchemaDocument` defaults to operation `config-schema`, status `complete` and an empty list of operational limits.

## Purpose

Defines installation contracts, the management command graph, managed filesystem effects, and independent component releases.

## Key Files

- [ConfigurationSchemaDocument.kt](contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/configuration/ConfigurationSchemaDocument.kt) - typed installed configuration.
- [ManagedInstallationOwnedTree.kt](managed/src/main/kotlin/io/github/amichne/kast/distribution/managed/ManagedInstallationOwnedTree.kt) - the admitted installation tree.
- Follow [Control dispatch](../../control-go/internal/frontend/AGENTS.md) before changing JVM command handling.
- [KastManagementMain.kt](../apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/KastManagementMain.kt) - the management process entry.
- [`plugin-release.gradle.kts`](../../distribution/release/plugin-release.gradle.kts) - Control and Host release tasks.
- [component_release.py](../../distribution/release/component_release.py) - component asset records and checksum admission.

## Subdirectories

- [contract/](contract/) - configuration, bootstrap, transport, and runtime identities.
- [JVM management](../apps/management/AGENTS.md) - management commands and lifecycle rules.
- [output/](output/AGENTS.md) - JSON projection and exact value preservation.
- [managed/](managed/) - installation trees, recovery receipts, IDE discovery, and endpoint effects.
- [Release assembly](../../distribution/release/AGENTS.md) - release records, product gates, SBOM files, and archive assembly.

## Entry Points

- Gradle projects: `:distribution:contract`, `:distribution:cli`, `:distribution:managed`, and `:distribution:output`.
- `assembleControlRelease` and `assembleHostRelease` package separate components. `assembleRelease` makes a fresh pair.

## Navigation Hints

- For public command behavior, read the nested JVM CLI guide.
- For configuration meaning, start in `contract`. For filesystem effects, trace admitted values into `managed`.
- `KAST_MANAGED_HEADLESS_STATE` selects private state through the configuration contract.
- `ManagedHeadlessInstallation` admits the selected runtime, private paths, bootstrap digest, and bundled JBR.
- [ManagedHeadlessLaunch](../adapters/headless/launch/) prepares heap, arguments and environment outside IntelliJ. Installation admission grants no project trust or workspace readiness.
- Follow private file writes into [filesystem I/O](../platform/filesystem/io/). [Process operations](../platform/process/) check the selected target, start the child and observe its lifetime. Keep shutdown decisions with the caller.
- Run `mise run module :headless:launch :platform:filesystem :platform:process` for preparation and start changes. Check [socket ownership](../platform/sockets/) separately with `mise run module :platform:sockets`.
- For archive or installer failures, continue into the packaging guide.
- Component versions are independent. Hosted compatibility uses exact contract identities and platform admission.
- Read the [root guide](../../AGENTS.md) for engineering rules.
