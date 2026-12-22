# Review run d6: gate D with a small agent of another family: pre-registration

Written on 2026-12-21, before any d6 review ran. Nothing below changes after the first episode starts.

## Question

Runs d4 and d5 used one agent, `gpt-6.1-terra`. With a report and a request to check each listed use, it found the
omitted call in 44 of 44 cases. Without a report it found 23 or 24. d6 asks whether Haiku 5.5 shows the same gain.

## Cases

The file is `cases/review-http4k-core-d6.json`, with digest
`681b037350ece65d4768bf69d024a571b9715c9609cc59a980472b647cac3479`. It holds the 44 cases of
[run d3](gate-d-preregistration.md). The edits, the diffs, the omitted calls and the enclosing declarations are the same.
Only the reports are new. Kast 0.0.5729 made them with `kast-recipe affected --relation-in core/core`, because `run`
refuses the old report shape. All 44 list the omitted call. 29 are complete and 15 are
partial.

## Episodes

- Haiku 5.5 at low effort runs through Claude Code 2.1.354 in print mode. It has the `Bash`, `Read`, `Grep` and `Glob`
  tools. The findings follow the schema of `review_placement.py`.
- Three conditions run once for each case: `plain`, `text` and `text-instructed`. That is 132 episodes, in an order shuffled
  with seed 20261221. The prompts are those of `review_placement.py`, without a change.
- Each episode has its own copy of http4k with the diff applied. No episode can reach Kast, this repository or the expected
  answers.
- An episode is invalid if the agent exits with an error, gives no findings that follow the schema, or names Kast or this
  repository in a command. If more than 4 of the 44 cases lose an episode, the run is void.
- Three smoke episodes, one for each condition, checked the runner before this file was committed. They do not count, and
  the same three jobs run again.

## Scoring and analysis

The scorer is the one of d3, without a change. Each comparison is an exact two-sided McNemar test on the cases that are
valid in all three conditions.

- **Primary, gate D:** `plain` against `text-instructed`. The gate passes with a gain of at least 30 percentage points and
  p < 0.05.
- **Secondary:** `plain` against `text`, and `text` against `text-instructed`. They show whether the report alone or the
  request gives the gain.
- The result also gives the findings and the cost of each condition.

If `plain` misses fewer than 14 of 44 cases, a gain of 30 points is not possible, and the gate cannot pass for this agent.

## Amendment, 21 December 2026, after 15 of 132 episodes

The run stopped because `review_placement.py` could not present one kind of report entry. The new reports also list a
declaration that a changed function overrides, and that entry has no line range. It occurs in 7 of the 44 cases.
The text now describes such an entry in the words that `kast-recipe affected` uses.

- The change affects only the report prompts of those 7 cases, which could not be made before. All other prompts are the
  same, byte for byte.
- The author had seen the results of the 15 recorded episodes: 4 of 5 `plain`, 4 of 4 `text` and 6 of 6 `text-instructed`
  found the omitted call. These 15 count.
- Episodes that had started but had no recorded result run again. Nobody read their results.
- The cases, the scorer, the analysis and the pass rule do not change.
