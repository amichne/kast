---
type: Engineering Guide
title: "Workspace baseline workflow"
description: "Read before changing the reusable workflow that builds and publishes the baseline of a caller's repository."
resource: "repo://config/workspace-baseline"
tags: [kast, navigation]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: .github/workflows/workspace-baseline.yml
  - path: .github/workflows/workspace-baseline-check.yml
  - path: config/ci/tasks/release.toml
  - path: config/workspace-baseline/consumer
  - path: config/workspace-baseline/container.sh
  - path: config/workspace-baseline/mac.sh
  - path: config/workspace-baseline/plant
  - path: config/workspace-baseline/publication.py
  - path: config/workspace-baseline/regctl.sh
  - path: config/workspace-baseline/submodules
---

# Workspace baseline workflow

## Scope

The [workflow](../../.github/workflows/workspace-baseline.yml) runs in the repository of a caller, and it runs the caller's build. `kast baseline` and `kast workspace prepare` own the content and the compatibility of a baseline. This directory owns the clean machine, the permission to publish, promotion and retention.

## Trust boundary

Only `produce` and `verify` run the caller's build. Neither can write, and `verify` has no network. `push` and `prune` can write packages. `promote` can also write attestations.

- Never give a job that runs the caller's build a permission to write.
- Check out this repository at `job.workflow_sha` in each job. An empty value must stop the job, because it would select the caller's code.
- Publish only for a push, a schedule, a manual run or a completed workflow on the default branch. Each other event only produces and verifies.
- Never read the Actions cache of the caller. Another workflow could plant a program in it.
- Give the token only to a step that calls GitHub or the registry.
- Keep `persist-credentials: false` in each checkout. `submodules-token` can read other repositories of the caller, so the build must not find it in a Git configuration.
- `submodules` is off by default. A caller whose build works without a private submodule would otherwise fail at the checkout.
- Stop a public repository that does not set `public: true`. Release 1.1.0 has no such input and refuses it, so add it only with a later workflow revision.
- Stop `push` when more people can read the package than the repository. Check this before the push and after it, because the first push creates the package. It compares only the repository of the caller, so the documentation warns about a more private submodule.
- End the machine of the build before you check its layout. Accept only the regular files of an OCI layout with the content that their names promise. A link could otherwise upload a file of the runner.
- Join exactly one layout for each home of the caller, because `verify` covers only these.
- [Plant](plant) the random secret in each place where a developer or a tool keeps one. With `gradleModel`, plant none in the Gradle properties or the init scripts, because a consumer uses the model only when its own are the same. Fail when a layer holds the secret. The scan also reads JARs, compressed task outputs, link targets and Base64 text. It reads only the raw bytes of a compressed IntelliJ record, a downloaded module, a Gradle distribution, an XZ or BZIP2 file, a JAR that starts with a shell script, and an archive below the sixth level. It does not join the lines of Base64 text. `unread` counts the archives and entries that it could not open.
- Attest only after the verification. For a public repository, `promote` checks the attestation before it moves a tag.
- Pass one digest between the jobs. `COMMIT-DIGEST` tags never move, and `latest` never goes back to an older commit.
- `prune` deletes nothing when the registry does not show a listed version. It never deletes a version that is not a baseline of this repository.

## Gradle model

`"gradleModel": true` in `kast-baseline.json` also packs the Gradle model, so a machine with the same files runs no import. Before you set it, check who can read the registry.

- The model holds repository addresses, absolute paths, compiler arguments, and the names of projects and tasks. It also holds a checksum of `gradle.properties` in the Gradle home, so a short secret in that file can be guessed.
- `produce` refuses an address with a user name, a password or a query. It cannot see a secret in another place, such as a token in a path.
- A baseline holds no generated source, so a build that generates source needs `generate` in the policy file.
- `verify` starts Kast in a new worktree of the same commit and stops with `MODEL_NOT_USED` when that worktree runs the import. The usual cause is a file that the build of the producer writes and a new clone does not have. The message names up to ten of them.
- The comparison of a checkout ignores build output, `.gradle`, `.idea`, `.kotlin`, `__pycache__`, the content of `node_modules`, and each file outside the checkout.
- Update Kast on every machine first. An older Kast refuses a policy file with this field.

## Gradle build cache

`"gradleBuildCache": true` in `kast-baseline.json` also packs `caches/build-cache-1` of the Gradle home, so a new machine copies the outputs of tasks instead of running them. It helps a build that compiles its own build logic, or that runs a `generate` task after such a compilation.

- It has an effect only when the build sets `org.gradle.caching=true`. Otherwise Gradle writes no entry, and the baseline has no such component.
- Gradle uses most entries only with the same Java release. The producer has no `JAVA_HOME`, so it uses the Java of Kast. A machine whose `JAVA_HOME` names another release gets few entries: 3 of 27 tasks in place of 10 for Kast in a Claude session with Java 21.
- An entry holds what a task wrote, such as the compiled classes of the repository. Before you set it, check who can read the registry.
- The scan for the planted secret also reads the compressed entries.
- Gradle deletes an entry that no build used for seven days. Gradle then runs the task again.
- Update Kast on every machine first. An older Kast refuses a policy file with this field, and it refuses manifest version 4, which only a baseline with this component has.

## Mac

A home below `/Users/Shared` selects a hosted Mac, which has no container. Keep each replacement in [mac.sh](mac.sh):

- The home must not exist before the job. The Java releases of the runner image move away.
- Each command starts without the environment of the runner, which holds tokens.
- `produce` ends each newer process of the account before it checks the layout. This does not stop a build that attacks the runner on purpose, so `produce` has no permission to write.
- `verify` blocks the network of the full machine with `pf`. launchd starts the Kast Host, so a sandbox around a command would not reach it.
- The runner and the agent of the hosted machine keep their network, and the filter follows their addresses. GitHub loses the machine without them, and then the job ends with no log. Name lookups and the address of the machine also stay open.
- One request must pass before the block. One must fail directly after it, and one at the end of the check, because the filter changes during the check.

## Check a change

```bash
export BASELINE_SOURCE=/path/to/repository KAST_BUILD=1.2.3
BASELINE_OUTPUT=/tmp/baseline mise run baseline:produce
BASELINE_LAYOUT=/tmp/baseline/layout mise run baseline:verify
```

`KAST_PRODUCT` installs an unpublished product directory in place of `KAST_BUILD`. On a Mac, also set `BASELINE_HOME` to a new directory below `/Users/Shared`, and use only a Mac that you can discard. The tasks use `sudo`, block its network and end your other new programs.
The [pull request check](../../.github/workflows/workspace-baseline-check.yml) covers `produce` and `verify` on Linux with [a small build](../../fixtures/workspace-baseline/kast-baseline.json), and with a second one that [has a submodule in a submodule](submodules). For the second one, `baseline:image` also restores the baseline in an image, and a container of that image answers and builds without a network. It does not prove `push`, `promote`, `prune`, the Mac, the `submodules` input of the workflow or its token.
