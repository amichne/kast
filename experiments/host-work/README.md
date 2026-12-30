# Host work

This tool measures the work that a Kast Host does for one fixed command. It counts the work, so two agents on two machines get the same number.

```shell
mise run host-work measure                 # build the Host of this checkout, measure it, compare it with the newest kept record
mise run host-work measure --installed     # the same for the installed Kast
mise run host-work history                 # each kept record of the ruler
```

The kept records in [`records/`](records/) hold the numbers of old code, and `measure` compares with the newest one.
When a kept record has the same Host build inputs (Kotlin sources, dependencies and Gradle build files), `measure` prints that record and starts no Host.

## Terms

- **Ruler.** One piece of work that never changes: a commit, an edit on top of it, and a command. [`rulers.json`](rulers.json) declares each one.
  The edit is small on purpose and includes data class properties, because those need the most work for each line.
- **Count.** How often the Host entered one native operation, such as `K2_ANALYSIS`. The Host writes these counts in its [read receipts](../../docs/hosted-read-configuration.md#read-the-evidence).
- **Reference step.** The unit of work. [`scale.json`](scale.json) gives each operation a fixed price in steps; the work of a ruler is the sum of count × price.
  One step is the work of one `RELATION_SCOPE_CALLBACK_ADMISSION`, the smallest operation that has a real cost.
- **Rate.** The clock time for one step. It describes the machine and its load.

Clock time is the product: work × rate, plus the time that no count sees.
Thus the steps answer "did my change remove work", the rate answers "is this machine slow today", and only the first question needs a baseline.

## Read the result

The tool starts a fresh Host and runs the command two times. A Host can keep results between commands, so the `first` run and the `repeat` run are two different measurements.

| Output | Meaning |
| --- | --- |
| `LESS WORK` or `MORE WORK` | The step totals differ by more than 1%. The lines below name the operations that changed. |
| `SAME WORK` | The totals agree within 1%. A clock difference then comes from the rate or from uncounted work. |
| `ANSWER DIFFERS` | The two builds gave different answers. Explain that first, because a lost fact also removes work. |
| `counted time` | The part of the read time inside priced operations. The steps say nothing about the rest. |
| `CLOCK DISAGREES` | The clock moved by more than 25% and the steps did not follow. Read the changed operations: uncounted work moved, an operation got cheaper than its price, or the machine was busy. |

A price is an average. The counts are exact, so the changed operations are stronger evidence than the total.

## Why a count and not a clock

A machine with 4 cores measured one build of the `affected` command three times on one Host. The clock gave 170.9 s, 72.4 s and 53.1 s.
In the same three runs, `K2_ANALYSIS` was 7,193 each time, and `RELATION_SCOPE_CALLBACK_ADMISSION` was 39,769,694, 39,769,410 and 39,769,181.
Two fresh Hosts of another build gave step totals that differ by 0.06% while their clocks differ by 7%.

One measurement needs two to five minutes, and most of that is the first command on a fresh Host. One measurement is enough, because the counts repeat.

## Procedure for a performance change

Each step is cheaper than the next one, so a late change repeats less.

1. Rebase on `origin/main`.
2. Run the cheap checks: `mise run fast` and `mise run closed-flow`.
3. Run the focused tests of the changed module. A new test must fail without the fix.
4. Commit, then run `mise run host-work measure`. Continue when the steps fall and the answer stays the same.
5. Measure your real, wide change by hand one time, when the ruler does not show the effect that you want.
6. Rebase again if `main` moved, and push. CI runs the full suites on its own machines. The cost of this order is that you see a failure of a slow suite later.
7. Keep the record: `mise run host-work keep build/host-work/RULER/RECORD.json`, and commit it. `keep` refuses uncommitted code.

On a machine with 16 GB, give the native fixture suites at most two Gradle workers (`--max-workers=2`).
Each worker starts an IDE. When the memory runs out, tests fail for no reason of their own, and you repeat the run.

## What the tool does for you

These steps were done by hand before, and each one gave a wrong result at least one time.

- **It gives the Host to the container.** Each workspace container has its own copy of the Host plugin. A changed runtime directory does not change that copy.
  The tool replaces the copy in its own workspace, and compares the digest before and after the run.
- **It refuses a Host that the CLI cannot use.** Such a Host rejects the reads after about four seconds, which looks like a fast run. The error is `CONTRACT_MISMATCH`.
- **It refuses a partial answer.** The error is `PARTIAL_ANSWER`.
- **It reads each log file.** The Host log rotates at 10 MB. The tool takes the new receipts of all files, and requires one Host process.
- **It compares answers** without the fields that change between equal answers, such as `ref` and `result`.
- **It refuses a paged answer** of `kast query`, because a lost row could be on a later page. The error is `PAGED_ANSWER`.

The tool owns a clone in `$XDG_CACHE_HOME/kast-host-work` (default `~/.cache/kast-host-work`) and stops its Host at the end. It changes no other workspace.

## Limits

- The installed Kast supplies the CLI and the coordinator. A change of the wire contract therefore gives `CONTRACT_MISMATCH` until a published build has the same contract.
  Compare `kast versions` with your base commit, then use `kast upgrade --commit SHA`. On a Mac, `mise run local-product` installs a complete checkout, and `measure --installed` measures it.
- An operation that only one of two builds can count is left out of both totals and is named in the output. It is never read as zero.

## Change the scale or a ruler

- **Scale.** A record keeps counts, and the steps are computed when it is read. A new price therefore changes the complete history at the same time. Increase `version` when you change a price.
  A faster operation keeps its price. The faster code shows as a lower rate.
- **Ruler.** Do not edit a ruler that has records; the test `CommittedStateTest` rejects it. Add a ruler with a new `id`.

The Gradle task `hostWorkTest` runs the unit tests in CI. It starts no Host.
