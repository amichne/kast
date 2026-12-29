# Does the tracing recipe help an agent use the same reports?

## Diagnostic planned on 29 December 2026

The [first KotlinPoet comparison](ci-routes-results.md) exposed two
recurring errors. A helper and a test can have the same name. A call
written as `formatter(input)` can bind to an implicit operator. The
[skill recipe](../../agent-tools/skills/kast/recipes.md#trace-a-test-to-a-change)
addresses both problems. No participant in the main comparisons gets that
text. Check the text separately, using a fresh agent on each side.

* Start with one pair on KotlinPoet set 06 for operator syntax. Check
  how both participants received their inputs. Then check set 02 for
  overloads. We chose both after seeing failures, including early results
  of the repeat. These are regression examples.
* Freeze the transfer cases before the http4k paired runs. Use **all four**
  sets outside the [source screen](core-routes.md), in order 01, 04, 05
  and 07. Finish them even if the recipe looks unhelpful. Keep these
  observations apart from the two regression examples.
* Each pair shares one capture of five real walk reports. Before either
  session starts, copy them byte for byte into the second isolated shell.
  The task, inventories, report instructions and query receipt match.
  Both agents read `cat task.txt evidence/notes.md` first. The latter
  file is empty for the control. For the other participant it is the
  exact section from the branch's skill. Each shell sees only its own
  files. Alternate the first launch within each project, control first.
* Use the same 25-minute limit, Sol 6.2 low and [compiler checks](ci-routes.md).
  Count complete plans, extra tests, omissions, broken proofs and longer
  paths. Charge both sides the same query time when showing elapsed
  delivery time. The queries only ran once per pair. Keep calibration
  and transfer results separate from the source comparisons.

This tests a supplied excerpt. It cannot show spontaneous skill discovery
or the performance of installing the plugin. Four transfer pairs cannot
establish a general improvement. Do not use them to estimate price or
pool them with the two selected regression pairs.

## Run one pair and replay its answers

Prepare [KotlinPoet](builders.md) and [http4k](core-routes.md) separately
with the installed main build and a ready project. Point
`REVIEW_CHECKOUTS` to the parent of the relevant checkout. Set `RUN` to
a new, absolute directory. In the example, change `routes-06` to the
chosen case. Use a distinct output path per collection.

```sh
python3 recipe_check.py prepare "$RUN" routes-06
# Assign each printed shell to a different agent. Start both with
# cat task.txt evidence/notes.md and finish each with shell --submit.
python3 recipe_check.py collect "$RUN" routes-06 --out "$RUN/pair.tsv"
python3 recipe_check.py report "$RUN/pair.tsv" routes-06
RECIPE_SUBMISSIONS="$RUN/pair.tsv" promptfoo eval -c promptfooconfig-recipe.yaml \
  --no-share --no-cache --no-write --max-concurrency 1 --filter-pattern '^routes-06 '
```

The [runner](recipe_check.py) checks the [frozen text](cases/walk-recipe.md)
against the skill before capturing the reports. It checks each JSON file
against its query receipt during collection. The `reports_sha256` column
identifies that receipt and `notes_sha256` identifies the supplied excerpt
or empty file. Both rows have arm `kast`. The `condition` column identifies
the two prompts. The report prints set, condition, valid proofs, required
proofs, omissions, extras, broken paths, long paths, invalid rows, total
milliseconds and milliseconds spent querying.

## KotlinPoet regression examples

On 29 December 2026 four fresh Sol 6.2 low sessions used main
`3f8b5612a2c8761052108eeafa6cec6203393f06`, Kast `0.0.6318`.
[Both pairs](recipe-regression.tsv) used the KotlinPoet revision from
the [main study](ci-routes-results.md). The first read in each shell
returned exactly the task bytes plus either zero or 1,699 bytes.
The tasks, all five report files and the query receipts matched byte
for byte within each pair.

| Set | Guidance | Valid proofs | Omitted | Extra | Broken | Agent plus queries, seconds |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 06 | Control | 654/675 | 0 | 13 | 21 | 210.398 |
| 06 | Recipe | 675/675 | 0 | 0 | 0 | 209.978 |
| 02 | Recipe | 703/703 | 0 | 0 | 0 | 204.829 |
| 02 | Control | 703/703 | 0 | 0 | 0 | 249.753 |

On 06 the control followed calls that implicitly invoke an object.
The participant with the recipe avoided the 13 extra tests and found
a shortest explicit path for every required test. On 02 **both**
participants handled the overloads. No paths were longer than needed
and there were no invalid rows.

Both conditions include 77.874 seconds of queries on 06 and 34.214 on
02. Readying the project once took another 76.771 seconds. One win and
a tie on deliberately selected examples cannot establish a general
improvement. Promptfoo 0.127.0 replayed three passes, one failure and
zero errors.

```sh
python3 recipe_check.py report recipe-regression.tsv routes-06 routes-02
RECIPE_SUBMISSIONS="$PWD/recipe-regression.tsv" promptfoo eval -c promptfooconfig-recipe.yaml \
  --no-share --no-cache --no-write --max-concurrency 1 --filter-pattern '^routes-(06|02) '
```

## Did the guidance transfer to http4k?

**Agents with the recipe avoided 103 extra selections across four
plans, but omitted two more required tests.** They provided one fewer
correct proof overall. Do not read the absence of extra tests as
assurance that it is safe to skip everything else.

| Set | Guidance | Valid proofs | Omitted | Extra | Broken | Longer | Agent plus queries, seconds |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 01 | Control | 405/414 | 8 | 0 | 0 | 1 | 307.505 |
| 01 | Recipe | 406/414 | 6 | 0 | 1 | 1 | 304.550 |
| 04 | Recipe | 208/213 | 2 | 0 | 3 | 0 | 200.933 |
| 04 | Control | 211/213 | 1 | 37 | 1 | 0 | 296.478 |
| 05 | Control | 151/154 | 0 | 52 | 3 | 0 | 206.193 |
| 05 | Recipe | 154/154 | 0 | 0 | 0 | 0 | 168.975 |
| 07 | Recipe | 127/130 | 3 | 0 | 0 | 0 | 173.919 |
| 07 | Control | 129/130 | 0 | 14 | 1 | 0 | 182.048 |
| All | Control | 896/911 | 9 | 103 | 5 | 1 | 992.224 |
| All | Recipe | 895/911 | 11 | 0 | 4 | 1 | 848.377 |

The recipe participant finished first on each set. Set 04 alone
accounts for 95.545 of the 143.847 seconds saved. Both totals include
the same 82.756 seconds of queries on a ready project. Only set 05
with the recipe was exact. In the separate [source comparison](core-routes.md#what-happened-on-all-ten-http4k-sets)
a participant with reports alone also got set 05 exactly right.
Four pairs leave a large role for variation between agents.

On 29 December 2026 eight fresh Sol 6.2 low sessions used the
[http4k fixture](core-routes.md), main
`3f8b5612a2c8761052108eeafa6cec6203393f06` and Kast `0.0.6318`.
The first control participant confirmed the fixture before opening
the task. Each first read returned the task and the assigned text.
The task, receipts and five JSON reports matched within each pair.
No answer had an invalid row. Promptfoo 0.127.0 replayed
[all eight submissions](recipe-transfer.tsv) with one pass, seven
failures and zero errors.

```sh
python3 recipe_check.py report recipe-transfer.tsv core-01 core-04 core-05 core-07
RECIPE_SUBMISSIONS="$PWD/recipe-transfer.tsv" promptfoo eval -c promptfooconfig-recipe.yaml \
  --no-share --no-cache --no-write --max-concurrency 1 --filter-pattern '^core-(01|04|05|07) '
```
