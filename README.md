# Kast handoff · 12 December 2026

**Start with rollback durability.** The active branches are backed up on GitHub. Keep the recovery branch off main until an interrupted rollback can no longer replay an earlier verified result. The Go change can be qualified independently.

## Revisions and ownership

| Checkpoint | Revision | What to do with it |
| --- | --- | --- |
| [main](https://github.com/amichne/kast/tree/a6a2ba448214b47a595528e085245a231752fdae) | [a6a2ba448](https://github.com/amichne/kast/commit/a6a2ba448214b47a595528e085245a231752fdae) | Last verified main and rollback point. [Developer preview 0.0.5410](https://github.com/amichne/kast/releases/tag/developer-v0.0.5410) was published from this revision at 18:38 UTC. |
| [codex/receipt-contract](https://github.com/amichne/kast/tree/2d09ce5f9376c798e68105b9020df6a279e864c8) | [2d09ce5f9](https://github.com/amichne/kast/commit/2d09ce5f9376c798e68105b9020df6a279e864c8) | Thirteen commits on main. Typed mutation ports, receipt identity, recovery, Host composition, SQLite and architecture checks. [Review the changes](https://github.com/amichne/kast/compare/a6a2ba448214b47a595528e085245a231752fdae...2d09ce5f9376c798e68105b9020df6a279e864c8). |
| [codex/catalog-startup](https://github.com/amichne/kast/tree/781af21870a08d9c866722c0c157d27a87d915f7) | [781af2187](https://github.com/amichne/kast/commit/781af21870a08d9c866722c0c157d27a87d915f7) | One independent Go catalog change on the same base. [Review the changes](https://github.com/amichne/kast/compare/a6a2ba448214b47a595528e085245a231752fdae...781af21870a08d9c866722c0c157d27a87d915f7). |
| [codex/callback-skill-snapshot](https://github.com/amichne/kast/tree/c1b9f54872f9041f5af8d4b7800246a9c6e112c1) | [c1b9f5487](https://github.com/amichne/kast/commit/c1b9f54872f9041f5af8d4b7800246a9c6e112c1) | Archival copy of the original five workspace files based on `5f01d4038`. Preserve the historical smoke notes. Recheck examples against the current CLI before porting anything. Its old paths and preview-specific advice make it unsuitable for a wholesale merge. |

## What reached main

* [#1667](https://github.com/amichne/kast/pull/1667), [#1671](https://github.com/amichne/kast/pull/1671), [#1673](https://github.com/amichne/kast/pull/1673) and [#1676](https://github.com/amichne/kast/pull/1676) moved runtime owners and the Go module, preserved 39 original logical Gradle IDs, and repaired composition and fixture selection. The affected-project comparison covered 266 mappings.
* [#1677](https://github.com/amichne/kast/pull/1677) and [#1679](https://github.com/amichne/kast/pull/1679) separated read evidence and path syntax, made time explicit, and fixed command and recipe behavior. The idle-stdin probe went from 15 hangs in 15 trials to zero in 15. Shell tests checked error propagation and source ranges in Bash and dash.
* [#1681](https://github.com/amichne/kast/pull/1681), [#1684](https://github.com/amichne/kast/pull/1684), [#1685](https://github.com/amichne/kast/pull/1685) and [#1687](https://github.com/amichne/kast/pull/1687) tightened semantic evidence, mutation admission, generation boundaries and managed startup. The earlier semantic run completed 504 of 504 cases. The latest published qualification includes 17 native cases each for Linux x86-64 and macOS arm64. Those runs predate the two active branches.

## 1. Close the durability gaps

1. **Prove the rollback crash window before changing it.** Start from a verified replace and its matching receipt. Exercise recovery with a successful source restoration followed by a failed terminal commit. Reopen the same database and repeat the application, online settlement and offline inspection. Independent review saw recovery report that intervention was required while replay still returned applied and both inspections allowed cleanup. The reviewed test used a rollback callback. Add a process-exit test with actual disposable file bytes and a fresh reader. Preserve the receipt as history.
2. **Record rollback intent before touching source.** Choose a narrow, durable transition bound to the exact applied digest. A failed reservation must prevent the source effect. During an unfinished rollback, refuse verified replay, another write and cleanup. Resolve the marker and terminal evidence atomically. Exercise concurrent owners, loss of acknowledgement before and after commit, a crash immediately before and after restoration, both terminal outcomes and reopening older stores. A successful rollback should keep the historical receipt without promising current application. Never infer a rollback solely from seeing old bytes.
3. **Validate the representation of stored keys.** SQLite can return a non-text key through a text accessor. Make binding and stop identifiers prove their stored type before comparing or skipping rows. Treat malformed or null fields as a typed refusal. Confirm a claim-only stop and a prepared stop cannot conceal contradictory journal or child rows. Cover online and read-only inspection, unchanged database bytes and continued refusal to retry. The last commit already rejects ordinary orphan and premature write rows. The storage-class and malformed-table cases remain open.
4. **Recheck the authority boundary.** A retired read owner must never issue permission after a claim or prepare. Only proof that authorization stopped before a grant can settle a withheld attempt. Rejected or missing persistence must stay unresolved. Require a legal external consumer and the intended diagnostics for fabricated proof, mismatched identities and stale replay.

Track [#1686](https://github.com/amichne/kast/issues/1686) for receipt identity, [#1688](https://github.com/amichne/kast/issues/1688) for owner liveness, [#1689](https://github.com/amichne/kast/issues/1689) for the inline-class scanner, [#1690](https://github.com/amichne/kast/issues/1690) for the receipt and recovery chain, [#1691](https://github.com/amichne/kast/issues/1691) for retirement during admission and [#1692](https://github.com/amichne/kast/issues/1692) for SQLite coercion. Compare related work and open PRs before creating another issue. Close only what the landed tests establish.

## 2. Qualify a stationary candidate

* At `8ddb979ae`, 675 focused tests across five modules had no failures or skips. Architecture, verification graph and JSON contract checks passed. A detached Kotlin caller could acknowledge proof but failed at both factories and the constructor. Two further contradictions failed against that code. All 47 SQLite tests passed with `2d09ce5f9` under `:evidence:sqlite:check`.
* The optional Host `detektMain` and `detektTest` tasks reported findings. Compare reports on the base and candidate by rule, file, message and source line with the same SDK. Regular Host Detekt passed. Do not add baselines or suppressions to hide a delta. Earlier native shards ran on an older build. A full run of the latest tree is outstanding.
* Use separate clean worktrees. Fetch main, record the source tree and dependency pins, and reserve enough disk for real IntelliJ fixtures. Use the repository-pinned SDK. Keep source unchanged throughout each run.

```sh
git fetch origin main codex/receipt-contract codex/catalog-startup
git worktree add --detach ../kast-recovery origin/codex/receipt-contract
git worktree add --detach ../kast-catalog origin/codex/catalog-startup
```

In the recovery checkout, run the following with its pinned toolchain.

```sh
mise run gradle :verifyKastArchitecture :verifyVerificationGraph :verifyConfigurationIngress :verifyJsonContracts \
  :change:contract:check :change:mutation:check :change:plan:check :change:apply:check \
  :change:verify:check :change:recovery:check :change:intellij:check \
  :evidence:contract:check :evidence:sqlite:check :distribution:cli:check :runtime:hosted:check --continue
mise run gradle :build-logic:test --tests '*EvidenceBoundaryTest' --tests '*MutationAdapterPolicyTest' \
  --tests '*ModuleBoundaryTest' --tests '*KastCleanSlatePolicyTest'
mise run affected
```

Run `mise run frontend` and `mise run launcher` in the catalog checkout. Check the real published catalog and malformed, incompatible and extended catalogs. Re-run the relevant checks after integrating each branch on current main. Keep skips and failure logs distinct from passes.

## 3. Demonstrate useful performance and agent improvements

* **What is measured.** The loader used 246,637 vs 359,972 bytes per load, down 31.5%, and 214 vs 229 allocations. Two builds and 596 ordinary observations passed output checks. With fixed CPU affinity 96 of 100 adjacent loader pairs improved. Whole-command timings were mixed, including one slower help block. No agent latency, completion or token-saving claim follows.
* **What to measure next.** Compare published [0.0.5392](https://github.com/amichne/kast/releases/tag/developer-v0.0.5392) with a verified preview containing the accepted changes. Do not relabel 0.0.5410 as that candidate. Verify binary, runtime, skill and catalog hashes. Give each arm a clean HOME and working tree at the same absolute path, equal warmed Gradle inputs, JDK 21, original dependency bridge and identical query limits. Use the release's own Control executable for `install --local-artifact` with its verified payload in a disposable home. The preview planner's `--dry-run` mode cannot be combined with this activation.
* **Real repository.** Use all 262 Kotlin files of [Reposilite at 731001f29](https://github.com/dzikoysk/reposilite/tree/731001f29eabf37e29259c409f8806b40748a0db). Preserve the unresolved VERSION diagnostic. Keep `isAuthorized`, `head` and `findDetails` as known development cases. Verify packs, fresh exact selection, the unassisted refusal, retained qualified results, exhaustive source uses, and the exact packed caller attribution and rule hash. Run discovery, diagnostic, reference and dependency-limited controls too.
* **Timing.** Balance order A–B–B–A. Record first import, first operation, warmed calls, restart and stop separately. Rotate targets with one warmup and ten measured repetitions per target and arm. Record stdout, stderr, status, bytes and monotonic elapsed time for every command. Report medians and upper quantiles separately by operation. Account for warmups, failures and outliers. A narrower search, stale result, suppressed refusal or omitted evidence disqualifies a gain.
* **Fresh agent tasks.** Give independent agents the actual shipped skill and CLI help, with no answer key. Include a stored callback with one overloaded invoker, an alias with two possible executors, and a real-repository target. Check exact parameter selection, pack validation, attribution, scope, source citations and refusal to overclaim execution. Re-run proposed packs independently. Preserve source-only routes, dead ends, tool failures, follow-up commands and edits. Keep held-out grading separate. The Pi provider and private probes required for the official paired evaluation were unavailable.
* **Profile before optimizing further.** Inspect duplicate coordinator response decoding first, then optional full-workspace snapshots on definite cache misses. Keep strict validation, cancellation, freshness and dependency checks. A faster microbenchmark alone does not justify changing what agents see.

## 4. Land and verify

1. Use `mise run ship --check-only` followed by `mise run ship` when its normal gates are available. The earlier direct attempt had about 2 GiB free against the 8 GiB floor. Go advisory data and the Docker mirror returned HTTP 403. Keep the checks intact. If still blocked, use one reviewed PR per independently green change and require passing GitHub checks on the exact head.
2. Re-fetch and verify the landed trees. Record the main SHA, checks, release manifests and rollback commit for each change. Verify an isolated fresh install, managed headless query, stop, restart, upgrade, recovery, reset and uninstall on the supported platforms. Desktop installation was retired before the layout migration. Do not claim desktop parity on headless evidence.
3. If a regression appears, revert the affected landed commit or series in reverse dependency order. Retain all recovery evidence and the prior release for inspection. Never rewrite shared history.
