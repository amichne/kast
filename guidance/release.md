---
type: Engineering Guide
title: "Release Kast"
description: "Read before you publish a preview, promote a stable version or release the bootstrap."
resource: "repo://guidance/release.md"
tags: [kast, guidance, release]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: .github/scripts/release/publish_developer.py
  - path: .github/workflows/bootstrap-release.yml
  - path: .github/workflows/composed-linux.yml
  - path: .github/workflows/developer-release.yml
  - path: .github/workflows/homebrew.yml
  - path: .github/workflows/release.yml
  - path: config/ci/acceptance-baseline.json
  - path: config/ci/tasks/release.toml
  - path: kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/effects/DeclaredEffectSetSchemas.kt
  - path: kotlin/protocol/registry/src/main/kotlin/io/github/amichne/kast/protocol/registry/PublicToolIdentity.kt
---

# Release Kast

A stable version is a public name for the exact bytes of a published preview. Promotion builds nothing.

## Publish a preview

A successful product run of `main` publishes `developer-v0.0.<CI run number>` automatically. A documentation run publishes no product.

If `main` has no qualified candidate, run `gh workflow run ci.yml --ref main -f rollout=none -f rollout_case=all`. A manual CI run publishes nothing, so publish it, or retry a publication, with its exact identity:

```shell
gh workflow run developer-release.yml --ref main -f run_id=<run> -f run_attempt=<attempt> -f source_revision=<commit>
```

- When a later merge changed a workflow file, GitHub refuses the older build. Publish the next build of `main`.
- On `MAIN_HISTORY_UNPROVEN` after a rewrite of `main`, add `-f reset_catalog=true` for the newest successful product run.

## Pass the stable gates

Do the gates in order. Use one candidate for all of them: its tag `developer-v0.0.N` and the SHA-256 of its `build-record.json`. A product change makes a new candidate and starts the gates again. A documentation commit does not.

1. **Contract.** Kast 1.x keeps `PUBLIC_TOOL_CONTRACT_VERSION` at 24 and the declared-effect `format` at 2. Read the constant at the candidate revision. The installed candidate must report the same `public_contract_version` in `kast describe --json`.
2. **Accuracy.** Install the candidate in isolation. Run `compiler_oracle.py`, `closure_fixture.py`, `closure_oracle.py` and `edit_oracle.py` from `experiments/answer-truth` on those bytes. Every closure case must match, and no complete list may be wrong. Each verified edit must compile and move no existing call. Update the published figures from this run.
3. **Upgrade.** Run `gh workflow run homebrew.yml --ref main -f candidate=<40-hex build revision>` for the Mac. Run `mise run homebrew:upgrade-check --candidate <40-hex build revision>` on Linux x86-64. Main CI installs local files, so only this gate proves the public installer and `kast upgrade`.
4. **Notes.** Commit the release notes to `main`, at the path that `release:stable` in [release.toml](../config/ci/tasks/release.toml) reads. List each change since the previous stable version, the candidate build and the result of gate 2.
5. **Promotion.** Check that the new version is larger than the current stable version. The workflow does not check it. Then tag the build revision and dispatch from `main`:

   ```shell
   git push origin <40-hex build revision>:refs/tags/vX.Y.Z
   gh workflow run release.yml --ref main -f source_tag=developer-v0.0.N -f record_sha256=<digest> -f public_version=X.Y.Z
   ```

   If the upload fails, dispatch again with the same inputs. The run continues from the draft.
6. **Afterwards.** Check that `install.sh` without a selector installs `X.Y.Z` on Linux and that the marketplace job published `vX.Y.Z`. Update the formula in `amichne/homebrew-tap`. Move [acceptance-baseline.json](../config/ci/acceptance-baseline.json) to the new release.

## Release the bootstrap

The bootstrap is the Go command that `install.sh` and the Homebrew formula deliver. Release it when `control-go/` changed after the last one, or when the build record gets a new version.

1. Run `gh workflow run bootstrap-release.yml --ref main -f formula_version=X.Y.Z`. Use the stable version that the formula ships with, or `X.Y.Z-rc.N` before that release.
2. Run `mise run bootstrap:build --output build/bootstrap`, and compare the digest with the published one.
3. Pin the Linux digest in [bootstrap_release.py](../packaging/internal/bootstrap/bootstrap_release.py), run `mise run bootstrap-generate`, and open a pull request.
4. Open a pull request in `amichne/homebrew-tap` with the workflow artifact `kast-homebrew-formula` as `Formula/kast.rb`.

## Keep the `main` URLs compatible

Two public URLs name `main` for all of 1.x. A build cannot know its public version, because promotion does not build again.

- **`install.sh`**: the script on `main` must install each published 1.x version with `--version`.
- **Declared-effect schemas**: `PUBLISHED_BASE` gives the `$id`. The schemas on `main` must accept every `format` that a 1.x release accepts. A refusal of format 2 needs 2.0 and a new `$id`.

## Qualify the composed runtime

[composed-linux.yml](../.github/workflows/composed-linux.yml) builds and qualifies the archives for Linux x86-64 and macOS ARM64. Main CI calls it once for each target. A manual run publishes nothing.

- To qualify Linux only, run `gh workflow run composed-linux.yml --ref <branch> -f version=0.0.0 -f linux_only=true`.
- Match the source revision and archive digest in the `kast-composed-*` and `kast-composed-evidence-*` artifacts.
- A `COMPONENT_ASSEMBLY` receipt proves the assembly. Take product claims from the installed acceptance jobs.
