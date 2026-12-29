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
