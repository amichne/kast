---
type: Module Guide
title: "Kast build-logic"
description: "Defines Gradle conventions, effect ownership, architecture gates, and generated contracts."
resource: "repo://build-logic"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: build-logic/build.gradle.kts
  - path: build-logic/kotlin-rules/src/main/kotlin/conventions/KotlinRules.kt
  - path: build-logic/src/main/kotlin/conventions/KotlinScanTask.kt
  - path: build-logic/src/main/kotlin/kast.architecture.gradle.kts
  - path: build-logic/src/main/kotlin/kast.kotlin-quality.gradle.kts
  - path: build-logic/src/main/kotlin/kast.public-query-contract.gradle.kts
  - path: build-logic/src/main/kotlin/support/architecture/ModuleImpact.kt
  - path: build-logic/src/main/kotlin/support/architecture/gradle/GenerateVerificationGraphTask.kt
  - path: build-logic/src/main/kotlin/support/architecture/gradle/TopologyImpactTask.kt
  - path: build-logic/src/main/kotlin/support/architecture/knowledge/ModuleKnowledgeProjection.kt
  - path: build-logic/src/main/kotlin/support/architecture/policy/KastCleanSlateModules.kt
  - path: build-logic/src/main/kotlin/support/tasks/SealedVerificationTask.kt
  - path: build-logic/src/main/kotlin/support/tasks/VerificationReportTask.kt
  - path: build-logic/src/main/kotlin/support/tasks/nativefixtures/CompileDependencyFixture.kt
  - path: build-logic/src/main/kotlin/support/tasks/verification/VerifyDistributionTasks.kt
  - path: build-logic/src/test/kotlin/SealedVerificationTaskTest.kt
  - path: build-logic/src/test/kotlin/VerificationReportTaskTest.kt
x-slopsentral-claims: |
  claim tracked-guides "`generateKastModuleKnowledge` takes its guide inventory from Git’s index, selecting files named `AGENTS.md`."
    in build-logic/AGENTS.md#scope
    pins lines build-logic/src/main/kotlin/kast.architecture.gradle.kts#L54-L61
    pins lines build-logic/src/main/kotlin/kast.architecture.gradle.kts#L63-L72

  claim module-scope "The projection orders governing guides from the root to the module directory and lists guides strictly below the module separately."
    in build-logic/AGENTS.md#scope
    pins lines build-logic/src/main/kotlin/support/architecture/knowledge/ModuleKnowledgeProjection.kt#L136-L159
    pins lines build-logic/src/main/kotlin/support/architecture/knowledge/ModuleKnowledgeProjection.kt#L275-L282
---

# build-logic

## Scope

Change Gradle conventions and module policy here. For claim validation use the [ledger workflow](../guidance/guide-maintenance.md).

`generateKastModuleKnowledge` takes its guide inventory from Git’s index, selecting files named `AGENTS.md`.
The projection orders governing guides from the root to the module directory and lists guides strictly below the module separately.

## Purpose

Defines Gradle conventions, effect ownership, architecture gates, generated contracts, and repository citation evidence.

## Key Files

- [Module facts convention](src/main/kotlin/kast.module-facts.gradle.kts) - lazy artifacts for module facts, production classes, and source roots.
- [ProjectOutput.kt](src/main/kotlin/support/ProjectOutput.kt) - generated output dependencies between isolated projects.
- [Architecture convention](src/main/kotlin/kast.architecture.gradle.kts) - module architecture and repository knowledge validation.
- [ModuleImpact.kt](src/main/kotlin/support/architecture/ModuleImpact.kt) - selection and shortest dependency paths over the declared production graph.
- [TopologyImpactTask.kt](src/main/kotlin/support/architecture/gradle/TopologyImpactTask.kt) - opt-in report without source compilation or compiler authority.
- [GenerateVerificationGraphTask.kt](src/main/kotlin/support/architecture/gradle/GenerateVerificationGraphTask.kt) - all-configuration consumers, declared source roots, and authored input digests for CI.
- [KastCleanSlateModules.kt](src/main/kotlin/support/architecture/policy/KastCleanSlateModules.kt) - the admitted module topology.
- [SourceReadProofs.kt](src/main/kotlin/support/architecture/SourceReadProofs.kt) - the closed list of read operations and the one creator of the imported-source proof.
- [Kotlin quality convention](src/main/kotlin/kast.kotlin-quality.gradle.kts) - format, `Detekt`, and file-length gates.
- [KotlinRules.kt](kotlin-rules/src/main/kotlin/conventions/KotlinRules.kt) - the compiler and `Detekt` rules of every Kotlin module and of `build-logic` itself.
- [CompileDependencyFixture.kt](src/main/kotlin/support/tasks/nativefixtures/CompileDependencyFixture.kt) - declared compiler inputs and atomic dependency archives for native fixtures.
- [VerificationReportTask.kt](src/main/kotlin/support/tasks/VerificationReportTask.kt) - explicit process inputs, local task history, and diagnostic reports.
- [SealedVerificationTask.kt](src/main/kotlin/support/tasks/SealedVerificationTask.kt) - cacheable script suites run in a sealed copy of their declared repository inputs.
- [Public query convention](src/main/kotlin/kast.public-query-contract.gradle.kts) - public schema generation parity and its regression gate.
- [KotlinScanTask.kt](src/main/kotlin/conventions/KotlinScanTask.kt) - typed requests for the isolated syntax scanners of `verifyJsonContracts` and `verifyClosedFlow`.

## Subdirectories

- [kotlin-rules/](kotlin-rules/) is a separate build, because a build cannot apply a plugin that it compiles. The main source set of `build-logic` compiles and checks the same files. Apply `kast.build-logic-rules` in each new `build-logic` project.
- [project-layout/](project-layout/) checks Gradle project names and locations before project configuration. Keep settings independent of the product’s Kotlin plugin.
- [src/main/kotlin/conventions/](src/main/kotlin/conventions/) - shared JVM conventions and verification tasks.
- [src/main/kotlin/conventions/syntax/](src/main/kotlin/conventions/syntax/) - the isolated Kotlin syntax parser.
- [src/main/kotlin/conventions/jsoncontracts/](src/main/kotlin/conventions/jsoncontracts/) - manual JSON expressions.
- [src/main/kotlin/conventions/closedflow/](src/main/kotlin/conventions/closedflow/) - jumps and adapters that keep a value from being closed.
- [src/main/kotlin/kast/role/](src/main/kotlin/kast/role/) - module roles and permitted effects.
- [src/main/kotlin/support/architecture/](src/main/kotlin/support/architecture/) - architecture facts, policy, and projections.
- [src/test/](src/test/) - policy and projection tests.

## Entry Points

- Root `settings.gradle.kts` includes this separate Gradle build.
- Keep each project's mutable Gradle model inside its own convention. Share outputs through consumable configurations.
- Read logical paths, project directories, capabilities and roles from [the project inventory](../gradle/projects.tsv). Resolve project outputs separately because distinct Gradle paths can share Maven coordinates.
- Run `mise run gradle -p build-logic :test --tests '*VerificationGraphTaskTest'` for the isolated graph tests. Run `mise run gradle -p build-logic :project-layout:test` for the settings tests.
- The build-logic `check` task includes the separate JSON parser suite. A focused `test` invocation excludes that suite.
- Run `mise run json` from the repository root for the JSON syntax gate, and `mise run closed-flow` for the closed-flow gate.
- Run `mise run module :distribution:cli` for one module's quality guards and unit tests. Keep product assembly in the full gate.
- Run `mise run gradle topologyImpact -PkastTopologyModules=:workspace:contract` for declared downstream module impact.
- Run `mise run generated --write verification-graph` for production, test, and fixture consumers. It runs `generateVerificationGraph` and records the report in `config/ci/verification-graph.json`; examine the diff.
- `verifyVerificationGraph` rejects a snapshot that differs from the current Gradle declarations.
- Set `kastTopologyEnabled=false` to disable `topologyImpact`. It covers declared production dependencies only. It proves neither source usage nor complete test impact.

## Navigation Hints

- For dependency failures, start with the module role and the reported architecture policy.
- For existing structural debt, read [the baseline rules](../config/AGENTS.md#baselines-and-allowances). Do not enlarge allowances to pass a gate.
- Release assembly belongs to `distribution/release` and `.github/scripts/release`.
- Read the [root guide](../AGENTS.md) for engineering rules.

## Native distribution inventory

`VerifyControlDistributionTask` keeps exactly one native executable, the Control executable, and admits no other native file.
Its bounded report records candidate paths, sizes, digests, header bytes, classifications, and complete counts before rejection.
Read `build/reports/distribution/control-native-inventory.json` after an inventory failure.
