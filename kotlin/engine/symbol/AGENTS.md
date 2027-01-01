---
type: Module Guide
title: "Kast symbol"
description: "Defines declaration discovery and exact identity, with domain services and Kotlin compiler adapters for IntelliJ IDEA."
resource: "repo://symbol"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/engine/symbol/contract/build.gradle.kts
  - path: kotlin/engine/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/CanonicalCompilerSignature.kt
  - path: kotlin/engine/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/DeclarationKey.kt
  - path: kotlin/engine/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/LocalDeclarationAddress.kt
  - path: kotlin/engine/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/discovery/SymbolDiscoveryRequest.kt
  - path: kotlin/adapters/intellij/symbol/build.gradle.kts
  - path: kotlin/adapters/intellij/symbol/src/main/kotlin/io/github/amichne/kast/symbol/intellij/IntellijIncrementalDeclarationDiscovery.kt
  - path: kotlin/adapters/intellij/symbol/src/main/kotlin/io/github/amichne/kast/symbol/intellij/IntellijPsiExactDeclarationLookup.kt
  - path: kotlin/adapters/intellij/symbol/src/main/kotlin/io/github/amichne/kast/symbol/intellij/IntellijScopedDeclarationEnumeration.kt
  - path: kotlin/adapters/intellij/symbol/src/nativeTest/kotlin/io/github/amichne/kast/symbol/intellij/LocalDeclarationOwnerNativeTest.kt
  - path: kotlin/engine/symbol/service/build.gradle.kts
  - path: kotlin/engine/symbol/service/src/main/kotlin/io/github/amichne/kast/symbol/service/ExactRevalidationService.kt
  - path: kotlin/engine/symbol/service/src/main/kotlin/io/github/amichne/kast/symbol/service/SymbolDiscoveryService.kt
  - path: kotlin/engine/symbol/service/src/main/kotlin/io/github/amichne/kast/symbol/service/SymbolExactService.kt
x-slopsentral-claims: |
  claim discovery-kinds "`SymbolDiscoveryKind` includes text search, while `SymbolNameDiscoveryKind` admits only files, classes and symbols."
    in kotlin/engine/symbol/AGENTS.md#scope
    pins symbol kotlin/engine/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/discovery/SymbolDiscoveryRequest.kt::SymbolDiscoveryKind
    pins symbol kotlin/engine/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/discovery/SymbolDiscoveryRequest.kt::SymbolNameDiscoveryKind
---

# symbol

## Scope

Use discovery for candidate selection and exact lookup for identity. Keep compiler effects in [the IntelliJ adapter](../../adapters/intellij/symbol/).

`SymbolDiscoveryKind` includes text search, while `SymbolNameDiscoveryKind` admits only files, classes and symbols.

## Purpose

Defines declaration discovery and exact identity, with domain services and Kotlin compiler adapters for IntelliJ IDEA.

## Key Files

- [SymbolDiscoveryRequest.kt](contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/discovery/SymbolDiscoveryRequest.kt) - discovery scope and constraints.
- [SourceRootCoverage.kt](contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/SourceRootCoverage.kt) - the evidence sources of a read and the coverage check that proves them imported.
- [CanonicalCompilerSignature.kt](contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/CanonicalCompilerSignature.kt) - compiler-grounded declaration identity.
- [DeclarationKey.kt](contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/DeclarationKey.kt) - the key of a source declaration or of a library function, without a location or a snapshot. Each kind of library key has its own tag, so a more exact one is a new kind. A committed file can hold it, so an incompatible format needs a new version prefix.
- [LocalDeclarationAddress.kt](contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/LocalDeclarationAddress.kt) - qualified and local declaration addresses.
- [SymbolDiscoveryService.kt](service/src/main/kotlin/io/github/amichne/kast/symbol/service/SymbolDiscoveryService.kt) - current-authority discovery admission.
- [SymbolExactService.kt](service/src/main/kotlin/io/github/amichne/kast/symbol/service/SymbolExactService.kt) - exact lookup admission.
- [ExactRevalidationService.kt](service/src/main/kotlin/io/github/amichne/kast/symbol/service/ExactRevalidationService.kt) - fresh reacquisition of a detached exact locator.
- [IntellijScopedDeclarationEnumeration.kt](../../adapters/intellij/symbol/src/main/kotlin/io/github/amichne/kast/symbol/intellij/IntellijScopedDeclarationEnumeration.kt) - scope and kind constraints before enumeration.
- [IntellijIncrementalDeclarationDiscovery.kt](../../adapters/intellij/symbol/src/main/kotlin/io/github/amichne/kast/symbol/intellij/IntellijIncrementalDeclarationDiscovery.kt) - bounded discovery with structural continuation positions.
- [IntellijPsiExactDeclarationLookup.kt](../../adapters/intellij/symbol/src/main/kotlin/io/github/amichne/kast/symbol/intellij/IntellijPsiExactDeclarationLookup.kt) - declaration ancestry within one file.

## Subdirectories

- [contract/](contract/) - identities, selectors, discovery requests, and outcomes.
- [service/](service/) - discovery, exact lookup, and revalidation.
- [adapters/intellij/symbol/](../../adapters/intellij/symbol/) - PSI enumeration, K2 identity, and exact resolution.

## Entry Points

- Gradle projects: `:symbol:contract`, `:symbol:service`, and `:symbol:intellij`.
- `check` and `scopedCheck` in `:symbol:intellij` include `nativeFixtureTest`.
- Check [semantic coverage selection](../../../guidance/testing.md?x-slopsentral-claim=fixture-selection#rules) separately before reporting compiler evidence.
- `:symbol:intellij:semanticCoverageFixtureTest` proves local compiler owners through the pinned IntelliJ fixtures. The root `verifyKotlinSemanticCoverage` gate admits its exact case population.

## Navigation Hints

- For excessive candidate work, examine scope and kind admission before compiler projection.
- For ambiguity or stale identity, examine contract and service admission before the compiler adapter.
- Read the [root guide](../../../AGENTS.md) for engineering rules.

## Exact declaration boundary

- [IntellijPsiExactDeclarationLookup.kt](../../adapters/intellij/symbol/src/main/kotlin/io/github/amichne/kast/symbol/intellij/IntellijPsiExactDeclarationLookup.kt) owns file-bounded declaration ancestry. `PsiNamedElement` also includes files and directories: stop before `PsiFileSystemItem`, never treat these containers as declarations, and never request their parents. Continue checking all in-file ancestors; a first match must not erase ambiguity, stale PSI, or unsupported matching declarations. File validity and scope remain admission checks in `findLive`.
- [IntellijExactDeclarationFileBoundaryTest.kt](../../adapters/intellij/symbol/src/test/kotlin/io/github/amichne/kast/symbol/intellij/IntellijExactDeclarationFileBoundaryTest.kt) proves traversal limits, retained evidence, and closed rejection behavior with strict PSI observations. [IntellijExactDeclarationPhysicalPsiTest.kt](../../adapters/intellij/symbol/src/test/kotlin/io/github/amichne/kast/symbol/intellij/IntellijExactDeclarationPhysicalPsiTest.kt) exercises the production lookup with real file-backed Kotlin and Java PSI and actual containing directories. Standalone doubles or in-memory files alone cannot prove filesystem-boundary behavior.
- Start validation with `mise run gradle :symbol:intellij:test --tests '*IntellijExactDeclaration*'`, then the owning module and affected consumers. These tests establish PSI lookup behavior, not K2 identity availability or installed-host qualification; keep those separate proofs.
