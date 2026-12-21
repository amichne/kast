# How do agents find Kast without a suggested lookup?

This study follows the [two-function trial](agent-refactor.md). That prompt named the exact
`uses` command. Agents almost always tried it. We also changed Kast's root help, agent
skill and report for functions passed by reference. Can agents discover a useful command
from the skill listing, and do they submit working edits? This plan follows a source and
compiler inventory screen. It precedes pair selection, qualification and all agent sessions.

## New cases

Use the same [compiler inventory](agent-replication-plan.md) and line editor. Exclude
every declaration in the second review and the previous two-function trial. Names, files
and calls outside those target sets can recur.

* Take all 13 remaining functions with callable references. Each has all its uses within
  one file, making a local source search a credible alternative.
* Pair each with a function that has no callable references, 4 to 24 distinct call lines
  spanning at least three files, and exactly one editable occurrence on each. There are 39
  such functions with 14 distinct names. Take at most one per name.
* Rank each set by ascending SHA-256 of `discovery-20261220/` plus the full target ID.
  In the second set, keep only the first of each name, then take 13. Zip the ranked lists.
  Put the function with callable references first on odd tasks, second on even tasks.
* Require both functions to have different names and disjoint use locations. Freeze the
  list before checking changes. Build all 13 correct edits and one negative control that
  omits a callable reference in the first pair. Investigate any surprise before collecting
  agents. Do not select or replace tasks based on Kast answers.

## Three conditions

All agents receive the two declarations, rename instructions, source tools, the same
one-shot submission format and no proposed sites. Only the tools differ.

1. **Source** has no Kast commands or documents.
2. **Installed** has Kast from current main plus the skill and recipes matching that revision.
3. **Local** has the same Kast engine and installation with the changed CLI help, skill,
   recipe documentation and uses formatter at `8e0bc07c160c70f0e35bc4d693574699f6254705`.

Both Kast prompts list exactly the same published skill description, including its advice
about `find` for symbol lookup. Both give the same instructions for opening the documents.
Neither prompt gives a scoped caller command. Agents decide whether to consult the skill,
read help, run a query or rely on source alone. The interface supplies each version's actual
root help, documents and uses recipe. All other semantic commands reach the same official
installation. Check the installed and loaded revision before every batch. These are controlled
tool menus in a coding session. They do not measure automatic skill loading by a specific client.

Use a fresh Sol 6.2 low and Luna 6 high context per condition per pair, 78 sessions in all.
Cycle over the six permutations of source, installed, local in that order, using the next
permutation on each task. Reverse that order within a task for Luna. Aim for four minutes
per session with a reminder after about six minutes 45 seconds. No output cap. Keep every
first submission, including agent errors, failed queries and cases with no Kast command.
Give no compiler feedback or second attempt. Reuse a build only for an identical diff on
the same pinned revision. Keep all agents separate from the grading checkout.

## Analysis

The primary result is a verified edit on **both** declarations. Require the exact patch,
a successful Kotlin build and the original 540 `:relation:contract` tests. Use the pinned
source target `eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d`. Compare local with source and
local with installed on the same tasks, separately by runner. Give two-sided exact McNemar
tests with Holm correction across these four comparisons. Count ties and report all three
condition scores. Do not count a shared session twice. This is a small, targeted probe.

Also report exact location sets by function type, missed callable references, skill and help
reads, sessions attempting any semantic command and sessions with a successful uses lookup.
Count inspection output in `o200k_base` tokens using the previous rules. Include documents
read on demand. Show both totals and medians, and count pairs with less output. Report task
and answer text separately. Do not infer latency, billing or the effect of a single feature
from a comparison of the combined changes.

### Editor correction during qualification

The negative control correctly failed at `CallbackWorkspaceAdmission.kt:33`. The first six
reference edits passed. In task 7 the compiler rejected the reference edit at
`CallbackInvocationFlowCanonical.kt:52`. Its `formal(this@canonicalProjection)` passed
the implicit receiver as a single argument. The editor handled only a `when` subject.
Before collecting any submissions we extended the first-body-line rule to a direct
argument. We retained the original diff with SHA-256
`f95e283797092cad719039086c9ab90b3ed400cad76070511442363b18630b8f`. No task, prompt,
agent responsibility or grading criterion changed. Reuse the earlier reference checks
only after confirming their patch identities.
