# Blind review of Kotlin migration plans

Locked on 20 December 2026 before the first review submission. This is a separate development
experiment after [agent navigation](agent-navigation.md) and [scoped edits](agent-migrations.md).
The review asks whether an agent can stop a wrong caller change while approving a valid one.
It does not run a build or give the agent a tool-generated report.

## Selection

Use the same pinned http4k checkout and [frozen compiler answers](compiler-oracle.md). For each
name of a compiled production declaration in `core/core`, collect the distinct lines calling any
production declaration of that name in the module, including tests and fixtures. Exclude all names
used by earlier navigation or edit tasks. The three edit names already occur in the navigation tasks.

A declaration qualifies with two to 24 distinct call lines and at least one other line calling a different
declaration of the same name. Use every eligible name exactly once. Pick the declaration with the
smallest rank for that name. This selects 34 names. Substitute one line on exactly 17 plans, replacing
a true call with a real call to another declaration that does not also call the target on that line.
Leave the other 17 plans intact. Sort each proposed list by full path and line string.

[The generator](agent_review.py) orders strings by SHA-256 of `review-20261220/PURPOSE/VALUE`.
For `target`, `substitute` and `order`, VALUE is the compiler probe ID. Use the first half of the
substitution order. For `omit/ID` and `add/ID`, VALUE is a candidate call location. Take the first in
each order. Group consecutive targets in the [presentation order](agent-navigation/review-packets.tsv)
into 17 packets of two. The participant sees the proposals, never their labels as valid or faulty.

## Procedure

* Run one fresh Sol 6.2 low and one fresh Luna 6 high session per packet per arm. Alternate which
  arm starts first within each model across packets. No rerolling and no pooling across models or stages.
* Compare source tools with the same tools plus optional Kast. The latter prompt gives brief usage
  guidance based on the proposed skill change. The installed CLI stays on main. Neither arm gets an
  initial Kast answer. Keep the same scope, static binding rules and soft four-minute target. No output cap.
* Require the exact symmetric difference between the proposed and true locations for each target.
  Order does not matter. A correct unchanged plan needs an explicit dash. An unknown answer never earns
  credit. Preserve the first submission and use the strict navigation format rules.
* The primary outcome is **both plans correct in a packet**. Report paired packet wins, losses and ties.
  Use the two-sided exact McNemar test on discordant packets per runner. Report both raw p-values and
  Holm-adjusted values across the two runners. These describe a small, intentionally selected set of
  names in one repository. Shared APIs can correlate packets.
* Also report exact corrections of faulty plans, false alarms on clean plans, unanswered questions,
  inspections, actual Kast use, and the volume of returned tool output. Count each merged stdout and
  stderr response with the locked `o200k_base` tokenizer before any outer client truncation. Sum by
  packet and by arm. Exclude instructions, model messages, tool call arguments and submissions.
  These counts cannot establish billed token use, cost or latency.

## Labelled repeat

Added after observing the first 17 paired packets, before starting any repeated packet.
In the original presentation, 17 of Luna's 23 source errors and all five of its Kast errors differed
from the required set only by including the declaration header. On three plans the declaration's
line also contained a call to a different declaration and was explicitly in the proposed list.
Those locations really did require removal.

For a sensitivity check, keep a strict answer or one with exactly the unneeded header added, preserving
all other errors. This changes Luna's perfect packet counts from 4 → 14 to 12 → 17. It leaves Sol at 17 → 17.

Run the same packets with fresh participants in both arms. Keep the plan, lists, labels, order, tools,
optional guidance, scoring and analysis fixed. Label the target separately and indent only proposed
callers. Tell both arms what those labels mean, including how to handle a line that appears in both.
Use `--clarified` and `clear01` through `clear17`. Report this repeat separately and treat it as exploratory.
These are the same tasks. A difference across passes can also reflect session variation.
