# Library value-flow evidence

Stage 0 captured the baseline. Stages 1–3 passed their recorded focused checks and source gates.
Stage 4 family-focused semantics and focused public consumers passed. Both Stage 5 source-gate runs failed.
Corrections and final acceptance remain incomplete. No candidate live replay, installation, release, merge, or publication occurred.

This report describes evidence captured on October 29, 2026.
Counts describe individual commands, not unique totals across overlapping commands.
Executed counts exclude skipped cases. Cached reports, setup failures, and zero selected cases do not establish RED or GREEN.

## Source identity and owners

| Source | Revision |
| --- | --- |
| Audited baseline | `a96e7a07d92dbb3c96893a16559b9e35da99a7c5` |
| Current-head implementation base | `acf966f5927dbb6a9d8bf38222161e1b65d61f5b` |
| Stage 1 source and schema correction | `2b586a68bd80fc6f08ae4b34e44c39e2936d7e66`, `0a90f0a428bf793f5e3bd4bbc395e57364f7b7ab` |
| Stage 2 source | `d9f58f37ba1c1d87b92dc0d19544badb0fc19918` |
| Stage 3 final source | `7920ab909df5ba2f7d1769fbe9f3fb093a559645` |
| Stage 3 final tree | `ba27ae6b400faa1d7be4d28e896ece0a8d2eb3e1` |
| Stage 4 semantic implementation | `20d551ee503d326508f61c4bc0c67a41a4dc7adb`, with per-run frozen manifests. |
| Stage 5 generated artifacts | `a09d85a666e8478427cd4adb2c546071d2a68b12` |
| Stage 5 first oracle corrections | `f12418692656b7ab0ec637665f006c2c89d7c5a4` |

[Relation contracts](../../kotlin/engine/relation/contract/) own typed relationships, paths, callback owners, conditions, and resource accounting.
[Native relation adapters](../../kotlin/adapters/intellij/relation/) bind those facts to exact K2 symbols and reviewed artifacts.
[Query contracts](../../kotlin/engine/query/contract/) keep ledger obligations and detached evidence.
[Protocol contracts](../../kotlin/protocol/contract/) and [query projections](../../kotlin/protocol/query/) preserve the same finite facts in public results.
[CLI schemas](../../kotlin/apps/control/) and their generated artifacts remain under their existing generators.
No second traversal engine or configurable rule language was added.

## Stage 0: freeze the independent questions

The consumer was `/Users/amichne/code/konditional` at `f191bc264fb18b65d54f228233d7630589fbaf37`.
The loaded Kast version was `0.0.3861`, with IDE build `262.10968.63`.
The exact workspace reported `READY`, `INDEXED`, and `SAVED_PSI_COMMITTED`.
These results describe the existing installation, not the candidate.

The original and augmented `schemaPipeline` questions stopped at `sortedBy` with `EXTERNAL_CALL`.
`stableNested` stopped after the callback field return with `UNSUPPORTED_RETURN`.
`recursiveMap` preserved execution and dependency-contract rejections.
Four historical callee inventories returned `CALLBACK_GRAPH_UNPROVEN`.
Twenty witness-section pages ended at `FINAL` with zero omissions. Page capture does not prove semantic completion.

The unchanged baseline passed 33 pure and 11 native cases, with zero failures or skipped cases.
The stage manifest keeps exact requests, responses, artifacts, source hashes, and independent destination anchors.

## Stage 1: scope return correspondence

`let` keeps the actual callback return and its nested path.
`also` keeps whole-receiver identity under an explicit normal-return premise.
Compiler callback invocation evidence and reviewed return correspondence remain separate authorities.
Callback output, abrupt completion, and tracked field content cannot substitute for the `also` receiver.

The native `let` positive first failed at `UNSUPPORTED_RETURN`.
The `also` positive first failed at `EXTERNAL_CALL`.
The abrupt-receiver negative exposed a forbidden normal result before the correction.
The final focused pure command passed 72 cases. The native command passed 38 cases.
Both commands had zero failures or skipped cases.

The first source gate exposed Pi schema drift.
After the generator correction, the gate returned `SOURCE_VALIDATED` at `0a90f0a428bf793f5e3bd4bbc395e57364f7b7ab`.
Its run-owned XML reports 2,892 executed cases, zero failures, and zero skipped cases.
Six disabled semantic-fixture or coverage tasks remain separate from these counts.
Live `stableNested` acceptance remains unproved.

## Stage 2: eager map input and output

The exact Kotlin `2.3.0` map rule preserves the existing `2.4.21` rule.
A selected element enters its compiler-bound callback formal with the complete component suffix.
The existing traversal crosses the actual callback body before output placement.
Whole-collection input means derived content, never identity with an element or the result container.

Twelve pure negative controls passed before the change.
The exact artifact positive then failed with `ARTIFACT_MISMATCH`.
The native chained-map positive failed with `EXTERNAL_CALL` after its constant and sibling controls passed.
Artifact mutation, false execution claims, and compact `EXACT` upgrades remain rejected.

The focused pure command passed 112 assertions but failed three `Detekt` checks.
The later repository gate passed after style corrections.
The native command passed 44 cases, and the committed-source rerun passed the same 44 cases.
All assertion runs had zero skipped cases.
The source gate passed at `d9f58f37ba1c1d87b92dc0d19544badb0fc19918`.
Candidate live replay remains not run.

## Stage 3: sorting, tuples, and association

Both schema pipelines reach the independent constructor argument through reviewed `sortedBy`, tuple, and `associate` operations.
Tuple slots and correlated map-entry slots remain distinct.
Duplicate or unknown keys keep the uniqueness premise.
A bounded compiler proof for complete distinct String literals removes only its matching premise.
Selector output cannot replace a sorted element. Constant association output cannot inherit unused input.

The unchanged native baseline passed two negative cases and failed both pipeline positives at `EXTERNAL_CALL`.
The first working candidate passed both pipelines and exposed the distinct-key assertion as a separate RED.
Later focused commands passed 24 key-proof/domain cases, 49 public-contract cases, and 12 schema cases.
The complete native relation command passed 66 cases. The hosted native command passed five cases.
A later structural command passed 71 pure cases and four native cases.
These commands overlap and have zero skipped cases.

The larger composed fixture grant is 8,388,608 bytes.
The unchanged baseline and candidate use the same source, assertions, and grant.
The original grant rejection remains a negative case. No resource invariant was weakened.

The final source gate returned `SOURCE_VALIDATED` at `7920ab909df5ba2f7d1769fbe9f3fb093a559645`.
Its fresh XML reports 2,096 passed cases, zero failures, zero errors, and zero skipped cases.
The count includes four CLI native-runner cases, not indexed K2 evidence.
Another 781 cached or unchanged XML suites remain excluded.
Fresh non-XML tasks report 458 Python passes and 152 Node passes with one Node skip.
The preflight reports 31 Python passes separately.
Mintlify and Pi schema parity passed after source-owned schema corrections.

## Stage 4: current family coverage

Eight pure admission negatives passed before all nine requested admission positives failed with `CALLABLE_MISMATCH`.
The corrected native baseline passed fifteen negative controls.
Eleven native positives then failed at their expected missing gates.
Later cases preserve their exact fixture and command identities in per-slice manifests.

| Family | Protected invariant | Current evidence and limit |
| --- | --- | --- |
| `mapValues` return | Actual callback return reaches VALUE only, with key-survival and normal-result qualifications. | Focused pure and native cases passed. Sibling and constant returns stay forbidden. |
| Nested callback parent | Exact declared parent admits the child call and keeps the parent result owner. | Matched baseline had two negative passes and two intended positive failures. Candidate passed all four. |
| Selected map entry | KEY and VALUE keep separate origins, actual formals, and stable-component premises. | Eight native entry cases passed. Metadata getters and JVM component helpers keep distinct artifact evidence. |
| destructuring prefix | Earlier component calls keep normal-prefix, slot-preservation, and unresolved getter obligations. | Cross-group negative first admitted a forbidden prefix. Exact declaration-range proof then passed pure and native controls. |
| Whole map | KEY and VALUE input mean CONTENT and remain DERIVED through getter projection and later returns. | Core retry passed 38 cases. Native retry passed 17 overlapping cases. Constant-output control passed. |
| `filter` | Receiver content reaches output only under predicate acceptance and normal-result premises. | Selection core passed 25 cases. Native selection retry passed nine overlapping cases after exact dispatcher correction. |
| `mapNotNull` | Actual callback return reaches an element only under the non-null premise. | Null, constant, and callback-input controls passed with the selection cases. No body shortcut supplies output. |
| `groupBy`, both overloads | Selector and transform owners stay distinct. Original or transformed values enter VALUE/Element. key evidence stays CONTENT. | Group core passed 44 cases. Four native and 25 public-contract cases passed. Final consumers passed. |
| `run`, receiver `run`, `with`, `apply` | Absent and present receivers remain typed. Actual anonymous receivers differ from dispatch receivers. | Core passed fifteen cases. Public contracts passed thirty cases. Native scope retry passed 25 cases, including resource and restoration controls. |

The selection public command passed 25 fresh cases: six protocol, four ledger, and fifteen projection cases.
The Whole-map CLI retry passed 22 cases under unchanged catalog limits after enum-schema sharing.
The later final CLI command ran 26 cases: 23 passed and three failed capacity assertions.
Its catalog used 1,050,753 bytes against the unchanged 1,048,576-byte limit.
Its capability document used 1,052,389 bytes and lacked process headroom.
The second CLI command passed 25 of 26 cases after exact source-range schema sharing restored catalog capacity.
The capability document still used 1,045,719 bytes against its 1,044,480-byte headroom threshold.
After GroupBucket schema sharing, the final consumer command passed 34 cases: 26 CLI, six protocol, and two query-projection cases.
Catalog capacity and capability headroom passed without limit changes.
The first composed group command passed two of three ledger cases.
Its failed assertion expected `MISSING_BRANCH` before satisfying the seed-path guard. The corrected fixture then passed.
Twenty-one copied protocol and projection cases were stale and contribute zero fresh assertions.
The corrected group command passed 25 fresh cases: four protocol, three ledger, and eighteen projection cases.
An inherited `CastSuccess` compact negative exposed an admitted view that needed `WITNESS_VIEW_MISMATCH`.
The corrected scope public command passed thirty cases: seven protocol, three ledger, and twenty projection cases.

Two normal-return resource negatives exposed a forbidden K2 analysis after spent work or expired time.
The contrasting normal-return case passed before correction.
The first command stopped at `Detekt` and counts as setup failure only.
The first scope native command stopped at a style gate with zero assertions.
The scope native retry passed 25 cases after the resource and restoration corrections.
Its cases comprise three guards, two restoration cases, eleven scope cases, and nine eager-family cases.
Main and native `Detekt` passed.
The contrasting dispatch-restoration negative passed once.
The actual callback-`this` positive first failed with `Unsupported(UNSUPPORTED_EXPRESSION)` and passed in the corrected native retry.

Public paths and compact findings must preserve CONTENT, origins, conditions, and unresolved siblings under `COMPLETE_ONLY`.
Focused correspondence never proves runtime execution, a callback count, container identity, or complete semantic coverage.
The final native snapshot contains 128 files, each matched to its saved manifest hash.
The full relation native regression ran 118 cases: 117 passed, one failed, and zero skipped.
The existing subtype-receiver assertion failed. A one-case pre-scope run reproduced the same failure.
The named receiver guard, receiver-read owner, and compiler-type proof had no diff from the Stage 3 source in that baseline checkout.
No unrelated source correction or weaker expectation was authorized.
The five hosted native query cases passed with zero failures or skipped cases.
Native regression acceptance remains failed because of the inherited subtype assertion.
Final consumer checks and the committed source gate passed.

The specification’s `LVF-04-02` remains open.
Minimal placement without recursion and nested-parent fixtures do not replace candidate live `recursiveMap` replay.
The consumer’s safe-call, Elvis, and recursion qualifications remain unproved for the candidate.
`phase4-acceptance-selector-audit.md` records case coverage, later corrections, and the inherited native failure.

## Stage 5: acceptance evidence and obligations

The unchanged generated-artifact controls exposed one intended Pi parity failure and separate Mintlify callable-reference drift.
The generator correction is committed at `a09d85a666e8478427cd4adb2c546071d2a68b12`.
Its focused command passed one fresh Pi case, callable-reference verification, and `verifyPublicKnowledge`.
Mintlify rendering passed. `phase5-generated-green.log` and `phase5-mintlify.log` preserve those results.
The scoped wiki lifecycle remains blocked. public projection success does not claim a canonical wiki refresh.

The first two clean source-gate runs returned `PROCESS_FAILED`.
Counts use fresh XML runner tasks only and exclude cached, unchanged, or absent tasks.

| Source revision | Executed | Passed | Assertion failures | Skipped | Excluded suites |
| --- | ---: | ---: | ---: | ---: | ---: |
| `a09d85a666e8478427cd4adb2c546071d2a68b12` | 2,555 | 2,554 | 1 | 4 | 82 |
| `f12418692656b7ab0ec637665f006c2c89d7c5a4` | 1,292 | 1,289 | 3 | 1 | 567 |

These overlapping runs have no combined unique count.
The first run kept 648 fresh suites. the retry kept 332.
Excluded suites contain 283 cases in the first run and 2,300 in the retry.
Both runs also had separate CLI executor failures from `OutOfMemoryError`.
Executor failures establish no product RED and do not appear as XML assertion errors.
Disabled semantic-fixture tasks and skipped cases supply no successful semantic evidence.
These source-gate counts establish no new indexed K2 or live-consumer proof.

The first query-protocol run passed 460 of 461 cases.
Its tuple oracle omitted the required `entryReadOrder` authority field.
The corrected expectation keeps the exact `DIRECT` shape and the existing negative cases.
The focused correction passed five projection cases and `Detekt` in `phase5-tuple-shape-green.log`.
The independent schema-oracle correction passed eight cases in `phase5-schema-oracle-green.log`.
Those corrections are committed at `f12418692656b7ab0ec637665f006c2c89d7c5a4`.

The retry exposed three assertion failures and another executor resource failure.
Two local-address schema cases used old expanded expectations or lacked the newly shared `sourceRangeCli` definition.
The CLI executor also failed during `PublicImpactSourceSchemaTest`, which reported one skipped case.
Their corrections passed thirteen focused schema cases and the final source gate.
The relation negative expected `CALLABLE_MISMATCH` after it changed one-callback `groupBy` from two to three type parameters.
That signature selects the transform overload identity but lacks its second callback formal, so the exact rejection is `FORMAL_MISMATCH`.
Only that family's expectation changed. every other family still needs `CALLABLE_MISMATCH`.
All five admission-negative cases passed in `phase5-overload-oracle-green.log`.
No production admission guard changed for this correction.

`phase5-source-gate-counts.json` and `phase5-source-gate-retry-counts.json` preserve task status, raw report hashes, failures, and skips.
The matching gate directories preserve receipts and logs.
Focused correction success does not turn either failed gate into a pass.
The inherited native subtype failure also remains explicit.

The user authorized installation. The final source gate passed before installation.
`install-rollback/manifest.json` records the saved launcher, control, and host archives for version `0.0.3861`.
Installation passed after the source-owned recovery path. Candidate live replay remains blocked.
The six frozen replay questions preserve original and augmented inputs, source identity, exact grants, and complete page capture.
The installed Stage 0 baseline cannot establish candidate behavior or general recursive JSON flow.

## Raw evidence and exact commands

The local evidence root is `/tmp/kast-library-value-flow-evidence`.
These local files are not portable repository assets.
Keep their hashes and source manifests when copying the report elsewhere.

| Catalog | Contents |
| --- | --- |
| `stage0-evidence.json` | Frozen live requests, responses, source and artifact hashes, and baseline XML. |
| `stage-report-draft.md` | Historical stage details, exact Stage 1–2 commands, and intermediate failures. Later corrections supersede earlier pending statements. |
| `phase3-final-evidence.json` | Stage 3 focused results and command provenance. |
| `phase3-current-counts.json` | Raw XML hashes, exact case names, failures, and stage-local counts. |
| `phase3-source-gate-retry-counts.json` | Fresh source-gate task groups and excluded cached reports. |
| `phase3-report-commands.txt` | Exact Stage 3 commands and working directories. |
| `stage5-live-replay-inventory.json` | Six original/augmented questions, exact grants, compiler identities, source hashes, and page requirements. |
| `stage5-live-replay-commands.txt` | Historical replay commands and frozen inputs, not executed candidate requests. |
| `phase5-generated-drift-evidence.json` | Initial generated-artifact drift controls and exact command provenance. |
| `phase5-focused-corrections.json` | Generated-artifact and tuple-oracle corrections, exact commands, and raw hashes. |
| `phase5-source-gate-counts.json` | First failed gate: fresh versus excluded XML, assertion failure, skips, and executor failure. |
| `phase5-source-gate-retry-counts.json` | Failed retry: exact source identity, fresh versus excluded XML, failures, and skips. |
| `phase4-current-counts.json` | Per-command counts, failure classifications, hashes, fresh task groups, and stale exclusions. |
| `phase4-inherited-subtype-failure.json` | Matching candidate and pre-scope subtype failure, plus unchanged-owner command evidence. |
| `phase4-selector-coverage-audit.json` | Changed test declarations, source hashes, exact case histories, and fresh-report links. |
| `phase4-command-audit.json` | Exact commands, working directories, completion status, and rollout line references. |
| `phase4-report-commands.txt` | Readable command catalog. |
| `phase4-group-final-helper-review.json` | Exact source spans, source/class hashes, helper bytecode, and limits of the `groupBy` review. |

Earlier source gates used `/Users/amichne/.codex/worktrees/library-flow-source-proof/kast`.
Stage 5 gates use `/Users/amichne/.codex/worktrees/library-flow-final-proof/kast`.
The command catalog records each focused command's actual checkout, including matched baseline and candidate comparisons.
The complete source-gate entry point is:

```sh
mise exec -- python3 .github/scripts/ci/source_validation.py
```

The table gives portable task and selector excerpts from recorded commands.
Use `mise exec -- ./gradlew` from the chosen source checkout.
Native commands also set `KAST_SEMANTIC_FIXTURES=true`.
These excerpts do not claim new runs or replace the full command catalog and source manifests.

| Stage | Essential task and selectors | Recorded outcome |
| --- | --- | --- |
| 0 | `:relation:intellij:nativeFixtureTest --tests 'io.github.amichne.kast.relation.intellij.NativeReviewedCallbackReturnTest' --tests 'io.github.amichne.kast.relation.intellij.NativeReviewedDependencyTest'` | Eleven native baseline passes. |
| 1 | `:relation:intellij:nativeFixtureTest --tests '*NativeReviewedScopeTest' --tests '*NativeReviewedCallbackReturnTest' --tests '*NativeReviewedDependencyTest' --tests '*NativeDeclaredEffectCallbackTest'` | Thirty-eight native passes at the Stage 1 source. |
| 2 | The same four native selectors at `d9f58f37ba1c1d87b92dc0d19544badb0fc19918`. | Forty-four native passes after Stage 2 cases were added. |
| 3 | `:relation:intellij:nativeFixtureTest --tests '*NativeReviewed*' --tests '*NativeDeclaredEffectCallbackTest'` | Sixty-six relation native passes. |
| 3 hosted | `:runtime:hosted:nativeFixtureTest --tests '*NativeReviewedValueQueryTest'` | Five hosted native passes. |
| 4 scopes | `:relation:intellij:detekt :relation:intellij:nativeFixtureTest --tests '*NativeReviewedNormalReturnBudgetTest' --tests '*NativeReviewedThisRestorationTest' --tests '*NativeReviewedScopeReceiversTest' --tests '*NativeReviewedEagerFamiliesTest'` | Twenty-five native passes and `Detekt` success. |
| 5 drift | `:cli:test --tests '*PiQuestionSchemaParityTest' :cli:verifyMintlifyCallableReference --continue` | One intended Pi failure and independent Mintlify drift. |

The pure, ledger, projection, schema, and per-family commands remain in the exact command catalogs.
Their selectors, working directories, hashes, and fresh task groups are necessary parts of each comparison.

The report received `ASSESSED` from pinned Vale 3.24.0.
The grade advisory remains because exact contract names and evidence qualifications preserve source meaning.
The glossary marks this historical report outside its terminology scope. This is not a complete terminology assessment.
The assessment does not establish reader comprehension.

## Final committed source gate

The source gate returned `SOURCE_VALIDATED` at `671c079a286c73ed90ba46aca8405e85685b8945`.
Its source tree is `f9d0a624e58662812bbbbb7baa7b41c411080dda`.
The exact command ran from `/Users/amichne/.codex/worktrees/library-flow-final-proof/kast`:

```sh
mise exec -- python3 .github/scripts/ci/source_validation.py --report-directory /tmp/kast-library-value-flow-evidence/phase5-source-gate-final
```

Fresh XML records 2,382 executed passes, zero failures, zero errors, and zero skipped cases.
The count includes 498 CLI cases and 479 relation-contract cases.
Another 795 historical suites contain 3,196 cases and contribute zero fresh assertions.
Separate non-XML tasks report 458 Python passes and 152 Node passes with one Node skip.
Six disabled semantic-fixture or coverage tasks do not establish native evidence.
The final focused corrections passed five overload cases and thirteen schema cases, with zero failures or skips.
These corrections changed test oracles only. They preserve exact rejection codes and malformed-schema controls.
`phase5-source-gate-final-counts.json` records raw hashes, task status, counts, and cached-report exclusions.

The Node skip concerns the Pi provider projection.
CLI runner output also skipped installed Pi conversion because `KAST_PI_PACKAGE` was absent.
Those results establish no installed Pi behavior.

## Installed candidate and live limit

Control and Host version `0.20261029.134441` came from the clean, source-validated commit `671c079a286c73ed90ba46aca8405e85685b8945`.
The source-owned command was:

```sh
mise exec -- bash packaging/install-checkout.sh persistent --idea-home '/Users/amichne/Applications/IntelliJ IDEA.app' --skip-codex-plugin
```

The first replacement returned `REGISTRY_REJECTED` and rolled back to `0.0.3861`.
Normal shutdown returned `REQUESTS_DID_NOT_RETIRE`.
`kast stop --force --json` retired owned requests and returned `HOST_RESTART_REQUIRED`.
The existing lifecycle inspection then returned `STATE_ADMITTED`.
The second installation reused the preserved candidate archives and succeeded. No second candidate build occurred.
`phase5-install.log`, `phase5-install-retry.log`, and `phase5-installation-evidence.json` preserve commands and outcomes.

The byte comparison matched all 15,503 Control files and all 39 Host files.
The public executable matched its archive entry. Four generated launchers matched the installation manifest.
`phase5-installed-byte-proof.json` records zero missing, mismatched, or archive files that are not regular.
The Host receipt and Control receipt bind the preserved archive digests in `installed-candidate/manifest.json`.
The saved prior payloads remain in `install-rollback/`. No restoration from those archives occurred.

IntelliJ displayed a successful Host reload notification, but this is not loaded-version proof.
The passive status read returned `HOST_UNAVAILABLE`. Loaded version remained `UNAVAILABLE` with `EPOCH_UNAVAILABLE`.
The fresh `schemaPipeline` acquisition returned `daemon-operation-lifecycle-plugin-unavailable` at the runtime interface.
Its preparation receipt returned `PLUGIN_UNAVAILABLE` at `OPENING`.
That rejection is setup evidence, not a semantic RED or GREEN.
No candidate impact query, retained witness page, or consumer acceptance case ran.

The UI tool returned `cannotClickOffscreenElement` for the restart route and supplied no screenshot.
Normal action-search keystrokes did not expose a restart action. No forced IDE termination occurred.
The normal IDE restart remains necessary before loaded Host identity and live replay can continue.
The six frozen questions remain separate and preserve their source hashes, original grants, and exact destination anchors.
The next run must get fresh compiler references after the restart. It must not reuse historical epochs or retained result identities.

The inherited subtype assertion and blocked wiki lifecycle remain unresolved.
Neither installed bytes nor the passing source gate establishes complete semantic acceptance for stages 4–5.
