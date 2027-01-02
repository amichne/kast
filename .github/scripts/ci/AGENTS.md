---
type: Engineering Guide
title: "Run, land and diagnose CI"
description: "Read before you ship a commit, open a pull request, change a CI script or diagnose a failed run."
resource: "repo://.github/scripts/ci"
tags: [kast, ci]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: .github/scripts/ci/generated.py
  - path: .github/scripts/ci/host_model.py
  - path: .github/scripts/ci/ship.py
  - path: .github/scripts/ci/source_validation.py
  - path: .github/scripts/ci/validation_scope.py
  - path: .github/workflows/ci.yml
  - path: config/ci/semantic-fixture-tasks.txt
  - path: config/ci/tasks/ci.toml
  - path: config/ci/tasks/dev.toml
---

# Run, land and diagnose CI

GitHub Actions owns job selection, artifact transfer and result reporting. Every workflow step runs one `mise` task, so you can run the same command locally.

## Run a check

Run `mise tasks` to list the tasks and `mise tasks info <task>` to read one. A prefix such as `[clean commit]` or `[container]` states what the task needs.

| Command | Use |
| --- | --- |
| `mise run fast` | Cheap checks before Gradle, on an uncommitted tree |
| `mise run module :distribution:cli` | Quality guards and unit tests of the named modules |
| `mise run affected` | Source obligations of this branch against `origin/main` |
| `mise run ci:pr` | The pull request checks that need no container, macOS or CI artifacts, except `ci:gate-ratchet`, `ci:rule-evals` and `ci:frontend-vulnerabilities` |
| `mise run ci:pr-full` | `ci:pr`, the portable container suites and the macOS reset adapters |
| `mise run types` | Strict Pyright for the CI scripts |
| `mise run workflow-lint` | Workflow syntax |

- Commit before you run `affected`, `ci:source` or `product`. They admit only a clean tree.
- When a shallow clone stops with `MISSING_COMMITS`, run `git fetch --unshallow origin`.

## Ship committed work to main

The ruleset on `main` refuses a commit without a green `Pull request checks`. No direct push can land.

1. Commit the tracked changes on a branch other than `main`.
2. Start a container runtime. The portable suites need one when the scope selects them.
3. Run `mise run ship`. The command rebases onto `origin/main` in its own worktree and runs the selected checks there.
   It then pushes the branch, opens or reuses its pull request, waits for `Pull request checks` and merges by rebase.
4. Watch the CI run on `main`. That run qualifies the product. It is also the first check of the integrated tree when `main` moved.

- `ship` does not run `ci:gate-ratchet` or `ci:rule-evals`. Run them yourself after a change to a build check, because otherwise only CI runs them. When the scope selects no documentation, `ship` also omits `ci:knowledge`; run `mise run knowledge`.
- Use `mise run ship --check-only` to run the checks without a push.
- Use `mise run ship --repair` only for the fix of a red `main`. While `main` is red, the script refuses every other ship.
- Run one ship at a time. A second one fails with `SHIP_RUNNING`.
- On `BRANCH_DIVERGED`, fetch the remote branch and integrate its commits. Never force the push.
- When a step fails, read the fix that the script prints. When you find the fix of a new recurring failure, add it to `KnownFailure` in [ship.py](ship.py) with a test.

## Land a pull request

1. Open the pull request against `main`. Open it as a draft while you still expect review changes.
   A draft runs only `Select validation scope`. Mark it ready when its content is final: this starts the full run.
2. Check `Source feedback` and `Pull request checks` on the exact revision that you intend to merge.
3. Put changes that must land together on one branch, and review the combined diff.
4. After the merge, check `CI required checks` and the product qualification of the push run on `main`.

Pull request checks cover source only. They give no evidence about the installed product.

## Regenerate generated files

`.gitattributes` is the only record of generated files. Each one carries `linguist-generated generator=<artifact>`.

- Edit the source of the artifact. Never edit the output.
- Run `mise run generated --write <artifact>` and inspect the diff.
- Run `mise run generated` to prove every artifact. It reads tracked files only, so add a new input to Git first.
- To add a generator, declare its artifact in [generated.py](generated.py) and run `mise run generated <artifact>`. Attribute each file that it reports as `WROTE_UNATTRIBUTED`.

## Keep the agent tools in the host model

`mise run ci:host-model` requires xchg to read exactly the plugins that `TREES` in [host_model.py](host_model.py) lists.

- When you add, move or remove a plugin, change `TREES` in the same commit. `TREE_DIFFERS` names the difference.
- To move xchg, change the commit in [xchg.json](../../../config/ci/xchg.json) and run the task.

## Change the selected scope

[validation_scope.py](validation_scope.py) selects checks from the exact Git diff. Unknown paths, renames, symlinks, mode changes and missing history select broader validation.

- Before you add a path to a narrower plan, inspect its consumers in Gradle, packaging, generators and tests.
- Declare a new workflow command as a task in [config/ci/tasks](../../../config/ci/AGENTS.md). [workflow_contract.py](workflow_contract.py) rejects any other step.
- A change of a module dependency or source root needs `mise run generated --write verification-graph`.

## Enable the semantic fixtures

The tasks in [semantic-fixture-tasks.txt](../../../config/ci/semantic-fixture-tasks.txt) are off by default, locally and in CI. A run that skips them gives no evidence about compiler behavior.

```shell
KAST_SEMANTIC_FIXTURES=true mise run gradle productBuildGate
```

The native fixture suites of `:relation:intellij`, `:symbol:intellij` and `:runtime:hosted` are separate from this switch. The `check` and `scopedCheck` tasks of those modules always run them.
To reproduce one CI matrix entry, run `mise run ci:source --native-fixture :runtime:hosted:nativeFixtureShard1`.

## Set the repository variables

A change affects future runs only. A run that is already queued keeps its jobs.

| Variable | Effect |
| --- | --- |
| `KAST_MACOS_CHECKS` | `true` enables the Mac jobs. Without it, no run produces a product candidate and no preview is published. |
| `KAST_NATIVE_COMPILATION` | `false` omits the product jobs while the Mac checks are on. |
| `KAST_SEMANTIC_FIXTURES` | `true` enables the semantic fixtures in CI. |
| `KAST_PREFER_LOCAL_MAC` | `true` lets the `Kotlin product` job use an idle self-hosted Mac. |

The self-hosted Mac runs an installed copy of [self_hosted_guard.py](self_hosted_guard.py). After you change that file, install the new copy and restart the runner service.

## Diagnose a failed run

1. Read the failed step with `gh run view <run-id> --log-failed`, and run its task locally.
2. Download the reports with `gh run download <run-id>`. Source reports are in `ci-source-reports-<sha>-<attempt>`.
3. For `GRADLE_TIMED_OUT`, read the process snapshot and thread dumps in `build/reports/native/<stage>/`.
4. For `GRAPH_TIMED_OUT`, read `task-graph.log` and `task-graph-daemon-threads.txt`. For a slow cold configuration, pass `--graph-timeout-seconds` to `mise run ci:source`.
5. For a failed product job, use **Re-run failed jobs**. Consumers accept artifacts of an earlier attempt of the same run.
6. To rebuild the candidate, set `KAST_RELEASE_JDK_25` to a Java 25 home and run:

   ```shell
   bash .github/scripts/ci/reproduce.sh <commit-or-ref> --version 0.0.0
   ```

   The command keeps its worktree and prints the path. The result grants no publication authority.

- When pull request runs start with a cold Gradle cache, run `gh workflow run gradle-cache.yml --ref main`. A seed from another branch does not reach pull request runs.
- When disk space is short, run `mise run storage-inventory --repo . --minimum-bytes 1073741824`. The command removes nothing.
- If `main` has no qualified candidate, follow [the preview procedure](../../../guidance/release.md#publish-a-preview).
