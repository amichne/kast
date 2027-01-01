---
type: Spike
title: "Index shards"
description: "Read before you split the workspace index into parts that machines share."
resource: "repo://kotlin/host/spikes/index-shards"
tags: [kast, spike]
timestamp: "2026-12-31T23:59:00Z"
source_revision: 42eb5c822caaee94f9db6b8dcfa2168fa9152458
code_sources:
  - path: kotlin/host/spikes/index-shards/lab.sh
  - path: kotlin/host/spikes/index-shards/plugin/src/shardlab/ShardExtension.java
  - path: kotlin/host/spikes/index-shards/replay
---

# Index shards

One archive holds the whole index, so a new library makes a new archive. This spike serves index values from read-only shards to a bare IDE and compares each answer with an index that the IDE computes itself.

## What it decides

Issue 2121. The findings are from IntelliJ build IC-263.8311.190. Keep the single archive.

- **A shard can give a wrong value.** The IDE marks `java.source.module.name` as shareable, but its value depends on the name of the JAR. Two JARs with equal manifests then exchange module names: the case `two-shards` is `DIFFERENT`. The other cases leave this index out. A later IDE build can add another such index without a signal.
- **A shard needs a version check.** Without it, `x.Keep` is not found: the case `other-version-unchecked` is `DIFFERENT`.
- **Shards save less.** Two shards saved 10 to 27 percent of a cold start, and the single archive saved 89 percent.
- **Two index stores cannot be merged as files.** Their ids are local to one store, and the IDE indexes almost everything again.

Git has the raw timings and the merge test at `299e1a0`.

## Replay

Set `SPIKE_HOST` to the `host` directory of an installed Kast runtime, `~/.local/share/kast-workspaces/runtimes/ID/host`. The replay needs `javac` and `jar` 17 or later. It builds the plugin with the compiler of the runtime and runs eight cases on small JARs.

## Continue when

An IDE build states which shared values depend only on the content. The plugin reads private members of `StubUpdatingIndex`, so a new IDE build can break it. Shards did not run inside a Kast Host.
