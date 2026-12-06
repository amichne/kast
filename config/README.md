# Build verification inputs

Each child directory holds checked-in inputs that build and CI checks read: baselines, inventories, rules, and policies.

## Kotlin quality baselines

Module `check` runs Spotless, one aggregate `Detekt` analysis, and Kotlin file-length
checks. `Detekt` 2.0.0-alpha.6 resolves types across every Kotlin source set in that
aggregate task, so the source-set-specific tasks remain available for focused
diagnosis and baseline maintenance but are not duplicate `check` dependencies.
Existing structural findings are recorded so the gates can reject new debt
immediately. Formatting has no baseline.

`detekt/baselines/<module>/baseline.xml` records finding identities for the
aggregate `detekt` task used by `check`. The `baseline-main.xml` and
`baseline-test.xml` siblings record source-set findings and take precedence when
their corresponding focused tasks are invoked explicitly. New finding identities
fail the gate; `Detekt` does not measure growth inside an already recorded finding.
Remove entries as their findings are resolved. Generating baselines with
`detektBaseline`, `detektBaselineMain`, or `detektBaselineTest` is an explicit
debt-policy change, never a routine formatting or CI step.

`kotlin/file-length-baseline.tsv` records repository-relative Kotlin paths and
their existing line counts, separated by one tab. Blank lines and `#` comments
are allowed. Paths must be normalized and unique; limits must be canonical
positive integers. Invalid entries fail the gate.

Production files retain a default limit of 400 lines and test files 600 lines.
Each recorded oversized file has its current size as a fixed ceiling: growth
fails, and unlisted files receive only the default limit. Lower a recorded
ceiling when reducing a file; remove its entry once it fits the default. The
check does not rewrite baselines automatically. Do not regenerate or raise
ceilings to accommodate new violations.

## JSON contracts

Root `check` and `productBuildGate` run the single `verifyJsonContracts` task.
It parses Kotlin syntax in an isolated process and rejects new or changed manual
JSON expressions, extra copies, and stale allowances. See
[JSON contract policy](json-contracts/README.md) for exact fingerprint rules,
justified fixture exceptions, the typed report, and coverage limits. It never
rewrites `config/json-contracts/baseline.json`.

## Configuration ingress

Root `verifyConfigurationIngress` reads `configuration-ingress.json`.
The policy lists the exact source files permitted to read raw configuration input.
`packaging/internal/configuration/configuration_ingress.py` rejects undeclared reads outside those owners.
Add an owner only with explicit owner review.

## Development image

`dev-image/` holds the Dockerfile, the `kast-dev-build` command, and the Gradle user properties and
init script of the offline development image. See
[Build offline in the development image](../docs/development.md#build-offline-in-the-development-image).
