# Can an agent catch an import regression before submission?

> **Enrollment stopped on December 21.** The [release-sized study](agent-long-task-plan.md)
> supersedes further short runs. Preserve this plan for the record. The
> repair study received 300 main submissions, including two rounds of the
> extension task. The fresh repeats, wording and feedback comparisons and
> new project screens below did not run.

This is an exploratory experiment on one issue. We chose it **after** the
[original alias results](agent-repair-examples.md) and set this plan before
starting these new sessions. Three Sol source patches passed the new checks
and failed a test for existing behavior. A Sol patch from an optional session
passed the full suite without querying Kast.

The first sessions could read the existing tests but could only compile
production code with the public check. Giving the agent executable tests
might help more than giving it a better way to look up callers. A checklist
might account for a change attributed to Kast. Vary both the public check
and the search instructions to distinguish these possibilities.

## Six conditions

Use three new rounds on the same KotlinPoet tree, issue text and independent
grader as [issue 17](agent-repair-plan.md). Each round has one fresh Sol 6.2
low and one fresh Luna 6 high session in each cell, for 36 new submissions.

| Search instructions | Public compilation only | Public JVM suite |
| --- | --- | --- |
| Ordinary source tools | Source | Source |
| Source tools with a search checklist | Checklist | Checklist |
| Same checklist with Kast and a request to query | Assisted | Assisted |

* The checklist asks agents to trace a change through its callers to public
  tests, compare ordinary and edge cases and follow up on any uses left out
  of a sample. It names no files, symbols or expected output. The added
  Kast request shows how to scope a search and display matching lines.
* The public JVM suite runs on the current edit with the **original** tests.
  The clean tree passes 955 tests with 40 skips. The three extra cases remain
  hidden. A separate build of the submitted patch must pass all 958 active
  tests with exactly those 40 skips, including when the public check passed.
* Allow the same two public checks, 68 operations and 12,800-byte response
  limit. No session sees another patch, outcome or explanation. Reuse
  the rotation of issue 17, putting the checklist in the optional slot
  and the assisted request in the requested slot. Schedule compilation
  first in rounds one and three and the public suite first in round two.
  Prefix the new IDs with `u` for compilation and `v` for tests. Use the
  same release and controls for all cells.

## Readout

Compare the public suite with compilation within each runner and instruction
group. Within each public check, compare checklist with source and assisted
with checklist. The latter contrast measures the incremental effect of access
plus a request to use Kast, including the extra instructions. Record actual
queries separately and keep all assigned sessions.

Report verified counts, all measured tokens per verified patch and the
geometric mean of paired token ratios. Match on runner and round. Show
the first public outcome, any later check, whether the submitted bytes were
checked, and the final grade. Count a recovery when a failed first public
check is followed by a verified submission. Separate compiler and test
failures. The opportunity to see a failing test differs between conditions,
so compare final results across all assignments before interpreting recovery.

This single issue was chosen for its failure pattern. Three attempts per
cell are descriptive. Keep all six groups separate from the main comparisons,
the fresh repeat on every Sol miss and both independent screens.
