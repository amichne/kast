# Query Kotlin with the public CLI

This contributor reference states the contract of `kast query` and its related read commands.
Users start with the [CLI reference](public/reference.mdx). Agents use the [Kast skill](../agent-tools/skills/kast/SKILL.md).
The Host in IntelliJ IDEA supplies semantic authority for the exact workspace root.

## Discover and plan

Use the installed package to discover the active interface:

```sh
kast describe
kast describe query --section input --pointer '' --json
kast describe query --section output --pointer '' --json
kast describe query --section examples
kast query plan --name OrderService --in services/orders
```

Discovery reads packaged contracts.
Schema pages default to 16 entries and 16384 bytes. Follow returned JSON Pointers and cursors to inspect more.
Omit `--pointer` to export the full schema into a file.
Use `--json` for JSON pipelines; progress and diagnostics stay on stderr.
Planning admits a request and reports `REQUEST_SHAPE_ONLY` advice with `NOT_MEASURED` estimates.
These commands do not prepare a workspace or start the Host.
A plan does not prove workspace readiness or semantic completion.

## Submit one query

Use flags for a common query shape:

```sh
kast query --name OrderService --in services/orders --source-set main \
  --fields name,signature,location --retain
```

Use `--workspace PATH` when the current directory differs from the target workspace.

Exact-name discovery can return several overloads.
Examine the owner, signature, and location before you select an issued exact reference.
The `--in` option restricts discovery, without a restriction on later relationship expansion.

A script that you commit can name a declaration by its key instead:

```sh
kast query --name OrderService --kind class --fields key --json --jq '[.document.items[].key]'
kast query --key v1:class:com.example.orders.OrderService --relation type-uses
```

`--key` accepts `--in` and `--source-set`, and rejects `--kind`, `--name-match`, and `--locals`.
The [contract](../kotlin/apps/coordinator/docs/public-query-contract.md#declaration-keys) defines the key format.

For the full grammar, submit one public argument document:

```json
{
  "request": {
    "type": "RUN",
    "source": {
      "type": "SEARCH_DECLARATIONS",
      "declaration_name": "OrderService"
    },
    "terminal_step": {
      "type": "EMIT",
      "output": {
        "type": "SYMBOLS",
        "fields": ["NAME", "SIGNATURE", "LOCATION"]
      }
    }
  }
}
```

Save that document as `query.json`:

```sh
kast query --request query.json
kast query --request - < query.json
```

The document contains the public `request` field, without an RPC envelope.
Raw input supports `RUN`, `READ_RESULT`, `RESUME`, and `READ_SOURCE`.
`RESUME` needs a `query-output:v1` token, and no public action issues one today. Use `READ_RESULT` to read the output that is left.
Do not mix raw input with semantic flags or `--verbose`.

A document of the type `QUERY_FILE` holds one `RUN` in `request` and declares typed `parameters`.
`--bind NAME=VALUE` gives each parameter its value, so a committed file can ask about another directory, package, or declaration key:

```sh
kast query --request untested.json --bind module=services/orders
```

The CLI rejects a parameter that is undeclared, unused, or unbound, and a parameter in a field of another type.
It rejects a query file that holds a ref, a retained result, or an impact seed, because a later run cannot use them.
It also rejects an `AT_LOCATION` source, because an edit can put another declaration at that offset.
A plain `RUN` accepts each of them.

The CLI reads stdin only for an explicit `--request -`.

## Select presentation

Semantic CLI result documents use JSON by default:

```sh
kast query --name OrderService --in services/orders
kast describe query --section input --pointer ''
kast status --json
```

Semantic results, descriptors, plans, and startup rejections are JSON.
Management commands print human output unless `--json` is passed.
Help, version text, and stderr diagnostics keep their existing formats.
JSON requests, stored records, and Host messages keep their existing JSON contracts.

Omitted `--fields` preserves the default name and location fields.
An explicit `--fields ''` requests no optional symbol fields.
Identity, kind, outcome, qualifications, and recovery evidence remain part of the result.
Valid fields are `name`, `location`, `signature`, `source`, and `key`.
Occurrence output rejects `--fields`.

`--max-results` limits the output page under runner-controlled execution.
It does not authorize incomplete semantic proof.
`--max-returned-bytes` uses the existing presentation allowance.
That allowance excludes the outer RPC envelope, newline, and stderr.
The CLI does not truncate a result to fit an allowance.
The allowance measures the canonical JSON presentation.
Schema page budgets count the entire stdout document, including its final newline.

An explicit `--max-elapsed-ms` supplies the canonical caller grant for `RUN`.
Omission adds no CLI semantic timeout.
The grant covers the existing host admission and read work, without a whole-process deadline.

## Reuse issued results

The examples here need tokens from a prior response:

```sh
kast query --ref "$SYMBOL_REF" --relation callers --fields name,location
kast result read --ref "$RESULT_REF" --cursor 100 --evidence-cursor 0
kast result read --ref "$RESULT_REF" --detail "$DETAIL_SELECTOR"
kast source read --ref "$SYMBOL_REF" --region callable-body --text complete
```

Keep each issued token unchanged.
A result reference belongs to its workspace, semantic basis, and lifetime.
An expired or foreign reference rejects without a new name search or query producer.
The `--detail` value is an issued deferred-entry selector, passed unchanged.

The CLI emits one page and never drains successors implicitly, except for [reference sites](#list-reference-sites).
A successor cursor means that more output remains.
It does not make a complete page unsuccessful.
Row and evidence cursors advance independently.
A selected row subset keeps its incomplete-input qualification.

## Private reports

The four reports below compose several reads for the bundled recipe.
Only the private query entry admits them, as `kast --internal-entrypoint=query report NAME`.
The public command rejects `kast report` and `kast query sites`. Discovery and help do not list the reports.
Their arguments can change in any build. In a script, use the agent command that each section names.
`kast describe COMMAND --section output` gives the JSON schema of that agent command.

## List reference sites

`kast uses` and `kast find` read this [private report](#private-reports). It answers one references question as a whole:

```sh
kast --internal-entrypoint=query report sites --ref "$SYMBOL_REF" --relation-in core/src/main/kotlin --json
```

The command retains its result, then reads each row and evidence page of that result.
It places each use on its source line and applies the classification of `kast uses`.
Each listed site has its file, line, context, UTF-16 column and line text.
Kast omits the column when it places the line from the candidate instead of the file.
The report counts documentation links, imports, callable references and labels without listing them.
Add `--list-callable-references` to list callable references as sites.
Add `--accounted` to report each resolved position, so a text search can skip it.
Add `--omit-line-text` to list each site without its line text. The report then grows with the number of sites and not with the length of their lines.
The command accepts only the relation scope flags and `--accepted-completeness`.
A partial or rejected page passes through unchanged with its exit status.
With `--accepted-completeness=partial`, the command reads the confirmed rows of a partial or unproven answer.
Its `completeness.state` is then `PARTIAL`, and `gaps` names each reason, such as `PARTIAL_REPLY`.
A complete report exits 0. A partial report exits 10, as a partial `callers` report does.
A refusal is `{"type":"RECIPE_REJECTED","failure":TOKEN}`. It exits 5 when a source line is unreadable and 6 otherwise.

## List callers with their recovery

`kast callers` prints this [private report](#private-reports). It answers one callers question as a whole:

```sh
kast --internal-entrypoint=query report callers --ref "$ref" --relation-sources=production --json
```

The command retains one `callers` query of `--ref` and reads each page of its occurrences.
It groups the calls by the calling declaration. Each call has its file, line and attribution, such as `lexical` or
`CALLBACK_INVOKER` with its declared effect set and rule.
A proven answer is `{"completeness":{"state":"COMPLETE","gaps":[]},"callers":[...],"result":RESULT,"proof_model":...}`
and exits 0.
When Kast cannot prove the answer complete, `completeness.state` is `PARTIAL` and the report exits 10.
Its one gap is `PARTIAL_REPLY` for a partial page or a rejected completion, or `EVIDENCE_INCOMPLETE`. A rejected
completion also names its `cause`, such as `CALLBACK_GRAPH_UNPROVEN`.
For an unproven rejection, the command reads the retained callers that Kast proved.
Then it reads the [reference sites](#list-reference-sites) of the same declaration in the same scope.
Both reports list `callable_reference_sites`: each callable reference such as `::f` that no caller row credits, with
its file, line and `reason`. A callable reference that an inline call runs is a `lexical` call instead.
`unlisted_callable_references` counts the references past the list limit.
`source_uses` lists each site that no proven call or listed callable reference accounts for, and counts the others.
An incomplete report with omissions lists `omission_samples`: up to five located omissions, each with its `file`, its
UTF-16 `start` and `end`, and its `reason`, such as `UNRESOLVED_TARGET`. `remaining` counts the others.
A listed source use or callable reference has no proven caller. Do not report the function that encloses it as its
caller.
The relation scope flags apply to both reads. `--declared-effects` and `--accepted-completeness` apply to the
`callers` query. The reference sites always accept only a complete answer.
A refusal is `{"type":"RECIPE_REJECTED","failure":TOKEN}`, with the exit status of its failure.

## List uses outside a diff

`kast affected` prints this [private report](#private-reports). It lists the uses that a diff leaves unedited:

```sh
kast --internal-entrypoint=query report affected --base origin/main --relation-in core/src/main/kotlin --json
```

The command reads the Git diff from the base commit to the working tree for Kotlin and Java files.
It maps each changed line to the smallest declaration that holds it and to each constructor that holds it.
A changed override also lists each member that it overrides.
For each declaration, it reads the [reference sites](#list-reference-sites) with callable references listed.
For each file whose hunks remove lines, it rebuilds the base file from the working tree and the hunks.
A text census of both versions names each declaration that the base declares more often than the working tree.
The census is proven only when it names exactly the declarations that the compiler lists for the working tree file.
No compiler lists the base file. Where the census of the base meets syntax that it does not read, it does not guess a
name, and each removal of the file stays unproven with `REMOVED_CENSUS_UNREAD:FILE:LINE`, at the first such base line.
For each removed declaration, `git grep` names the source files that spell the name or its accessor names.
Kast then checks the diagnostics of each such file. An error at a spelling, or at a Kotlin import alias of it, is a
broken use under `removed`. A removed declaration stays unproven when the name is still declared, when it is an
operator, an override, a data class property or has a JVM name, or when a type alias spells it
(`REMOVED_TYPE_ALIASED:NAME:FILE`). A deleted file has no compiler listing, so its census is never proven.
Text only chooses which files to check. Build-generated sources and library declarations are not searched.
`--relation-in` limits this search to its directory. `--relation-source-set`, `--relation-sources` and
`--relation-generated` need the compiler's model of the workspace, which this check does not have. With one of
them, each removed declaration gives `REMOVED_DOMAIN_UNAPPLIED:NAME`. Its uses then come from each file in the
directory.
The report is `{"completeness":{"state":...,"gaps":[...]},"base":BASE,"changed":[...],"changed_set":{...},"removed":[...], ...}`.
`completeness.state` is `COMPLETE` only when each listing, use list and removal is complete.
A complete report exits 0. A report that is not complete still lists every use it found, and exits 10.
`completeness.reasons` names each file listing, supers list, removal or untracked source that keeps the report
partial. It names each use list that is not complete as `USES_INCOMPLETE:NAME:FILE`. When the gaps do not say why,
`:DETAIL` follows, such as Kast's rejection `COMPLETION_UNPROVEN/INCOMPLETE_EXECUTION/PROVIDER_INCOMPLETE`. Each row has
its own `completeness`, whose `reasons` give the same detail. Its `summary` gives the counts and proof model of its
use list.
A row of a partial file gives `DECLARATIONS_PARTIAL`, which its file's own entry already names.
`unmapped_ranges` gives at most 64 `FILE:FIRST-LAST` ranges of the lines that `unmapped_lines` counts.
Each `changed` row gives the exact reference of its declaration in `ref`. A `removed` row has none, because no
declaration of the working tree is left to select. `uses_in_diff` counts the uses that the diff itself edits.
`production_in_diff` and `tests_in_diff` give its two parts, so a declaration whose only test use is new in the diff
does not look untested.
`changed_set` holds the changed declarations as one [retained result](#reuse-issued-results), without the overridden members
and the removed declarations. Its `type` is one of these:

- `RETAINED`: `result` is the reference. A later query can take it on the right side of `--minus` or `--without`.
- `EMPTY`: the diff changes no declaration of the working tree.
- `UNPROVEN`: a changed declaration can be missing, because a listing of a changed file is not complete or a source
  file is untracked. A set without it could prove a false absence, so the command retains none.
- `OVER_LIMIT`: the diff changes more declarations than `limit`, the most references that one query takes.
- `REJECTED`: Kast did not retain the set. `rejection` is its reply.

`changed_set` does not change `completeness` or the exit status. An incomplete use list does not keep the set from
being retained, because the set names declarations and no uses.
The command accepts `--base`, the relation scope flags and `--accepted-completeness`.
With `--accepted-completeness=partial`, each use list accepts a partial answer and lists its confirmed uses.
The `completeness` of that list has the state `PARTIAL` and its gaps, and the report exits 10.
The declaration listings, the supers lists and the removed declarations stay complete-only, because each of them
must prove that a declaration or a use is absent. Each of them still names its own reason when it is not proven.
A refusal is `{"type":"RECIPE_REJECTED","failure":TOKEN}`, with the exit status of its failure.

## Follow the value of one call

`kast impact` prints this [private report](#private-reports). It follows the value that one Kotlin call to a declaration produces:

```sh
kast --internal-entrypoint=query report impact --ref "$ref" --seed 1 --flow kotlin-forward-v1 --json
```

The command reads every page of one retained `callers` query of `--ref`.
Kast issues a producer seed for each Kotlin call that produces a value. `--seed N` selects the Nth row that carries a
seed. It defaults to 1. The command copies that seed unchanged into one retained `IMPACT` run.
A seed is a call expression, so its value flow does not depend on a complete `callers` answer.
A qualified `callers` page, and a `COMPLETION_UNPROVEN` rejection that retains its proven rows, still supply seeds.
`--seed N` then numbers only the seeds of the proven rows.
Each report names the listing in `seed_listing`: its `completeness`, as the `callers` command states it, such as
`{"state":"PARTIAL","gaps":["NOT_EXHAUSTIVE","PARTIAL_REPLY"],"cause":"CALLBACK_GRAPH_UNPROVEN"}`, and for a partial listing an
`instruction`.
An incomplete listing does not change the exit status of the run.
`--flow` takes `kotlin-forward-v1`, the default, or `kotlin-java-forward-v2`.
The relation scope flags and `--declared-effects` apply only to the `callers` query. They restrict the seeds, not the
flow. The run reads no declared effect.
`--accepted-completeness` applies to the `callers` query and to the run.
A proven run is `{"completeness":{"state":"COMPLETE","gaps":[]},"paths":N,"result":RESULT,"seed_listing":...}` and
exits 0.
`paths` counts the value paths of every page.
`value_paths` prints at most 32 paths of the first page, and `value_paths_left` counts the paths it does not print.
Each path is `{"from":SITE,"steps":[{"edge":EDGE,"to":SITE}],"stop":{"frontier":FRONTIER,"at":SITE,"expression":SITE}}`.
`expression` is the expression where an unresolved flow stops, such as the call that Kast cannot follow. A stop
whose evidence names no expression omits it.
A `SITE` is `{"file":FILE,"start":N,"end":N,"placement":PLACEMENT}`. The UTF-16 range is the identity of the site.
A report on a live basis states that basis once in `live`, as `{"root":ROOT,"host":HOST,"epoch":N,...}`.
A site on a different basis, such as the site of a peer Host, adds that basis in `basis`. A site without `basis` is on
the basis in `live`. The text view prints `live` once before the paths and prints the basis of each such site after it.
`PLACEMENT` gives the line and column where the Host places that range in its committed document, and the start of
the range's text, as
`{"type":"PLACED","start":{"line":N,"column":N},"end":{"line":N,"column":N},"excerpt":EXCERPT,"column_unit":"UTF16_CODE_UNIT"}`.
Lines and columns count from 1, and a column counts UTF-16 code units. `end` is the position of the exclusive end.
`EXCERPT` is `{"text":TEXT,"extent":"WHOLE"|"CUT","limit":80,"limit_unit":"UTF16_CODE_UNIT"}`. The Host reads
`TEXT` from the same document: the first line of the range, at most `limit` code units. `CUT` means that the range
continues past a line break or past the limit.
A site that the Host did not place is `{"type":"UNPLACED","cause":CAUSE}`, such as `AUTHORITY_MOVED`,
`DOCUMENT_UNAVAILABLE`, or `WORK_LIMIT_REACHED` and `TIME_LIMIT_REACHED` when the query's grant ended before the Host
read the file. Each Host read is charged to the query's work grant. The command computes no line from an offset.
`EDGE` is the transfer kind of a compiler step, such as `RETURN` or `LOCAL_READ`, or the kind of another step, such
as `REVIEWED_LIBRARY`. A `MODELED_BOUNDARY` step and a stop without a site omit the site.
A run that is not proven complete is
`{"completeness":{"state":"PARTIAL","gaps":[...]},"result":RESULT,"frontiers":[...],"seed_listing":...}`.
Each gap is `NOT_EXHAUSTIVE` or `PARTIAL_REPLY`. The report never proves that a path is absent.
It prints the proven paths of the first retained page in `value_paths` in the same form.
The command reads the findings of the retained result. Each frontier names one terminal of a finding, and its closed
reason when the terminal has one, such as `UNRESOLVED_FLOW:EXTERNAL_CALL`, with the number of paths that stop there.
The report keeps the exit status of the run, such as 10.
An unproven completion that retains its paths gives the same report with the exit status of its rejection.
Without a seeded row at the selected position, the refusal is `PRODUCER_SEED_UNAVAILABLE`. It counts each reason
Kast gave for a call without a seed in `causes`, counts the seeded rows in `seeds`, and exits 2.
Any other `callers` rejection, or a run reply that the command cannot read, passes through unchanged with its exit
status.

## Accept a partial answer

A `RUN` accepts only a complete answer by default.
When Kast knows before the read that the answer cannot be complete, the run refuses at once and reads no reference.
One cause is a convention operator, such as `compareTo`, whose declaration is compiled and has no indexed source.
The refusal is a `COMPLETION_UNPROVEN` rejection with these parts:

- `evidence.type` is `REFUSED`, and `evidence.omissions` names each gap with its cause.
- `header.confirmed_rows.type` is `NOT_READ`, and `header.absence` is `NOT_PROVEN`.
- `evidence.rerun_with` gives `{"accepted_completeness":"PARTIAL"}`, and `next_action` is `RERUN_ACCEPTING_PARTIAL`.
- The original coverage progress is `TerminalIncomplete` with the reason `COMPLETENESS_KNOWN_PARTIAL`.

To read the confirmed rows, send the same request again with `accepted_completeness` set to `PARTIAL`.
On the command line, add `--accepted-completeness=partial` to `kast query`, `kast find`, `kast uses`, `kast callers`,
`kast affected` or `kast impact`:

```sh
kast uses --ref "$SYMBOL_REF" --accepted-completeness=partial --json
```

The read then runs and keeps the confirmed rows of the answer.
A raw `kast query` returns them on a normal page with `status` `PARTIAL`, as in this example:

```json
{"status":"PARTIAL","completeness":{"state":"PARTIAL","gaps":["NOT_EXHAUSTIVE","OMISSIONS","PARTIAL_REPLY"],"absence":"NOT_PROVEN"},"qualification":{"limitations":["RELATION_INCOMPLETE","STATIC_MODEL_UNPROVEN"],...},"items":[...]}
```

`gaps` uses the same five values, in the same order, as every other answer.
`qualification.limitations` names the exact limits of this query. `STATIC_MODEL_UNPROVEN` means that Kast did not prove
the completion.
`interpretation` then has the type `POLICY_REJECTED_EVIDENCE` and names the cause.
The other commands report the answer as partial with its gaps.
Every partial answer exits 10.
A partial answer can only add confirmed rows. It never proves that a use, a caller or a path is absent.
A set difference (`--minus`) and an anti join (`--without`) reject a partial or unproven right input with either
value of `accepted_completeness`. A request without the field gets the same answer as before: a refusal before the
read when Kast knows that the answer is partial, or else a `COMPLETION_UNPROVEN` rejection with retained evidence.

## Preview a call replacement

`kast edit plan-call-replacement --request FILE` runs the operation `call-replacement.plan`. The request is a call replacement
recipe: the declaration keys of the old and the new function, the conditions on a call, and the value of each new argument.
`kast describe edit.plan-call-replacement` gives its schemas and an example.
[Make an edit](public/edits.mdx#see-what-a-call-replacement-does-before-you-edit) explains the answer to users.

The command is a read. No type on its path can write a source file: the compiler reads each changed file from memory.
The order of the decisions is fixed:

1. Decode the recipe strictly. An unknown field, condition or value rejects it before Kast starts a session.
2. Select each declaration by its key, and check the recipe against their parameters. Each argument of the old call is used once,
   or a condition states the literal that permits its removal.
3. Find each reference to the old function in the workspace, with generated source included. A selection without proof of
   completeness ends the run with `SELECTION_INCOMPLETE`, and no plan exists. `omission_samples` then gives the places that
   the search left out. More than 1,000 references, imports included, also end the run, with `RESULT_LIMIT_REACHED`.
4. Divide the references. An import, a documentation link and a label are not uses, so `name_only` lists them apart.
5. Write the new calls of one file in memory. The compiler must resolve each new call to the new function, give it the type of the
   old call, keep the type of each argument, keep each other name in and near the call on its declaration, and add no error.
   A call that fails goes to the residue, and Kast checks the file again without it.

`selected` is always `changed` plus `residue`, and the counts of `reasons` add up to `residue`.
A plan is `COMPLETE` also with residue, so it exits `0`. A recipe or a key that the caller can correct exits `2`,
and a selection without proof exits `10`.

## Restore a file after an interrupted edit

`kast edit restore` runs the operation `change.restore`. It ends an edit that has a journal record and no settlement.
[Make an edit](public/edits.mdx#restore-the-file-after-an-interrupted-edit) explains the answer to users.
The order of the decisions is fixed:

1. Select the edit. Without `--edit`, the workspace must have at most one unfinished edit; `SEVERAL_UNFINISHED` lists them otherwise.
2. Read the exact bytes of the file on disk. A document with other text in the Host gives `FILE_UNAVAILABLE` with `UNSAVED`.
3. Compare the bytes with the stored original and the planned text. A part is the start of one of the two texts, also of length 0.
4. Write the original for the planned text or a part. Other content or a missing file gives `DECISION_REQUIRED` without a write,
   unless `--keep` or `--overwrite` names that file.
5. Check inside the write action that the file still holds the bytes of step 2, write, then read the file back.
6. Record how the edit ended, for exactly the journal state that step 1 read. A changed state gives `RECORD_UNAVAILABLE`.

The record is an addition to the journal. Kast deletes neither the journal entry nor the stored original.
A command that cannot name an edit or its file exits `2`. Each other rejection exits `10`.

## Run an inspection profile

`kast inspection run` runs the operation `inspection.run`, and `kast edit cleanup` runs `change.cleanup`. Both take `--path` and `--profile`.
[Run your inspection profile](public/inspections.mdx) explains the answers to users.
The CLI reads the profile and sends its text, so the Host never selects a profile of its own.
The order of the decisions is fixed:

1. Read the profile over the defaults of the installed IDE. A profile that enables no inspection of Kotlin source gives `NOTHING_ENABLED`.
2. Select the Kotlin source files at the path. The imported Gradle model decides which files are source.
3. Run each enabled inspection on each file, with its scopes and suppressions. `RunBlocking` reads the calls of the whole project
   once. `gaps` names each inspection and file that Kast did not read, with its `next_action`. With a gap, the answer is partial.
   `inspections_outside_files` names the inspections of modules, libraries and directories, which are no gap.
4. For a cleanup, compute the edit of each finding on a copy of the file. Keep an edit out when it needs a choice, changes another
   file, overlaps another edit, or adds a compiler error.
5. Check each file against the inspected bytes. One changed file gives `SOURCE_CHANGED`, and Kast writes no file.
6. Write the files in one write action. `remaining` holds the findings of step 3 that no edit ended, at their places before the write.

A profile or a path that the caller can correct exits `2`. Findings do not change the exit status.
Each other rejection and each partial answer exits `10`.

## Read output and exit status

Semantic commands emit the existing RPC outcome in JSON with a final newline by default.
The output shape stays the same in pipes. A terminal shows the same document as an outline unless `--json` or `--jq` is passed.
Progress and bounded diagnostics use stderr.

Read the outer outcome and the canonical document together.
Retained `POLICY_REJECTED_EVIDENCE` remains unsuccessful even when retrieval reaches its final page.
A complete `SOURCE_RELATIONSHIPS` interpretation can include callback evidence without that policy rejection.

| Exit | Meaning |
| --- | --- |
| 0 | Complete operation and requested presentation, or successful metadata |
| 1 | Unexpected local defect |
| 2 | Invalid command or request, including a malformed or stale reference, an absent path, and an unknown result |
| 3 | Exact workspace discovery failure |
| 4 | Unavailable or rejected installation or runtime, including each managed workspace and preparation rejection |
| 5 | Transport or output I/O failure, including a broken pipe |
| 6 | Protocol, schema, or encoding mismatch |
| 9 | Bootstrap failure |
| 10 | A valid request without a complete semantic proof. Every partial answer exits 10 |
| 11 | Requested content was not delivered |
| 124 | Typed expiry of an explicit caller grant |
| 130 | Handled SIGINT |
| 143 | Handled SIGTERM |

For a pipeline that depends on the producer status, enable `pipefail`:

```sh
set -o pipefail
kast query --request query.json | jq .
```

A formatter does not preserve the producer status by itself.
Signals and closed pipes can interrupt a result document.
Local cancellation or JVM termination does not prove native settlement.

## Source owners

- `kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/` owns public parsing, descriptors, output, and shell exits.
- `kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/query/PublicToolContract.kt` owns public admission.
- `kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/direct/KastDirectToolSession.kt` owns direct execution composition.
- `kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/PublicQueryDispatch.kt` owns native delegation.
- `kotlin/distribution/output/` admits `--jq` projections as strict JSON.

These examples describe the interface. They do not record which native paths ran.
