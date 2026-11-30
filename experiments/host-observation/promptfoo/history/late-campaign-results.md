# Held-out evaluations at the November 29, 2026 stop

Call-site results report exact source answers and grounded Kast answers. A grounded answer requires the exact caller set and a complete receipt. The comparisons use five paired repeats per admitted case and a one-sided exact sign test. The pilot selected for source difficulty, so the results apply to these cases.

| Suite | Admitted cases | Luna | Sol | Sonnet |
| --- | ---: | --- | --- | --- |
| ktfmt-java-overload-signatures | 1 | 0/5 → 0/5 | 0/5 → 0/5 | 0/5 → 0/5 |
| ktfmt-psi-direct-properties | 2 | 2/10 → 6/10 | 0/10 → 10/10 (p=.000977) | 0/10 → 10/10 (p=.000977) |
| ktfmt-jdk-append | 1 | 2/5 → 0/5 | 5/5 → 4/5 | 5/5 → 2/5 |
| ktfmt-stdlib-fresh-receivers | 2 | 2/10 → 10/10 (p=.003906) | 10/10 → 10/10 | 4/10 → 10/10 (p=.015625) |

The fresh-receiver suite favored Kast for Luna and Sonnet. Every Kast attempt received the exact caller set. Two text heuristics devised after reviewing the misses also solved both cases. The Java overload suite admits one declaration with an independently confirmed empty caller set.

## ktfmt signature change

The line-scoped editing panel offered the same editor in both arms. All 30 patches compiled and passed 927 tests. The independent grader rejected 21 patches for changed bindings. Sol passed 4/5 with source and 5/5 with Kast, with one Kast-only grounded pair (p=.5). Luna and Sonnet passed 0/5 in each arm. This comparison leaves the effect of changing the default editor unknown.

All three protected-peer control patches passed 927 tests and kept the target member's eight call sites. Querying the protected local function found an extra invocation, 25 sites against the expected 24. The value control preserved both site sets and failed the nonzero-indent runtime probe. Across 75 archived Kast trials, 16 contained an exact final member receipt and zero contained an exact final local receipt. The peer-guidance comparison stopped before a complete round and yielded no decision.

## Recipe correctness

Filtering aliased imports restored the compiler-verified caller set for the affected coroutines flow declaration, reducing seven reported lines to five. Repeating the requested fields on each library-symbol page restored signatures from 45 of 312 rows to all 312, including all four target declarations. The pagination participant panel did not meet its promotion rule.
