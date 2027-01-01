---
type: Engineering Guide
title: "Cloud seed"
description: "Read before changing how a seed is produced, published, pinned, deleted or restored."
resource: "repo://config/cloud-seed"
tags: [kast, navigation]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: config/ci/tasks/cloud-seed.toml
  - path: config/cloud-seed/Dockerfile
  - path: config/cloud-seed/kast-cloud-seed
  - path: config/cloud-seed/layers.sh
  - path: config/cloud-seed/publish
  - path: config/cloud-seed/retention.py
  - path: config/cloud-seed/settings.sh
  - path: .github/workflows/cloud-seed.yml
---

# Cloud seed

## Scope

A seed is a files-only image with a prepared Gradle home and an exported Kast index. The [workflow](../../.github/workflows/cloud-seed.yml) publishes one for `/root` and one for `/home/ubuntu` after each developer release.
The [task file](../ci/tasks/cloud-seed.toml) lists each setting. `kast-cloud-seed` lists its commands in its first lines.

## Trust and privacy

- Keep private checkouts, developer workspaces, credentials and authenticated homes out of seeds and out of the Actions cache. Forks can read that cache.
- An export with `--include-project` holds absolute project paths and Gradle model data. Never put one in the seed. A [workspace baseline](../workspace-baseline/AGENTS.md#gradle-model) can hold the model of a repository that has the same readers.
- Set `CLOUD_SEED_WORKSPACE` only to a trusted ZIP in private storage, or to a new path there. Use one file per layout and baseline.
- Bytes that do not match their digest always stop a restore. Never turn that failure into a cold start.
- The producer runs in a fresh container without credentials. Keep the trust store of a session out of it.
- The layer `rest` holds only the parts of the Gradle home that `kast-cloud-seed produce` names. Before you add one, check that Gradle keeps no key and no personal data in it.

## Produce and publish

- Set `CLOUD_SEED_USER` to `root` or `ubuntu` before you run one layout. An index works only with the home, store and Gradle paths that made it. A change of file owner does not move it.
- Run `mise run cloud-seed:produce`, `cloud-seed:build`, `cloud-seed:push` and `cloud-seed:verify` in that order. `cloud-seed:promote` moves both verified tags only after both layouts pass.
- Pin only verified cold builds in `layers.sh`, one per layout. Make them with `CLOUD_SEED_COLD=1 mise run cloud-seed:produce`. A producer never starts from `latest` or from an earlier update.
- When `TRANSFORM_BUDGET_EXCEEDED` appears, refresh both cold pins. Do not raise the limit.
- After you verify a replacement development image, update its digest in `settings.sh`.
- Keep the file times of Gradle transforms, JARs and checkouts. IntelliJ uses them to detect changes.
- `cloud-seed:prune` deletes every seed that has no reason in `retention.py`. Keep its stop on `PIN_MISSING`.

## Restore

- In a cloud session, run [the session setup](../cloud-session/AGENTS.md). It calls `restore`. Do not call `restore` yourself.
- Restore only into an empty store. After `SEED_INCOMPLETE`, inspect the failure and start with a fresh home.
- To add only the library index to an installed Kast, run `config/cloud-seed/kast-cloud-seed restore-index`. Import replaces the index for that IDE and Gradle home, including a private one.
- For a private model, use the same `CLOUD_SEED_IMAGE`, JVM, Gradle home and user properties on both machines. Then run `restore --private-index ZIP` before the first request.
- A reused model skips the Gradle import, so it creates no generated sources. Restore them separately when an analysis needs them.
- `cloud-seed:verify` proves index reuse. It does not prove that Kast reused a Gradle model. For that, look for `kast_managed_import_reuse outcome=CURRENT` in the workspace's `state/log/idea.log`.
