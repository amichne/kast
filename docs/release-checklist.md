# Kast 1.0.0 release checklist

Use this checklist before you promote a preview build to the public version `1.0.0`.
Do each gate in sequence. A later gate depends on the gates above it.
Record the evidence of each gate in issue [#1793](https://github.com/amichne/kast/issues/1793) or in the release notes.

## How a public version is cut

A public version is a name for preview bytes that CI already built and qualified. Promotion does not build again.

1. Each successful main CI run can publish a preview build `0.0.N`. `N` is the CI run number.
   The build gets the immutable pre-release `developer-v0.0.N` and its `build-record.json`.
   The catalog on the `developer-latest` branch points the preview channel at it.
2. A maintainer pushes the tag `v<public_version>` on the build revision of the preview. The tag selects the tested source.
   The token of a workflow cannot create this tag when the workflow files on `main` differ from the ones in the build.
   With the tag in place, `main` can change between the preview and the promotion.
3. A maintainer dispatches [`release.yml`](../.github/workflows/release.yml) from `main` with three inputs:
   `source_tag` (`developer-v0.0.N`), `record_sha256` (the SHA-256 of that `build-record.json`) and
   `public_version` (for example `1.0.0`).
4. The job runs `mise run release:stable`. That task runs
   `publish_developer.py stable` in [`.github/scripts/release`](../.github/scripts/release/publish_developer.py).
   - It reads the release notes from `docs/releases/<public_version>.md` on `main`, before any download.
     An absent, empty, unreadable or too large file stops the promotion.
   - It downloads the preview release and admits it against the record digest. The preview must be published.
     Each archive must match its recorded size and SHA-256. The job starts an incomplete download again, three times at most.
   - `prepare_stable` writes `release-mapping.json` (`publicVersion` and `buildRecordSha256`). It opens no archive for writing.
   - It needs the tag `v<public_version>` on the build revision, and stops with `RELEASE_TAG_ABSENT` without it.
   - It creates the release for that tag with the same archives and the mapping.
     The release body is the notes, then one line of byte provenance. The release becomes the latest release.
   - It sends an interrupted upload again, three times at most. If the upload still fails, the release stays a draft.
     Dispatch the workflow again with the same inputs to continue from that draft.
5. The `marketplace` job publishes the agent marketplace for the same public version.

A new dispatch for a version that has no `docs/releases/<public_version>.md` on `main` fails with `RELEASE_NOTES_ABSENT`.
This includes a retry of a version that was promoted before the gate, such as `0.55.2`.
To publish the marketplace again, dispatch [`publish-marketplace.yml`](../.github/workflows/publish-marketplace.yml) by itself.

The stable channel reads `releases/latest/download/release-mapping.json`. So the public version and the
build number are different values: stable `0.55.2` is build `0.0.5106`. The installed product keeps its build number.
`release.yml` does not check that the new version is larger than the current stable version. Check it yourself.

## Gates

### 1. Frozen contract

All contract changes for 1.0.0 are on `main` in one preview build:
[#1778](https://github.com/amichne/kast/issues/1778), [#1784](https://github.com/amichne/kast/issues/1784),
[#1785](https://github.com/amichne/kast/issues/1785), [#1786](https://github.com/amichne/kast/issues/1786),
[#1787](https://github.com/amichne/kast/issues/1787) and [#1788](https://github.com/amichne/kast/issues/1788).

- [ ] Record the value of the constant `PUBLIC_TOOL_CONTRACT_VERSION` in
      [`PublicToolIdentity.kt`](../kotlin/protocol/registry/src/main/kotlin/io/github/amichne/kast/protocol/registry/PublicToolIdentity.kt)
      at the candidate revision. Read it with `git show <revision>:kotlin/protocol/registry/src/main/kotlin/io/github/amichne/kast/protocol/registry/PublicToolIdentity.kt`.
      1.x freezes the recorded value.
- [ ] The installed candidate reports the same value as `public_contract_version` in `kast describe --json`.
- [ ] The declared-effect manifest and set schemas require `format: 2`, from [#1788](https://github.com/amichne/kast/issues/1788). 1.x freezes format 2.
- [ ] Select the candidate: one preview tag `developer-v0.0.N` and the SHA-256 of its `build-record.json`.
      Every later gate uses these exact bytes. A new commit that changes the product makes a new candidate and starts the gates again.
      A commit that changes only documentation, such as the claims of gate 2 or the notes of gate 4, keeps the candidate.

### 2. Compiler oracle on the candidate

Depends on gate 1. See [#1790](https://github.com/amichne/kast/issues/1790).

- [ ] Install the candidate in isolation. Run `compiler_oracle.py ask` and `report` from
      [`experiments/answer-truth`](../experiments/answer-truth/compiler-oracle.md) on those bytes.
- [ ] Run [`closure_fixture.py`](../experiments/answer-truth/README.md#closure-cases) on those bytes. Every case matches.
- [ ] Run [`closure_oracle.py` and `edit_oracle.py`](../experiments/answer-truth/closure-oracle.md) on those bytes. No
      complete list is wrong. Each verified edit compiles and moves no existing call.
- [ ] Record the build, the workspace, the case digest and the result next to the build.
- [ ] The figures in `README.md`, `docs/public/index.mdx`, `docs/public/find-uses.mdx` and `docs/public/answers.mdx` are the
      ones of this run. The release notes name the build.

### 3. Installed upgrade from stable 0.55.2

Depends on gate 1. The CI upgrade part starts from the baseline in
[`config/ci/acceptance-baseline.json`](../config/ci/acceptance-baseline.json), which is stable `0.55.2`
(`5640beb`, build `0.0.5106`). But CI installs it with the candidate's command, not with the script and the command of
`0.55.2`. So CI does not prove this gate. Do it by hand.

For the Mac, dispatch the **Homebrew installation** workflow with the candidate revision:

```shell
gh workflow run homebrew.yml --ref main -f candidate=<40-hex candidate build revision>
```

It does the Mac steps below in two disposable homes. On Linux, do the same steps with
`mise run homebrew:upgrade-check --candidate <revision> --route installed`.

On a clean macOS ARM64 host and a clean Linux x86-64 host:

- [ ] Install `0.55.2` as its users did, with the script of that release:
      `https://raw.githubusercontent.com/amichne/kast/v0.55.2/install.sh`. Run one query in a fixture workspace.
- [ ] Upgrade with the installed command: `kast upgrade --commit <40-hex candidate build revision>`.
      If `0.55.2` refuses that selector, run `kast install --commit <revision>` from Homebrew on the Mac, or `install.sh --commit <revision>` on Linux, and record that the in-product upgrade was not proved.
      The stable channel cannot select the candidate before promotion.
- [ ] The upgrade keeps the user configuration that 1.0.0 still reads. A removed setting gets the migration note from
      [#1795](https://github.com/amichne/kast/issues/1795).
- [ ] `kast describe --json`, one query and `kast agent install` pass on the upgraded product.
- [ ] On the Mac, `brew install amichne/tap/kast`, then `"$(brew --prefix)/bin/kast" upgrade --commit <revision>`.
      The saved settings stay, `~/.local/bin/kast` is gone, and one query passes with the Homebrew `kast`.
- [ ] Record each host, its result and the candidate build.

### 4. Release notes

Depends on gates 1 to 3. See [#1795](https://github.com/amichne/kast/issues/1795).

- [ ] Commit `docs/releases/1.0.0.md` to `main` before the dispatch. `release:stable` refuses the promotion without it.
- [ ] The notes state what 1.x freezes, list each rename and removal since `0.55.2`, and link the migration notes.
- [ ] The notes name the candidate build and the oracle result from gate 2.

### 5. Promotion

Depends on gates 1 to 4.

- [ ] Push the tag: `git push origin <40-hex candidate build revision>:refs/tags/v1.0.0`.
- [ ] Dispatch `release.yml` from `main` with the candidate `source_tag`, `record_sha256` and `public_version` `1.0.0`.
- [ ] On Linux, `install.sh` with no selector installs `1.0.0`. `install.sh --version 1.0.0` installs the same build record.
- [ ] If `control-go/` changed after the last bootstrap release, publish a new one and pin it. See [Bootstrap release](development.md#bootstrap-release).
- [ ] The formula in `amichne/homebrew-tap` has the version `1.0.0`. On a Mac, `brew install amichne/tap/kast`, then `kast install`, installs `1.0.0`.
- [ ] The marketplace job published `v1.0.0`.

## Edges that stay on `main`

These two URLs name `main`, not a version. The decision is to keep them on `main` for 1.x.

### Installer URL

`https://raw.githubusercontent.com/amichne/kast/main/install.sh` appears in `README.md`, the public docs and the
compiled Go command for Linux (`control-go/internal/reset/command_other.go`). On a Mac, the formula takes its place.

- The script holds no product identity. It supports Linux only and names Homebrew on a Mac. It pins the bootstrap executable by URL and SHA-256.
  It selects the product with `--channel stable` (the default), `--channel preview`, `--version X.Y.Z` or `--commit SHA`.
  The installed command does each later lifecycle step.
- Promotion does not build again, so a build cannot know its public version. A version in the compiled URL is not possible.
- A reader who wants a fixed script can use the tag of the release, for example
  `https://raw.githubusercontent.com/amichne/kast/v1.0.0/install.sh`, because the stable release tags its build revision.

Obligation for 1.x: the `install.sh` on `main` must install each published 1.x version with `--version`. So must `kast install --version` from the formula.
The [packaging guide](../packaging/AGENTS.md) repeats this obligation.

### Declared-effect schema `$id`

`DeclaredEffectSetSchemas.PUBLISHED_BASE` generates the `$id` of both schemas in `docs/public/schemas`.

- The version of the document format is the `format` field, not the URL. A document's `$schema` value is free text, and Kast does not resolve it.
- The schemas are generated in the source tree before the build. A public version is not known at that time.

Obligation for 1.x: the schemas on `main` must accept every `format` that a 1.x release accepts.
A change that refuses format 2 is a breaking change. It needs 2.0 and a new `$id`.
The other direction is not guaranteed. `main` can run ahead of an installed 1.x, so a document that is valid
against the schema on `main` can be refused by an earlier 1.0.x. Check a document with the installed `kast`.
The KDoc of `DeclaredEffectSetSchemas.PUBLISHED_BASE` repeats this obligation.
