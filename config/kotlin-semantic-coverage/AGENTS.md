---
type: Engineering Guide
title: "Kotlin semantic coverage"
description: "Read before changing a case, a reviewed carrier, the compiler pin or its upstream evidence."
resource: "repo://config/kotlin-semantic-coverage"
tags: [kast, navigation]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: config/kotlin-semantic-coverage/cases.tsv
  - path: config/kotlin-semantic-coverage/classifications.tsv
  - path: config/kotlin-semantic-coverage/pin.toml
  - path: config/kotlin-semantic-coverage/reviewed-fixture-carriers.tsv
  - path: config/kotlin-semantic-coverage/tooling/inventory.py
  - path: config/kotlin-semantic-coverage/tooling/refresh.py
  - path: config/ci/semantic-fixture-tasks.txt
---

# Kotlin semantic coverage

## Scope

`pin.toml` records the compiler identities of the IntelliJ platform. `cases.tsv` lists the required native cases. The default build skips the [listed execution and inventory gates](../ci/semantic-fixture-tasks.txt).

- Keep each file in `upstream/` and `evidence/` byte-for-byte intact. Only the pin refresh writes `upstream/`. Keep its notices and `upstream/LICENSE.txt`.
- Never write a pass by hand. Only the execution gate, with JUnit reports of the run under review, proves a case.
- Keep an element unsupported in `classifications.tsv` until a passing case proves its declared relation.

## A changed source

`mise run module` runs the input checks for each owner.

1. For `CARRIER_CHANGED` or `SOURCE_CHANGED`, review the source and its expected behavior first. A hash covers the whole file, and one shared fixture can affect several cases.
2. For a file in `reviewed-fixture-carriers.tsv`, run `mise run semantic-carrier-review PATH`. It updates the carrier and the matching rows of `cases.tsv`.
3. For another source, record its reviewed SHA-256 as `input_sha256` in each matching case.
4. For a rename, review the case identity and its oracle. `verifySemanticDeclarations` compares the compiled test methods with `cases.tsv`.

## Refresh the pin

Refresh the pin after the IntelliJ platform changes. Until then, the inventory gate reports `COMPILER_PIN_DRIFT`.

1. Extract the IDE: `mise run gradle :relation:intellij:extractNativeTestIdea`.
2. Read `idea-kotlin-compiler` in `gradle/libs.versions.toml`. Download these files of that `kotlin-compiler-fir-for-ide` version into one directory: `.jar`, `-sources.jar`, `.pom`, `.spdx.json`, `.jar.sha1` and `-sources.jar.sha1`. They are at `https://packages.jetbrains.team/maven/p/ij/intellij-dependencies/`.
3. Clone the matching build tag of the JetBrains Kotlin repository, or the next tag if none matches: `git clone --depth 1 --filter=blob:none --no-checkout --branch TAG https://github.com/JetBrains/kotlin "$KOTLIN"`.
4. Run the refresh. It audits a copy first, and a rejected refresh changes no file:

   ```sh
   mise run semantic-pin-refresh --kotlin-checkout "$KOTLIN" --revision TAG \
     --idea-home kotlin/adapters/intellij/relation/build/native-test/idea --fir-release "$FIR_RELEASE"
   ```

5. Update the counts and versions in the tooling tests, and run the inventory gate against current reports.

## Check the tooling

In `tooling/`, run `uv run --locked` with `ruff format --check .`, `ruff check .`, `pyright` and `pytest`. Then run `uv run --locked --script inventory.py --self-test`.
