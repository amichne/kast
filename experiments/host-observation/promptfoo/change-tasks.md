# Upstream `ktfmt` change tasks

Each participant edits a private `ktfmt` checkout at the revision in `change-cases.json`. The grader reads the saved files. Each cell retains the patch, compiler logs and a source-free participant receipt.

## Freeze the oracle

Run `:ktfmt:test` in a clean private clone with the pinned JDK. From the Promptfoo directory, generate the manifest and run the deterministic grader checks.

```sh
node change-freeze.mjs /path/to/clean/ktfmt /path/to/e9/oracle.json > frozen.json
node --test change-grader.test.mjs
```

The freezer requires nonempty target sites that agree with the E9 bytecode census. It records JVM owners and descriptors, enclosing callers, mapped invoke positions, and source lines in main and test classes. The paragraph-indent case also protects the local function compiled as `scan$newParagraph`. The render-source case protects direct calls to external JVM owners with the shared name.

## Run a cell

Point `KAST_CHANGE_CORPUS` at the clean corpus checkout. Prepare a separate clean clone at `$KAST_CHANGE_POOL/ktfmt` for the warm Host. The source arm gets a fresh clone under the pool. The Kast arm leases the warm slot exclusively and restores its tracked edits after each trial.

Set `KAST_CHANGE_FROZEN` to the oracle manifest, `KAST_CHANGE_CASES` to comma-separated case IDs, `KAST_CHANGE_REPEAT` to the repeat number, and `KAST_CHANGE_OUT` to a fresh existing directory. Use `KAST_CHANGE_MODE=pilot` for source admission and `KAST_CHANGE_MODE=paired` for both arms. Supply the installed binary, champion skill and recipe with `KAST_EVAL_KAST`, `KAST_CORPUS_SKILL` and `KAST_EVAL_RECIPE`. The corpus launcher's Pi auth and catalog settings apply. `KAST_CHANGE_SPEND_DEADLINE` accepts an ISO timestamp.

```sh
promptfoo eval -c change.config.mjs --no-cache --no-share --no-write \
  --max-concurrency 1 --filter-pattern ' / gpt-6-luna / ' -o "$KAST_CHANGE_OUT/luna.json"
```

Repeat for Sol and Sonnet. Retain infrastructure failures and give retries new directories. Pass all selected per-cell `result.json` paths to `node change-report.mjs OUTPUT_DIR FILES...` to score the paired ledger with the corpus funnel.

## Interpret the checks

Both arms get current-file reads, paged regex search, existing Kotlin file edits and bounded production compilation. Kast adds the pinned skill, queries, recipe and diagnostics. The harness prepares the production compile before the participant clock starts. The final grader forces the module compile, test compile and all original tests. Participant compile counts exclude preparation and grading.

A pass requires the requested declaration, new JVM signature, preserved sibling declarations and bindings at the original sites, and the same passing test identities. Paragraph-indent also checks the eight zero arguments and probes the returned paragraph with nonzero indents. A compiled edit with failing tests can still yield an independent bytecode comparison.

Line correspondence permits insertions and wrapping. Moving calls between methods or changing invoke ordering can fail this rename-oriented grader. E9 covers mapped JVM invokes. Reflection, runtime dispatch and inlined-only uses outside the line map remain outside that evidence.

Grounded scoring requires an oracle pass and, on the Kast arm, a complete pre-edit receipt for the target's call sites. Final diagnostic coverage with zero participant compiles is a separate measure. A well-typed call can resolve to the wrong same-named declaration.

For a signature change that must preserve the original caller bindings, set `KAST_CHANGE_AUDIT_FINAL=1` to record the participant's post-edit sites. The evaluator binds each complete site response to the selected declaration and the private workspace. A final check must use the last saved edit and include each original mapped member site exactly once. A fresh direct occurrence query or the skill's `call-sites` command can supply the rows. A clean diagnostic or a count alone cannot establish that the original calls still invoke this member.

The release-candidate recipe also supports `call-sites --name NAME --file PATH --line LINE`. It resolves the exact declaration on the current read basis. The editable adapter records a private bookkeeping read for this selector so it can verify the anchor even though the call-sites output itself contains only the sites and verdict. Its overhead is included in participant time. A receipt from an earlier edit can provide evidence of a repair in progress. Only a receipt on the final edit qualifies as final verification.
