# Campaign trial ledgers

These ledgers pin the paired trials of three rounds of the 2026-11-26 agent campaign: E1b, E7 and E8.
They keep only counts, grades, receipt flags, token totals, times and costs.
They exclude answers, task text, paths, transcripts and provider identifiers.
The raw Promptfoo exports stay private. Each ledger records the SHA-256 of every export that it projects.

[`corpus-funnel.mjs`](../../corpus-funnel.mjs) produces each ledger and reads it back:

```sh
node corpus-funnel.mjs ledger e8 EXPORT.json [EXPORT.json ...] --output history/campaign-ledgers/e8.json
node corpus-funnel.mjs report history/campaign-ledgers/e8.json
```

## What the report measures

The report places each Kast-arm trial at one stage, and records whether its answer has the expected set:

| Stage | Meaning |
| --- | --- |
| `ERROR` | The participant failed or did not finish. The pair measures the harness, not Kast. |
| `UNOBSERVED` | The export lacks the call or receipt counts that the stage needs. |
| `NOT_CALLED` | The participant made no `kast` or `kast_recipe` call. |
| `INCOMPLETE` | The participant called Kast and received no complete receipt. |
| `COMPLETE` | At least one call returned a complete receipt. |

A grounded answer is a `COMPLETE` trial whose reply contains the expected set as its first JSON array.
The grounded comparison pairs it with the source arm's answer under the same reading.
The report also gives the strict harness grade and the format-insensitive grade.

Each model has its own decision. A pair with an `ERROR` trial is listed in `infrastructurePairs` and excluded from the decision.
The `allPairs` tally counts that trial as a failure. The panel totals support comparison with earlier results; they make no decision.
Cost and time are totals over pairs where both arms gave the expected set. Any unknown value makes the total unknown.

## Recorded results that the ledgers reproduce

[`corpus-funnel.test.mjs`](../../corpus-funnel.test.mjs) checks these values. They come from the campaign journal and the [E8 pre-registration](e8-preregistration.md), not from the funnel code.

| Round | Tally | Kast only correct (b) | Source only correct (c) |
| --- | --- | ---: | ---: |
| E1b | strict, all pairs | 3 | 6 |
| E1b | format-insensitive, all pairs | 5 | 7 |
| E7 | strict, all pairs | 4 | 8 |
| E7 | format-insensitive, all pairs | 5 | 3 |
| E8 | format-insensitive, admitted pairs (registered primary) | 11 | 1 |
| E8 | strict, admitted pairs | 11 | 2 |

A separate projection of the same exports agreed with these ledgers on every field.
The only difference was the count convention for a tool that a participant was not offered.
The ledgers count those calls as zero, and an offered tool without a count as unknown.

## What the funnel adds

Under the grounded metric, E8's panel is b = 11, c = 7, not b = 11, c = 1.
Sonnet gave 5 of its 17 correct Kast-arm answers without a Kast call, so its grounded tally is b = 3, c = 6.
Only Luna's grounded gain is significant on its own: b = 8, c = 1, one-sided p = 0.020.
No E8 trial with a complete receipt gave a wrong answer.

In E1b, 11 of Luna's 15 Kast-arm trials ended `INCOMPLETE` with a wrong answer.
In E7, 5 of Luna's Kast-arm trials made no Kast call, and each answer was wrong.

## Reduced export sample

`export-sample.json` has the shape of a Promptfoo export, with eight rows reduced from real trials.
It covers each Kast-arm stage, and a correct and a wrong answer where those differ.
Its ledger, `export-sample.expected.json`, was derived by hand from the stated rules, independently of the projection.

## Limits

- The ledgers cover call-site and caller questions on `ktfmt` and Spring Framework with three low-effort models.
- A `COMPLETE` trial with a wrong answer can be a false completion or a misread receipt. The ledger cannot distinguish them; review the private transcript.
- The call-site oracle and the E8 case builder are not yet in this repository.
