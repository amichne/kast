# Where the time of a restored start goes

The report of the run gives one time for all commands before the question. This table divides it. Each value is the median of six trials in seconds, so a row does not add up exactly to its total.

| Stage | Kast `base` | Kast `edit` | KotlinPoet `base` | KotlinPoet `edit` |
| --- | ---: | ---: | ---: | ---: |
| Install Kast | 27 | 24 | 21 | 24 |
| Restore: transfer and extract the archives | 16 | 19 | 3 | 2 |
| Restore: other work before the Host starts | 30 | 27 | 15 | 18 |
| Host: Gradle import | 128 | 102 | 33 | 31 |
| Host: indexing | 20 | 15 | 3 | 2 |
| Host: start and other work | 19 | 15 | 8 | 8 |
| Question, with a second short Gradle import | 19 | 16 | 14 | 13 |
| **First answer, restored** | **260** | **211** | **102** | **96** |
| First answer, cold | 379 | 480 | 120 | 154 |

The Gradle import is the largest stage that is left: about half of the time for Kast and one third for KotlinPoet. The baseline of this build has no Gradle model, so the Host must import the project again. The transfer of the archives is at most 9 % of the time.

The arm with only the Gradle files needs 11 to 13 s for the other work before the Host starts. The full baseline needs 2 to 19 s more. The two archives differ only in the index, so this is approximately the time to put the index in place. It avoids 32 to 121 s of indexing.

How each stage was measured:

- Transfer is the longest time that Kast printed for one archive. Kast extracts an archive while it receives it, so the two cannot be divided.
- The Host stages are the spans of `host` in each `manifest.json`. The Host starts at the first line of its log.
- The end of the restore on the clock of the Host log is the modification time of `restore.stderr` in the artifact of the trial. That time has steps of 2 s, so the two rows that use it can be wrong by 2 s.
- The second import starts during the question. For Kast it takes about 7 s, for KotlinPoet less than 2 s.
