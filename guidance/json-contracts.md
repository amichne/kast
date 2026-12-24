---
type: Engineering Guide
title: "Kast JSON contracts"
description: "Read before changing a fixed JSON contract or its serialization."
resource: "repo://guidance/json-contracts.md"
tags: [kast, guidance]
timestamp: "2026-12-16T18:40:00Z"
source_revision: 07f92a9ab7b43fcd52859af6ed4f4ad06e99b7d3
code_sources:
  - path: config/json-contracts/README.md
---

# JSON contracts

Read this guide before you change a fixed JSON request, response, record or fixture.

## Rules

- Serialize types; never hand-assemble fixed contracts. Model fixed JSON requests, responses, notifications, diagnostics, persisted records, qualification witnesses, and valid test fixtures with typed DTOs and the serialization library. In Kotlin, use `@Serializable` data classes, sealed variants, and enums. Do not construct these shapes with JSON builders, maps, string interpolation, or `Any`.
- Decode at the boundary, then refine into domain types. Preserve admitted identities, outcome variants, qualifications, and finite failure codes through every projection. A known failure must never become a generic `UNKNOWN`, `UNCLASSIFIED`, missing field, or success-shaped result.
- Encode required discriminators and fixed fields explicitly, including default-valued fields. Treat absent, null, empty, and default values as distinct wherever the external contract distinguishes them.
- Keep `JsonElement` only for a contract-defined dynamic or opaque field. Document that boundary and validate the surrounding DTO. Deliberately malformed or incompatible JSON is allowed in negative tests that specifically prove its rejection.
- Verify actual encoded output against an independent expected shape or authoritative schema. Cover each closed outcome variant, required defaults/discriminators, and rejection of unknown values. A round trip through the same serializer alone is not contract proof.
- When changing an existing manual JSON boundary, migrate the affected shape and its callers in the same change. Do not extend manual construction or erase a typed failure to make a test pass.
- Declare a JSON file that Go and the JVM share once, as a Kotlin serializer. Add it to [GoContracts.kt](../kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/wire/GoContracts.kt) under the process that writes it, then run `mise run generated --write go-contracts`. Go uses only the generated types in [`internal/wire`](../control-go/internal/wire/), and Kotlin declares no partial copy.
  A document that the JVM writes has no optional field. A document that Go writes has a generated constructor, so a new required field stops the Go build.
  Give a quantity a value class that names its unit, so a changed unit changes the Go type.
- Run `mise run json`; the Gradle `check` and `productBuildGate` require it. Its [syntax guard and exact baseline](../config/json-contracts/README.md) reject new, changed, duplicated, and stale manual JSON expressions. Do not expand legacy allowances to pass a check. This guard supplements the encoded-shape and schema tests above; it does not replace them.
