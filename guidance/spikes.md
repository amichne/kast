---
type: Engineering Guide
title: "Spikes"
description: "Read before you start, replay, extend or end speculative work on a feature."
resource: "repo://guidance/spikes.md"
tags: [kast, guidance]
timestamp: "2026-12-31T23:59:00Z"
source_revision: 42eb5c822caaee94f9db6b8dcfa2168fa9152458
code_sources:
  - path: .spikes.toml
  - path: config/knowledge/spikes.py
x-slopsentral-claims: |
  claim spike-register "`.spikes.toml` is the only register of spikes, and the check refuses a `spikes` directory without an entry."
    in guidance/spikes.md#start-one
    pins symbol config/knowledge/spikes.py::check
    pins symbol config/knowledge/spikes.py::REGISTER
  claim spike-life "A spike expires at most 30 days after its measurement."
    in guidance/spikes.md#keep-it-or-end-it
    pins symbol config/knowledge/spikes.py::LONGEST_LIFE
    pins symbol config/knowledge/spikes.py::spike
---

# Spikes

A [spike](glossary.md#experiment-and-spike) answers one question about a feature that we might build. It compares two or more arms, and one command replays it.

## Start one

`.spikes.toml` is the only register of spikes, and the check refuses a `spikes` directory without an entry.

1. Look in `mise run spikes list`. Improve a spike that asks a similar question. Do not add a second one.
2. Put the code in `spikes/NAME` in the directory of its domain, such as `kotlin/host/spikes/NAME`. Use `control-go/spikes` only for Go code of Control: the bootstrap release takes its tag from the tree of `control-go/`, so each change there makes a new release.
3. Write one `AGENTS.md` with the reason for the question, the findings and the conditions to continue.
4. Make one command. It gets a work directory as its last argument, and it prints each result as `RESULT name=value`. Use a result that is equal in each replay, such as an answer or a count. Print a duration as ordinary text.
5. Add the entry with the question, the arms, the issue, the subject and the command. Then run `mise run spikes format`.

The check limits the number of spikes, their lines and their guide. When you reach a limit, make the question smaller. Do not raise the limit. No test, build or product code can depend on a spike.

## Replay it

`mise run spikes run NAME` runs the comparison and validates each result against the register. It prints `REPRODUCED`, or `CHANGED` with each difference.
Add `--accept COMMIT` to record new results. COMMIT is the commit that built the Kast you used.
`mise run spikes list` shows how many commits changed the subject since the measurement. When that is not zero, replay the spike before you rely on it.

CI does not replay a spike. It runs `mise run knowledge`, which includes `mise run spikes check`.

## Keep it or end it

A spike expires at most 30 days after its measurement. The check compares the expiry with the date of the commit, so one commit always gets one result. After that day it fails, and one of these two actions ends the failure:

- **Keep it:** replay it and accept the results. This gives it 30 more days. Do not edit the dates by hand.
- **End it:** `mise run spikes retire NAME` deletes the code and the entry. State the decision in its issue first. Git keeps the code.

When a spike succeeds, build the feature in its module with ordinary tests, then retire the spike. Do not move the code of the spike.
