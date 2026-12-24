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

The baselines are accepted debt, not a release blocker.

- Owner: the repository maintainer. The baseline path names the module that holds each finding.
- Target: no new entry, and no entry left for code that a change rewrites or deletes.
  A change that touches a recorded finding resolves it or keeps it unchanged, so each count can only fall.
- Start with the largest: `coordinator`, then `workspace/intellij-read`, `cli` and `query/protocol`.

To count the entries, run `git grep -c '<ID>' -- config/detekt/baselines`.
Only the aggregate `baseline.xml` files bind `check`. The source-set files repeat nearly all their entries, so do not add the two together.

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

## Closed flow

Root `check` and `productBuildGate` run the single `verifyClosedFlow` task.
It rejects a jump out of a lambda or an expression, and a fallback that loses its reason.
`closed-flow/baseline.tsv` permits the exact count of each form in each file, so a count can only fall.
See the [closed-flow policy](closed-flow/README.md).

## Source reads

`verifyKastArchitecture` reads `kotlin/source-reads.tsv`. The file lists each operation of each interface in a read
contract module, with how the operation shows that its evidence sources were imported.

- `PROOF_PARAMETER`: the operation takes an `ImportedSourceRoots` proof. The check reads the descriptor.
- `COVERAGE_CHECK` and `PROOF_IN_RESULT`: each constructor of the named result classes takes the proof.
- `COVERED_BY`: the operation reads only through the named interfaces, and each has a row that carries the proof.
- `NAMED_SOURCE` and `NO_SOURCE`: a reviewed statement that the operation lists no source that its request does not
  name, and proves no absence. A reviewer confirms each such row. A compiler check of one file proves an absence of
  errors, which a declaration in any source root can decide, so it carries the proof.

A new operation without a row fails the check, and so does a row without an operation. Only the coverage check of the
IntelliJ symbol adapter can create the proof: a call from other code fails the check. Do not add a row to pass the
check before you decide which sources the completeness of the operation rests on.

## Configuration ingress

Root `verifyConfigurationIngress` reads `configuration-ingress.json`.
The policy lists the exact source files permitted to read raw configuration input.
`packaging/internal/configuration/configuration_ingress.py` rejects undeclared reads outside those owners.
Add an owner only with explicit owner review.

## Development image

`dev-image/` holds the Dockerfile, the `kast-dev-*` commands, and the Gradle user properties and
init script of the offline development image. See
[Build offline in the development image](../docs/development.md#build-offline-in-the-development-image).
