---
type: Engineering Guide
title: "Index shards"
description: "Read before you split the workspace index into parts."
resource: "repo://experiments/index-shards"
tags: [kast, navigation]
timestamp: "2026-12-31T23:45:00Z"
source_revision: 299e1a09619929d0176aee7e7ebc9f229e4a80d6
code_sources:
  - path: experiments/index-shards/StoreProbe.java
  - path: experiments/index-shards/cases.sh
  - path: experiments/index-shards/lab.sh
---

# Index shards

Keep the single archive that `kast index export` makes. Measured on 2026-12-31 with IntelliJ build IC-263.8311.190. Git holds the raw output at `299e1a0`.

## Why the index stays one archive

- **Two stores cannot be merged as files.** File, name and root ids are local to one store. The IDE compares the creation time of the file store with each index, refuses the mix and indexes almost everything again.
- **A shard key does not always determine the value.** The IDE marks `java.source.module.name` as shareable, but its value depends on the name of the JAR. Two JARs with equal `MANIFEST.MF` files then exchange module names. A later IDE build can add another such index without a signal.
- **A shard saves less.** Two shards saved 10 to 27 percent of a cold start, and the single archive saved 89 percent.
- **A shard of another index version must be refused.** Without that check, a class is not found.

## Run it

`HOST` is the `host` directory of an installed Kast runtime. Each `WORK`, `STATE` and `OUTPUT` is a new directory of your choice.

```shell
./build.sh HOST BUILD
./cases.sh HOST BUILD WORK                               # small JARs, about 2 minutes
./lab.sh HOST BUILD STATE_JDK JDK_HOME /dev/null - out.json -Dshard.record=SHARD_JDK
./lab.sh HOST BUILD STATE_LIB - JARS_FILE - out.json -Dshard.record=SHARD_LIB
./lab.sh HOST BUILD STATE JDK_HOME JARS_FILE answers out.json -Dshard.serve=SHARD_JDK:SHARD_LIB [-Dshard.entries=true]
./naive.sh HOST BUILD WORK JDK_HOME JARS_FILE STATE_JDK STATE_LIB
```

`lab.sh` starts the IDE without Kast or Gradle. Two runs are equal when their dumps are equal.

## Limits

- Shards did not run inside a Kast Host. Source files and other platforms were not tested.
- The timed runs of the single archive checked no answers. One later run did, and it agreed with a cold run.
- The plugin reads private members of `StubUpdatingIndex`, so a new IDE build can break it.
