---
type: Engineering Guide
title: "JSON contract allowances"
description: "Read before changing an allowance for a manual JSON expression."
resource: "repo://config/json-contracts"
tags: [kast, navigation]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: config/json-contracts/baseline.json
  - path: build-logic/src/main/kotlin/conventions/KotlinScanVerification.kt
  - path: build-logic/src/main/kotlin/conventions/jsoncontracts/KotlinJsonContractScanner.kt
---

# JSON contract allowances

## Scope

Run `mise run json`. Root `check` and `productBuildGate` require the same task, `verifyJsonContracts`. It covers production, tests, fixtures and build logic, and it never writes an allowance.
Read [JSON contracts](../../guidance/json-contracts.md) before you design a JSON shape.

- Use a DTO for each new production shape. Do not add an allowance for it.
- Add an allowance only for an intentionally malformed or incompatible negative test, or for an independent expected-shape fixture. State the reason in `justification`.
- Each allowance covers one exact expression: `path`, `scope`, `kind`, `sha256` and a positive `count`. Take these values from `build/reports/json-contracts/report.json`. There are no glob allowances.
- A changed literal, or a move to another file or named scope, needs a new fingerprint. A copy in the same scope raises the count.
- When an expression goes away, remove its allowance or reduce the count. A stale allowance fails the check.
- A snippet in a string that contains a JSON object or array is also a manual fixture.

A pass is syntax evidence. The scan does not see assembled maps, helper functions, reflection or type aliases. It does not prove field semantics or wire-schema validity. Keep focused tests of the encoded shape and the schema checks beside it.
