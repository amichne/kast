# Review run d5: which part of d4's report presentation helps: pre-registration

Written on 2026-12-07, before any d5 episode ran. Nothing below changes after the first episode starts.

## Question

Run d4 changed two things at once. It gave the report as text in place of JSON, and it ended the report with a
request: "Check every use listed above against the change. Report each use that the change breaks as its own
finding, at that use's file and line." d4 found the omitted call in 44 of 44 cases, against 32 of 44 for d3's JSON
report. d5 separates the two parts. The answer chooses the direction for the rest of the Kast command surface:

- **Text form.** Replace JSON as the reply an agent reads, and remove the TOON format.
- **Request.** State what a result means for the task, in whatever format.

## Conditions

Five conditions, each one episode per case: 220 episodes. `review_placement.py run --conditions
plain,json,json-instructed,text,text-instructed` runs them.

| Condition | Report | Request after it |
| --- | --- | --- |
| `plain` | none | no |
| `json` | JSON, as in d3 | no |
| `json-instructed` | JSON | yes |
| `text` | text, as in d4 | no |
| `text-instructed` | text | yes, as in d4 |

`plain`, `json` and `text-instructed` reproduce the prompts of d3 and d4 byte for byte.

## Everything else is d4's

The cases are `cases/review-http4k-core-d3.json`, unchanged, digest
`b749bf0aae3e0822bc5d55d61f64b41b017b252f5604158b0072b3bbb0c03563`. Model `gpt-6.1-terra` at low effort, 4 at a time,
in an order shuffled with seed 20261210. The [validity and scoring rules](gate-d-preregistration.md) are unchanged.
The run is void when more than 4 of the 44 cases lose a valid episode in any condition.

## Analysis

Each comparison is an exact two-sided McNemar test on the cases that are valid in all five conditions.
`review_placement.py report` prints it.

Primary comparisons. Each is significant at p < 0.025, which splits 0.05 between the two:

- **F, the form:** `json` against `text`. Both have no request.
- **R, the request:** `json` against `json-instructed`. Both are JSON.

Secondary comparisons, which describe the run and decide nothing alone:

- `text` against `text-instructed`, the request given text.
- `json-instructed` against `text-instructed`, the form given the request.
- Each report condition against `plain`. `text-instructed` against `plain` repeats gate D.

## Decision

| F (text better) | R (request better) | Direction |
| --- | --- | --- |
| significant | either | Text form across the surface; remove TOON. Add a request only where a command knows its task. |
| not significant | significant | Typed replies state what a result means for the task. The format stays; TOON stays until other evidence. |
| not significant | not significant | d4's gain needs both parts. If `text-instructed` beats `json-instructed` at p < 0.05, follow the first row. Otherwise follow the second. |

A significant comparison in the other direction, where JSON or no request does better, stops that path.
