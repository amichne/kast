# Index shards

Can Kast compose its IntelliJ index from independent shards, one for the JDK and one for the libraries, in place of
the one archive that `kast index export` makes? This prototype answers issue 2081 for IntelliJ build IC-263.8311.190.

**Decision: keep the coherent archive.** Two stores cannot be merged as files: the IDE refuses the result and indexes
everything again. Read-only shards can give correct answers, but only with an exception list, and they save 10 to 27%
of a cold start. The coherent archive saves 89%.

## Run

`HOST` is the `host` directory of an installed Kast runtime. Only its own IDE classes are used; the prototype needs no
other plugin. Each `WORK`, `STATE` and `OUTPUT` is a new directory of your choice.

```sh
./build.sh HOST BUILD
./cases.sh HOST BUILD WORK                               # small JARs, about 2 minutes
./lab.sh HOST BUILD STATE_JDK JDK_HOME /dev/null - out.json -Dshard.record=SHARD_JDK
./lab.sh HOST BUILD STATE_LIB - JARS_FILE - out.json -Dshard.record=SHARD_LIB
./lab.sh HOST BUILD STATE JDK_HOME JARS_FILE answers out.json -Dshard.serve=SHARD_JDK:SHARD_LIB [-Dshard.entries=true]
./naive.sh HOST BUILD WORK JDK_HOME JARS_FILE STATE_JDK STATE_LIB
```

`lab.sh` starts the IDE without Kast or Gradle and dumps each file value and each class, method and inheritor search.
Two runs are equal when their dumps are equal.

## Merge two stores as files

The JDK store and the library store use the same ids for other things (`StoreProbe.java`):

| Ids in both stores | Equal | Different |
| --- | --- | --- |
| Files | 10 | 72,781 |
| File names | 11 | 35,940 |
| Roots | 1 | 55 |

The IDE compares the creation time of the VFS store with the one recorded in each index. When the library store's
`index` or `index/stubs` replaces that of the JDK store, the times differ and it requests a rebuild. It then queued
82,967 and 82,735 of 83,383 files; a cold start queues 82,967. The answers were equal to a cold run because almost
everything was indexed again. What wrong answers follow when this check is bypassed was not run.

## Read-only shards

The plugin wraps each shareable index through `com.intellij.fileBasedIndexInfrastructureExtension`. A shard maps a key
to a serialized value. The key is the IDE's content hash or, with `-Dshard.entries=true`, the archive's hash and the
entry name, which needs no read of the content.

| Case | Answers against a cold run |
| --- | --- |
| Two shards, other home path and file times, 83,321 files | same, with either key |
| Changed class, deleted class, class in two JARs | same |
| JAR replaced in place over an old store | same |
| Restart without the shard | same, no file queued |
| Shard with another index version | refused, indexed locally, same |
| The same shard without the version check | **different**: `x.Keep` is not found |
| Two shards with different values for one key | detected, indexed locally, same |
| `java.source.module.name` by content hash | **different**: a JAR gets the module name of another JAR |

The last row is the failed invariant. The IDE marks that index as shareable, but its value depends on the name of the
JAR and the key does not. JARs with equal `MANIFEST.MF` bytes therefore share one value. A shard must leave that index
out, and a new IDE build can add another such index with no signal.

## Cost

Harness, median of 3 runs, JDK and 20 JARs. The load was 2 to 12 and the third run is the slowest.

| Start | Ready | CPU |
| --- | --- | --- |
| Cold | 40.5 s | 146.5 s |
| Two shards by content hash | 36.3 s | 125.5 s |
| Two shards by archive and entry | 29.7 s | 98.0 s |
| Coherent store | 4.5 s | 15.3 s |
| Largest library changed, old coherent store | 23.4 s | 80.3 s |
| Largest library changed, shards alone | 32.2 s | 97.1 s |
| Largest library changed, old coherent store and one shard | 18.8 s | 51.9 s |

A shard saves the computation of a value. Each consumer still creates every file record and writes every local index;
the two steps that a shard adds, decoding and local writes, take about 12 s and 16 s of CPU.

Transfer, compressed: JDK shard 17.9 MB, library shard 40.3 MB, coherent archive 94.6 MB. In that archive 24.8 MB is
`write-ahead-log.*`. An archive without it is 69.8 MB; importing such an archive was not tested.

## Limits

- The three rows for the coherent store ran before a fix in `lab.sh`. A stale global model made the IDE drop the JDK
  from the project a few seconds after the start, so those runs did not check answers. One run after the fix gave the
  same answers as the cold run: 12.9 s and 17.1 s CPU at load 10.
- `results/host.jsonl` has real Hosts with `kast index import`. Those runs checked the files queued and not the answers.
- Shards did not run inside a Kast Host. Source files, other platforms and a project as large as Kast were not tested.
- The plugin reaches private members of `StubUpdatingIndex` by reflection, so a new IDE build can break it.

`results/` has the raw output. `host.jsonl` and `harness.txt` give the load beside each run.
