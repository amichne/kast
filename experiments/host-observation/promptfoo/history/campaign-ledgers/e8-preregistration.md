# E8: Held-out call-site questions where text search fails, with a bytecode oracle

This record is copied unchanged in substance from the campaign journal of 2026-11-26.
The ledger for this round is [`e8.json`](e8.json). The case builder `build_e8_cases.py` and the E6 oracle are not yet in this repository.

Registered 2026-11-26 before any E8 participant trial. The grader controls had already run: 45 of 45 correct.

## Question

E6 found that text search gives the exact call-site set for 1 of 157 `ktfmt` declarations whose name is shared. Kast gives it for 153. Does that capability give low-effort agents a distinct correctness advantage on such questions?

## Cases (held out)

- **Selection:** the fixed rule in `build_e8_cases.py` over E6 rows: shared name, Kast exact, 2 to 12 oracle sites, and the call-form text baseline wrong. Rows are sorted by file and line, and every second one is taken, giving 9 cases.
- No E8 case was used to design `kast-recipe` or any guidance.
- **Expected sets:** the `javap` invoke oracle, recomputed in the builder independently of Kast.
- **Near miss:** a text-search call-form site absent from the oracle.
- **Suite:** `ktfmt-shared.json`, `ktfmt-shared` (pinned `ktfmt` `adee029`).

## Design

- **Models:** Luna, Sol and Sonnet, all at low effort.
- **Arms:** `source` and `kast`. The Kast arm has `kast`, `kast_recipe` and the PR #1466 skill inline, on the harness of PR #1463 at `5ad7d17064` plus this suite.
- **Repeats:** 2 per case × model × arm, giving 108 trials. Repeat *i* pairs with repeat *i*.

## Measures

- **Primary:** exact-set correctness, read format-insensitively as the first JSON array in the reply. E1 through E7 showed that formatting alone (fences, a stray brace, trailing prose) failed correct answers. The construct under test is correctness, so this grader is fixed as primary before any data.
- **Secondary:** the strict harness grade, adoption, grounded completion and tokens.
- **Primary test:** panel discordant pairs, b (Kast-only correct) against c (source-only correct), with a one-sided exact sign test.

## Predictions

1. b > c with p < 0.05 for the panel.
2. Kast-arm correctness is at least 70% and source-arm correctness at most 40%, pooled.
3. b ≥ c for every model.

## Result

There were 108 trials. One Sol Kast-arm trial (`reflow-348`) ended in `PI_PROVIDER_ERROR`, an infrastructure failure, so its pair is excluded as registered.

| Model | Kast arm correct | Source arm correct | b | c |
|---|---|---|---|---|
| Luna | 17/18 | 9/18 | 8 | 0 |
| Sonnet | 17/18 | 15/18 | 3 | 1 |
| Sol | 17/17 scored | 18/18 | 0 | 0 |
| Panel | 51/53 (96%) | 42/54 (78%) | **11** | **1** |

- **Primary, format-insensitive:** b = 11, c = 1, one-sided sign test **p = 0.0032**. Prediction 1 holds.
- **Strict harness grade (secondary):** b = 11, c = 2 with the infrastructure pair excluded, still p < 0.05.
- **Prediction 2 is mixed:** the Kast arm is at least 70% (holds), but the source arm is 78%, not at most 40% (fails). Agents that read source do far better than raw text search, so E6's text baselines overstate the gap that agents face.
- **Prediction 3 holds:** b ≥ c for every model (Luna 8 ≥ 0, Sonnet 3 ≥ 1, Sol 0 ≥ 0).
- **Per model:** Luna's gain is significant on its own (p = 0.0039). Sonnet's gain (3 against 1) is not. Sol is at ceiling in both arms.

**Conclusion.** For call-site questions about a declaration whose name is shared, low-effort agents with Kast and the pushed-down `kast-recipe` answer correctly significantly more often than the same agents with source tools. The answer key is the bytecode oracle, on held-out cases. The gain is concentrated in the weakest model.

**Scope:** one repository (`ktfmt`), Kotlin `main`, nine cases, two repeats, and one task family.

## Decision

If prediction 1 holds, report that Kast gives low-effort agents a distinct correctness value on call-site questions among same-named declarations. Its scope is one repository and its Kotlin `main` source, graded against a bytecode oracle. If it fails, report which models and cases drive the result.
