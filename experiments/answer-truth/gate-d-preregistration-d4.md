# Gate D, run d4: pre-registration

Written on 2026-12-07, after run d3 failed and before any d4 episode ran. The plan allows one change to how the
report is presented when the review ignores it; d4 is that change. Nothing below changes after the first episode
starts.

## The one change

In d3 the report listed the omitted call in all 44 cases, yet in each of the report arm's 12 misses every finding sat
at the changed declaration and named no call. The report arm received the report as JSON, with no statement of what
its lists mean for the change.

d4 gives the report arm the same report as text: one line per changed declaration, then the uses the diff does not
edit, each marked production or test. A declaration with no such use says so, and an unproven list says it may be
incomplete. The section ends: "Check every use listed above against the change. Report each use that the change
breaks as its own finding, at that use's file and line." It applies to every listed use and names no answer.
`review_placement.py run --presentation uses` selects it; `json` reproduces d3.

## Everything else is d3's

- Cases: `cases/review-http4k-core-d3.json`, unchanged, digest
  `b749bf0aae3e0822bc5d55d61f64b41b017b252f5604158b0072b3bbb0c03563`.
- The plain arm's prompt is unchanged. Both arms run again, 88 fresh episodes, so each pair shares one run.
- Model `gpt-6.1-terra` at low effort, 4 at a time, in an order shuffled with seed 20261209.
- The validity rules, the void rule (more than 4 of 44 cases lost), and the three scoring rules are
  [d3's](gate-d-preregistration.md).

## Decision

Gate D passes when the report arm finds the omitted call in at least 30 percentage points more paired cases, and the
exact two-sided McNemar p is below 0.05. If d4 fails, the plan's next row applies: the plain review already finds
the site, so agent review stops being the value pursued, and the work moves to test selection and proofs in CI.
