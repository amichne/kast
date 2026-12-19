---
type: Review
title: "Public naming review"
description: "Proposes self-describing names for the verdict and pack flows and for the other public CLI, MCP and JSON names, and records the decisions and what contract 20 changed."
resource: "repo://kast/reviews/public-naming"
tags: [kast, naming, protocol, cli]
timestamp: "2026-12-17T12:00:00Z"
source_revision: 1feed583db4cd6991f137316728a758debc21166
code_sources:
  - path: agent-tools/skills/kast/scripts/kast-recipe
  - path: agent-tools/skills/kast/recipes.md
  - path: docs/public/callbacks.mdx
  - path: docs/public/reference.mdx
  - path: docs/public/schemas/callback-effect-pack.schema.json
  - path: kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt
  - path: kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/PacksCheckDocuments.kt
  - path: kotlin/protocol/wire/src/main/kotlin/io/github/amichne/kast/protocol/wire/RelationFactWireDocuments.kt
  - path: kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PublicAffectedCauses.kt
  - path: kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PublicSitesDocuments.kt
  - path: kotlin/apps/coordinator/src/main/resources/io/github/amichne/kast/appserver/query/tools.schema.json
  - path: control-go/internal/frontend/run.go
---

# Public naming review

This review lists the public names that do not tell a reader what they do, and proposes a replacement for each one.
It changes no code. Each section is a decision for the maintainer.
The findings are in order of impact: the first sections affect every answer that an agent reads.

## Decisions

The maintainer decided these items on 2026-12-17. The next release swaps each name in one step, with no alias for the old name.

| Decision | Status |
| --- | --- |
| A callback effect pack becomes a declared effect set: `--declared-effects`, `kast declared-effects check`, `kast-declared-effects.json` with `files`, and effect files with `set` and `rules`. | Done in public contract 20. |
| The outcome `qualified` becomes `partial` in every public value, such as `status`, coverage type and `DECLARATIONS_PARTIAL`. | Done in public contract 20. Internal Kotlin types such as `OperationOutcome.Qualified` keep their names until a refactor that changes no contract. |
| `verdict` becomes `completeness`, `kast recipe verdict` becomes `kast recipe collect`, `verdicts` becomes `completeness_by_list`, and `VERDICT/` becomes `INCOMPLETE/`. | Done in the recipe shell and the CLI. These names are not part of the tool contract. |
| `completion` becomes `proof_model` with `id` and `declared_effect_sets`. Its `type` field, which had only the value `COMPLETE_ONLY`, is removed. | Done in public contract 21. The semantic header keeps its `completion` summary, because it reports the policy and the model of one reply. |
| `completeness.type`, `status`, `exhaustive` and `evidence_complete` become `completeness.state` and `completeness.gaps[]`. The counts stay beside the list. | Done in the recipe shell and the CLI. The gaps are `PARTIAL_REPLY`, `NOT_EXHAUSTIVE`, `FAILURES`, `OMISSIONS` and `EVIDENCE_INCOMPLETE`. The last name matches the existing `INCOMPLETE/` cause of `kast affected`, in place of the proposed `EVIDENCE_DEFERRED`. |
| The internal types `CallbackEffectRuleVerdict` and `DeclaredCallbackEffectVerdict` become `EffectRuleCheck` and `EffectRuleApplication`. | Done. The rename changes no contract. |
| One case per token kind: snake_case field names in requests and answers, SCREAMING_SNAKE enumerated values, and one owned type and spelling for the proof kind, the time limit, the work limit, workspace readiness and retention capacity. `LIMIT_REACHED` becomes `WORK_LIMIT_REACHED`, `TIME_LIMIT_REACHED`, `RESULT_LIMIT_REACHED` and `BYTE_LIMIT_REACHED`. | Done in public contract 24 (#1778). Operation identities such as `query.run`, installation and management records, and the coordinator and Host transport keep their spellings. |
| `--relation-production-only` becomes `--relation-sources=production\|test\|all`, `--relation-exclude-generated` becomes `--relation-generated=exclude\|include`, and the dispatch flags become `--impl-sources`, `--site-sources`, `--impl-generated` and `--site-generated`. | Done in public contract 24 (#1778). The old flags are usage errors. |
| JSON `sites` and `sites_total` and `--max-sites` become `uses`, `uses_total` and `--max-uses`. `kast recipe call-sites` and `dispatch-sites` are removed in favor of `kast uses` and `kast uses --dispatch`. | Done in public contract 24 (#1778). `callable_reference_sites` keeps its name. |
| `kast implementations --up` becomes `--supers`, and `--terminal=emit\|trace` becomes `--then=trace`. | Done in public contract 24 (#1778). |
| The other lower-impact names. | Deferred to a later change. |
| The MCP tool names. | Not needed. Kast removed MCP before 1.0.0 (#1785), so 1.x has no MCP tool name to freeze. |

## Criteria

A public name passes when it meets all four rules:

1. **Self-describing.** A reader can tell what the item does from the name alone.
2. **One concept, one name.** Two names never identify one concept. One name never identifies two concepts.
3. **Name and value agree.** A flag value never contradicts the flag name.
4. **One spelling per kind of token.** All field names use one case. All enumerated values use one case.

The repository already states rule 2 for prose in the [documentation guide](../../guidance/documentation.md#rules).
That guide also requires a glossary definition before a term becomes shared vocabulary.

## Summary

| Impact | Finding | Proposal |
| --- | --- | --- |
| High | `verdict` names five things and has no glossary entry. Its neighbors `complete`, `completion`, `coverage` and `qualified` overlap with it. | Use `completeness` for the answer state, `proof_model` for the model and packs. |
| High | `packs` names file globs, pack IDs and applied-pack records. Pack rules sit under the key `callbacks`. `BOUND` does not say that a query applies the rule. | Name the concept after the effect it declares. Give each of the three lists its own name. Name check outcomes by what a query does. |
| High | One concept has several spellings: proof kinds, limit codes, workspace readiness, and the case of field names. | One spelling per concept and one case per token kind, in one contract version. |
| Medium | Two flags take a value that contradicts the flag name. | Name the flag by the axis it selects. |
| Medium | Six nouns name a place that uses a symbol. | Keep `references` and `uses` with distinct meanings. Remove `call-sites` and `sites`. |
| Medium | The MCP tools `query_symbols` and `health_check` do not do what their names say. | Not needed: MCP is removed (#1785). |
| Low | Aliases, the word `recipe`, `--up`, the set stages, and a single-value enum. | See [lower-impact names](#lower-impact-names). |

## Dependencies between the changes

Some decisions must come before others. Do them in this order:

1. **Decide the spelling rules first** ([one spelling per concept](#one-spelling-per-concept)).
   Every wire rename below depends on them. If you rename a field before you decide its case, the field changes twice.
2. **Add the glossary terms** for `completeness`, `proof_model` and the effect-pack terms in `docs/glossary.json`.
   The documentation guide requires a definition before public prose uses a term.
3. **Change the wire contract, the recipe script, the skill and the public docs in one change**, and increase the public contract version (now 20).
   The recipe script reads the wire with `sed`. For example, `verdict_of()` matches the literal text `{"verdict":` and the field order up to `"evidence_complete"`.
   A rename that misses the script breaks every `kast find`, `kast callers` and `kast affected` answer.
4. **Rename internal Kotlin types at any time.** They are not public and have no order dependency.
   They are listed here so that the internal names do not keep the old words alive.

Decide whether old CLI names stay as aliases for one release. Hosted compatibility already requires exact contract equality,
so the wire names can change in one step. CLI flags in user scripts cannot.

## Answer completeness: replace "verdict"

### What "verdict" names now

| Where | Name | What it means |
| --- | --- | --- |
| Command | `kast recipe verdict QUERY_FLAGS` | Run `kast query`, read every page, and print all rows with one completeness summary. |
| Recipe JSON | `{"verdict": {type, status, exhaustive, failures, omissions, total, excluded_callback_calls, completion, evidence_complete}, ...}` | The completeness summary of one answer. |
| Recipe JSON | `"verdicts": {"supers", "overrides", "sites"}` | One summary for each list in a dispatch-sites answer. |
| Find option | `--fields verdict` | Print the summary of each use list. |
| Text output | `Verdict: complete, 12 rows` | The same summary as text. |
| Affected cause | `VERDICT/NOT_EXHAUSTIVE+OMISSIONS` | Every page was read, but the summary proves less than every use. |
| Tool descriptions | "the fixed COMPLETE_ONLY verdict" | The completion policy of a run. |
| Internal types | `SitesVerdict`, `CallbackEffectRuleVerdict`, `DeclaredCallbackEffectVerdict` | A completeness summary, a `packs check` rule outcome, and a rule application outcome. |

### Problems

- **The name says "a judgment", not "which judgment".** A reader cannot tell that it reports completeness.
  The public `use` page says "check the verdict before you say all or none", which explains it only by its consequence.
- **No glossary entry.** `verdict` appears in the skill, the public site and tool descriptions, but `docs/GLOSSARY.md` has no `verdict` term.
- **The command is named after its output.** `kast recipe verdict` differs from `kast query` because it reads every page.
  The name does not say that.
- **The summary repeats itself.** `verdict.type` and `verdict.status` both hold `complete` for a complete answer.
- **Five neighboring words overlap:** `complete` (a boolean in find and dispatch-sites answers), `completion` (the model and packs),
  `coverage` (exhaustive or qualified), `evidence_complete`, and `qualified`. A reader must learn how each differs from `verdict`.
- **The internal rule types use the same word for a different concept.** `CallbackEffectRuleVerdict` is a `packs check` outcome, not an answer state.

### Proposal

Use two names: one for whether the answer is complete, and one for what the answer assumes.

| Now | Proposed | Reason |
| --- | --- | --- |
| `verdict` (recipe JSON and text) | `completeness` | Says what it reports. |
| `verdict.type` and `verdict.status` | `completeness.state`: `complete`, `partial` or `rejected` | One field for one fact. |
| `exhaustive`, `failures`, `omissions`, `evidence_complete` | `completeness.gaps[]`: `NOT_EXHAUSTIVE`, `FAILURES`, `OMISSIONS`, `EVIDENCE_DEFERRED` | `PublicAffectedCauses.kt` already computes these gaps. A complete answer has no gaps. Keep the counts beside the list. |
| `verdicts` | `completeness_by_list` | Says that each list has its own state. |
| `--fields verdict` | `--fields completeness` | Same word as the JSON. |
| `VERDICT/NOT_EXHAUSTIVE+...` | `INCOMPLETE/NOT_EXHAUSTIVE+...` | Names the state, then the gaps. |
| `kast recipe verdict` | `kast recipe collect` | Says what it does: collect every page of one query. |
| `completion` (`type`, `model`, `packs`) | `proof_model` (`id`, `effect_packs`) | Says that it names the proof model. `basis` is taken: the glossary term "semantic basis" means the read state. |
| `completion.type: COMPLETE_ONLY` | Remove | It has one value, so it carries no information. Keep the policy in the tool descriptions as "complete-only policy". |
| `SitesVerdict` | `SitesCompleteness` | Internal. |
| `CallbackEffectRuleVerdict` | `EffectRuleCheck` | Internal. It is the outcome that `packs check` reports. |
| `DeclaredCallbackEffectVerdict` | `EffectRuleApplication` | Internal. It is what one applied rule does in a query. |

`partial` replaces `qualified` as the public word for an answer with a known minimum.
"Qualified" is accurate, but a reader must learn that it means "at least these rows".
This also changes the exit status text and the glossary term "qualified coverage".
That change has the largest blast radius in this review. Make it a separate decision.

For `kast recipe collect`, one alternative is `kast query --pages all`. It says the difference from `kast query` directly.
It needs the Go frontend to send that flag to the recipe script, so it costs more.

## Callback effect packs: replace "pack" where it is ambiguous

### What "pack" names now

| Where | Name | What it holds |
| --- | --- | --- |
| Manifest | `kast-packs.json`, key `packs` | Workspace-relative paths and globs of pack files. |
| Pack file | key `pack` | The pack identity: `id` and `version`. |
| Pack file | key `callbacks` | The rules of the pack. |
| Query flag | `--packs`, `--packs=ID,ID` | The pack IDs that a query applies. |
| Answer | `.completion.packs[]` | The applied packs, each with `id`, `version`, `sha256` and the rules it used. |
| Command | `kast packs check` | List each pack and what a `--packs` query does with each rule. |
| Model | `COMPILER_RESOLVED_DECLARED_EFFECTS_V1` | The model of an answer that applied a pack. |
| Attribution proof | `pack-rule` | A rule closed this in-place proof. |
| Rule outcome | `BOUND`, `COMPILER_PROVEN`, `CONTRADICTED`, `UNPROVEN`, `REJECTED` | What a query does with the rule. |
| Check qualification | `PACKS_REJECTED`, `RULES_COMPILER_PROVEN` | Why `packs check` exits 10. |

### Problems

- **One word names three lists.** `packs` holds file globs in the manifest, IDs on the command line, and applied records in the answer.
- **The rules have two names.** Every document, schema title and output calls them rules, but the pack file stores them under `callbacks`.
- **The flag does not say what it changes.** `kast callers --packs` does not tell a reader that the query uses declared callback effects.
  The model name already uses the self-describing words: `DECLARED_EFFECTS`.
- **`BOUND` does not say the outcome.** A `COMPILER_PROVEN` rule also binds to its function. `BOUND` means "a query applies this rule", but the name says only that the rule found its function.
- **`UNPROVEN` reads as "the rule is not proven".** A rule is a declaration, so it is never proven. The outcome means that the rule cannot close the open question, so a query does not apply it.
- **`REJECTED` has two levels.** A rejected pack failed to load. A rejected rule loaded but did not bind to exactly one function.
- **`PACKS_REJECTED` covers three outcomes.** It applies when a rule is rejected, contradicted or unproven. A reader looks for a rejected pack and finds none.

### Proposal

Keep "pack" for the versioned file unit. It has an ID, a version and a digest, so it is a pack.
Use "effect" for the concept, because the model name and the rule field `effect` already use it.

| Now | Proposed | Reason |
| --- | --- | --- |
| "callback effect pack" (prose) | "effect pack" | Shorter. The callback is the subject of every effect. |
| `kast-packs.json` | `kast-effects.json` | Names the content. |
| Manifest key `packs` | `files` | It holds paths and globs. |
| Pack file key `callbacks` | `rules` | Same word as every other surface. |
| `--packs`, `--packs=ID,ID` | `--effects`, `--effects=PACK_ID,PACK_ID` | Names what the query uses. The value placeholder says what the IDs identify. |
| `kast packs check` | `kast effects check` | Same word as the flag. |
| `.completion.packs[]` | `.proof_model.effect_packs[]` | Distinct from the manifest list and the flag. |
| `pack-rule` | `declared-effect` | Same words as the model. |
| `BOUND` | `APPLIES` | Says what a query does. |
| `COMPILER_PROVEN` | Keep | Already self-describing. |
| `CONTRADICTED` | Keep | Already self-describing. |
| `UNPROVEN` | `NOT_APPLIED` | Pairs with `APPLIES`. The `reason` field keeps the cause. |
| Rule-level `REJECTED` | `INVALID` | Separates a rule that cannot bind from a pack that cannot load. |
| `PACKS_REJECTED` | `RULES_NOT_APPLIED` | Says which rules and what happened. |
| `RULES_COMPILER_PROVEN` | Keep | Already self-describing. |

Risk: `--effects` alone can read as "show side effects". If that risk is too high, use `--declared-effects` and `kast declared-effects check`.
That choice is longer, but it matches the model name exactly.

## One spelling per concept

The wire uses four cases and several spellings for one concept. A client must match each spelling separately.
These examples come from `@SerialName` values and the authored query schema at the source revision.

| Concept | Spellings now |
| --- | --- |
| In-place proof kind | `compiler-scan`, `binary-contract`, `pack-rule` in answers. `SCAN`, `BINARY_CONTRACT`, `INLINE_PARAMETER` in `packs check`. `KOTLIN_INLINE_PARAMETER` in callback observations. |
| Time limit | `time_limit_reached`, `time-limit-reached`, `TIME_LIMIT` |
| Work limit | `work_limit_reached`, `work-limit-reached`, `WORK_LIMIT`, and `LIMIT_REACHED` for both limits in `packs check` |
| Workspace readiness | `workspace_not_ready`, `workspace-not-ready`, `WORKSPACE_NOT_READY` |
| Retention capacity | `retention_capacity_exceeded`, `retention-capacity-exceeded` |
| Field names | camelCase in requests (`maxResults`, `maximumDepth`, `expansionScope`). snake_case in answers (`next_cursor`, `excluded_callback_calls`). |
| Enumerated values | SCREAMING_SNAKE (`CALLERS`), kebab-case (`callback-in-place`, `reference-stale`) and lowercase (`complete`, `qualified`). |

### Proposal

- Use one case for all field names, in requests and answers. snake_case matches most answer fields, so it changes fewer names.
- Use SCREAMING_SNAKE for all enumerated values. Most values already use it.
- Give each concept one owned type and one value. For example, one `ProofKind` with `COMPILER_SCAN`, `BINARY_CONTRACT`, `INLINE_PARAMETER` and `DECLARED_EFFECT`, used by answers and by `effects check`.
  This also follows the repository rule that values with one meaning share one type.
- Give each limit its own value. `LIMIT_REACHED` in `packs check` merges the time limit and the work limit.

## Flags whose value contradicts the name

| Now | Problem | Proposed |
| --- | --- | --- |
| `--relation-production-only=production-only\|test-only\|production-and-test` | The flag name says "production only", but it accepts `test-only`. | `--relation-sources=production\|test\|all` |
| `--relation-exclude-generated=exclude\|include` | The flag name says "exclude", but it accepts `include`. | `--relation-generated=exclude\|include` |
| `--impl-production-only`, `--impl-tests-only`, `--site-production-only`, `--site-tests-only` (dispatch-sites) | Two flags for one choice. | `--impl-sources=...` and `--site-sources=...`, with the values above |

## Names for a place that uses a symbol

Six nouns name a place in source that uses a declaration: `references` (relation), `uses` (command), `call-sites` and `dispatch-sites` (recipes), `sites` (JSON key and `--max-sites`), and `occurrences` (output kind).
Two of the sets are different. `references` holds every compiler reference. `uses` leaves out imports, documentation links and callable references.

| Now | Proposed | Reason |
| --- | --- | --- |
| `--relation=references` | Keep | All compiler references. |
| `kast uses` | Keep | The filtered set. |
| `kast recipe call-sites` | Remove, or keep as a hidden alias | Same command as `kast uses`. |
| `kast recipe dispatch-sites` | Remove, or keep as a hidden alias | Same command as `kast uses --dispatch`. |
| JSON `sites`, `sites_total`, `--max-sites` | `uses`, `uses_total`, `--max-uses` | Same word as the command. |
| `--output=occurrences` | Keep | An output shape, not a set. |

The name `call-sites` also says "calls", but the list holds every reference except imports, documentation links and callable references. For a property, that includes its reads.

## MCP tool names

Kast removed MCP before 1.0.0 (#1785). The controlled edits are the CLI commands `kast edit add-declaration` and `kast edit replace-body`. No MCP tool name needs a rename.

## Lower-impact names

| Now | Problem | Proposed |
| --- | --- | --- |
| `kast check` and `kast diagnostic check` | Two names for one command. | Keep `kast check` in public docs. Keep `diagnostic check` for the JSON contract. |
| `kast implementations --up` | `--up` does not say "supers". | `kast supers`, or `--supers` |
| `kast recipe` (command group) and TRACE "a fixed recipe" | One word for a shell command group and a query stage. | Make every recipe command a first-class verb, as `kast callers` already is. Keep "recipe" for neither, or for one only. |
| `--with` and `--without` beside `--intersect` and `--minus` | `--with` (semi join) and `--intersect` are hard to tell apart. | `--matching` and `--not-matching`. This needs a reader test. |
| `--terminal=emit\|trace` | "Terminal" means "last stage". | `--then=trace`, with no value for emit |
| `--impact-seed` (query) and `--seed` (impact verb) | Two names for one input. | `--seed` in both |
| `kast describe --catalog=common\|complete` | `complete` here means the full catalog, not a complete answer. | `--catalog=common\|all` |

## Scope of this review

- It covers the CLI commands and flags, the recipe output, the MCP tool names, the pack file formats and the answer documents.
- It does not cover installation, `config` keys or management commands.
- It counts names in the source at the recorded revision. The installed build `0.0.5484` lacks the agent verbs, so the CLI inventory comes from `control-go/internal/frontend/run.go` and `kast-recipe`.
- It proposes names only. It does not measure whether agents read the new names better. An agent evaluation in `experiments/` could measure that before the wire change.
