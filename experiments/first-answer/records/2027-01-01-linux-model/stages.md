# Where the time of a start goes

The reports give one time for all commands before the question. These tables divide it. Each value is the median of eight trials in seconds, so a column does not add up exactly to its total. The Kast values are from this record. The KotlinPoet values are from [`2027-01-01-linux-model-kotlinpoet`](../2027-01-01-linux-model-kotlinpoet/report.md).

`index` is a baseline without the Gradle model. `restored` is the same baseline with the model.

| Stage, Kast | `base` index | `base` restored | `edit` index | `edit` restored |
| --- | ---: | ---: | ---: | ---: |
| Install Kast | 23 | 27 | 25 | 19 |
| Restore: transfer and extract the archives | 17 | 21 | 17 | 16 |
| Restore: Gradle tasks that the policy names | 78 | 80 | 81 | 89 |
| Restore: other work before the Host starts | 35 | 30 | 36 | 29 |
| Restore: Host, until the workspace is ready | 59 | 31 | 75 | 32 |
| of which Gradle import | 34 | 0 | 44 | 0 |
| of which indexing | 15 | 10 | 16 | 11 |
| Question | 15 | 7 | 18 | 7 |
| **First answer** | **211** | **197** | **261** | **200** |
| First answer, cold | 423 | 423 | 387 | 387 |

| Stage, KotlinPoet | `base` index | `base` restored | `edit` index | `edit` restored |
| --- | ---: | ---: | ---: | ---: |
| Install Kast | 18 | 25 | 19 | 25 |
| Restore: transfer and extract the archives | 2 | 2 | 2 | 2 |
| Restore: other work before the Host starts | 15 | 18 | 13 | 18 |
| Restore: Host, until the workspace is ready | 40 | 11 | 42 | 11 |
| of which Gradle import | 31 | 0 | 32 | 0 |
| of which indexing | 2 | 2 | 2 | 2 |
| Question | 12 | 10 | 12 | 10 |
| **First answer** | **90** | **67** | **97** | **67** |
| First answer, cold | 125 | 125 | 116 | 116 |

The model removes the Gradle import from the start: 31 to 44 s. The largest stage that is left for Kast is its own Gradle task `:distribution:version:generateManagementVersion`, about 40 % of the restored start. The log of a trial shows that this task first compiles `build-logic`. [Issue 2153](https://github.com/amichne/kast/issues/2153) asks for a baseline that carries the Gradle build cache, so that a new clone does not compile it. KotlinPoet names no such task.

The difference between `index` and `restored` has no rule that was written before the run. So it is a measurement, and this record makes no claim from it.

How each stage was measured:

- Transfer is the longest time that Kast printed for one archive. Kast extracts an archive while it receives it, so the two cannot be divided.
- The time of the Gradle tasks is the time that Gradle printed after `BUILD SUCCESSFUL in`, in full seconds.
- The import and the indexing are the spans of `host` in each `manifest.json`. The Host starts at the first line of its log.
- The end of the restore on the clock of the Host log is the modification time of `restore.stderr` in the artifact of the trial. That time has steps of 2 s, so the rows "other work" and "Host" can be wrong by 2 s.
