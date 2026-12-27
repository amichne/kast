# Build verification inputs

Each child directory holds checked-in inputs that build and CI checks read: baselines, inventories, rules, and policies.

## Kotlin quality baselines

Module `check` runs Spotless, one type-resolved `Detekt` analysis for each compilation, and Kotlin file-length
checks. The `detekt` task reads no source. It requires `detektMain`, `detektTest` and the task of each other
compilation, because `Detekt` resolves types only there. Without types it skips each type-aware rule and still passes,
so do not replace these tasks with one aggregate analysis.
`DetektBaselineTest` plants a violation of a type-aware rule and requires `detekt`, which `check` runs, to fail.
It also plants each form that the compiler must reject: unreachable code, an ignored result, an unused variable and an
unchecked cast. The compiler has no baseline, so no module contains one of these forms.
Formatting has no baseline.

`enforceKotlinRules` in `build-logic/kotlin-rules` declares the compiler and `Detekt` rules once. The modules get them
from `kast.kotlin-quality`, and the projects of `build-logic` from `kast.build-logic-rules`. There, each compiler
warning is also an error. `build-logic` has no Spotless and no file-length check.

`detekt/baselines/<module>/baseline-<compilation>.xml` records finding identities. New finding identities fail the
gate. `Detekt` does not measure growth inside an already recorded finding, and it ignores an entry that no finding
matches. That entry would let the same violation return, so `verifyDetektBaseline<Compilation>` rejects it. `detekt`
requires this task for each compilation that has a baseline. The task also rejects a `ManuallySuppressedIssues` entry,
because `Detekt` never examines that list again.

### Existing findings never excuse a rule

Do not disable, weaken, narrow or skip a rule because existing code breaks it. Do not add a suppression for that
reason. When you turn a rule on:

1. Repair each finding that has a mechanical repair, if the change stays reviewable.
2. Record the other findings in the baseline, in the change that turns the rule on. The rule then applies to all new
   code. This is the only time that a baseline can grow. `detektBaseline<Compilation>` writes the current findings to
   `build/detekt-findings/` in the module, and never over the recorded file.
3. Repair the recorded findings in their own changes, as described below.

A rule that reports correct code is a different case. Correct the rule or its configuration, and state the reason.

### Remove recorded findings

Keep this work apart from feature changes.

1. Count the entries with `git grep -hoE '<ID>[A-Za-z]+' -- config/detekt/baselines | sort | uniq -c`.
   Choose one rule and one module.
2. Write the repair as a template: the code that it matches, the facts that the compiler must confirm, and the
   replacement. Apply it to each match. Repair a finding by hand only when no template fits.
3. Run `mise run module <module>`. It names each entry that you must delete from the baseline.

The recorded findings are accepted debt, not a release blocker.

- Owner: the repository maintainer. The baseline path names the module that holds each finding.
- Target: no new entry, and no entry left for code that a change rewrites or deletes.
  A change that touches a recorded finding resolves it or keeps it unchanged, so each count can only fall.

`kotlin/file-length-baseline.tsv` records repository-relative Kotlin paths and
their existing line counts, separated by one tab. Blank lines and `#` comments
are allowed. Paths must be normalized and unique; limits must be canonical
positive integers. Invalid entries fail the gate.

Production files retain a default limit of 400 lines and test files 600 lines.
Each recorded oversized file has its current size as a fixed ceiling: growth
fails, and unlisted files receive only the default limit. Lower a recorded
ceiling when reducing a file; remove its entry once it fits the default. Root
`check` and `productBuildGate` run `verifyFileLengthBaseline`, which rejects an
entry that permits more lines than its file has. No check rewrites the
baseline. Do not regenerate or raise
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
It also rejects an explicit discard, a cast that can fail, and a suppression that hides more than one named rule.
`closed-flow/baseline.tsv` permits the exact count of each form in each file, so a count can only fall.
See the [closed-flow policy](closed-flow/README.md).

## Build rules

`mise run ci:gate-ratchet` proves that no change makes a check weaker. See the [build rules](build-rules/README.md).
A finding baseline cannot prove this: when a check stops, its count falls.
`mise run ci:rule-evals` proves that the build rejects a change that breaks one of the 12 build-time rules.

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

## Ambient effects

`verifyKastArchitecture` rejects a clock, a random value, the process environment and the default filesystem in each
module, unless `kotlin/ambient-effects.tsv` has a row for that exact call. The kernel and `:evidence:read` can never have
a row, and a row without its call fails the check. Pass the value or its source as a parameter instead of adding a row.
The kernel, contract, SPI and service roles also cannot read a file, walk a directory or use the network.

## Configuration ingress

Root `verifyConfigurationIngress` reads `configuration-ingress.json`.
The policy lists the exact source files permitted to read raw configuration input.
`packaging/internal/configuration/configuration_ingress.py` rejects undeclared reads outside those owners.
Add an owner only with explicit owner review.

## Cloud session

[`cloud-session/`](cloud-session/README.md) holds the setup command for a Claude cloud session.
[`cloud-seed/`](cloud-seed/README.md) holds the Gradle home and index that the setup restores.

## Development image

`dev-image/` holds the Dockerfile, the `kast-dev-*` commands, and the Gradle user properties and
init script of the offline development image. See
[Build offline in the development image](../docs/development.md#build-offline-in-the-development-image).
