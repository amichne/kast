# Public CLI reads

The installed `kast` command answers Kotlin queries without MCP registration.
Kast supplies a private IntelliJ Host; no user IDEA installation is needed.
Session hooks and discovery remain passive. Use the first useful operation rather than a readiness probe.
Queries do not fetch releases. A missing runtime requires explicit management repair.
Semantic results, errors, plans, and descriptors use JSON by default. Keep request documents and issued references unchanged.

## Choose the operation first

`query` runs one pipeline. Selection, traversal, trace, and impact are choices inside that pipeline.

| Question | Operation | Inputs and expansion | Evidence returned |
| --- | --- | --- | --- |
| Which declaration is this? | Selection | Name, scope, location, or issued exact refs; no implicit relationship expansion | Exact symbols with signatures and locations |
| Who calls it, or what lies within N relationship hops? | Relation / traversal | `EXPAND_RELATION` follows one selected relation; `WALK` repeats it to `maximumDepth` | Symbols or individual occurrences; `TRAVERSAL_RECORDS` preserve walk depth |
| What declarations are affected through the standard use recipe? | `TRACE` terminal | Exact declarations; references, implementations or overrides, direct callers, and one further caller layer | Grouped symbols with proven connections and occurrences |
| Where does this produced value flow? | `IMPACT` source | A `producerSeed` from a `callers` row with `--output occurrences`; a row without one names why in `producerSeedUnavailable`; forward Kotlin value flow | `VALUE_PATHS` or six `IMPACT_WITNESS` views, retaining model provenance and unresolved boundaries |

| Which declarations satisfy a compound condition? | Set stages over retained results | `--intersect`, `--union`, `--minus`, `--with`, `--without` with a retained right side | Symbols by canonical identity; absence stages need complete right coverage |

Use `--relation supers` to climb from a callable or class to its transitive overridden declarations or base classes and interfaces.

With `--relation references --output occurrences`, each occurrence has a `context`.
`COMPANION` marks a class name that stands for the class's companion, as in `Verdict.error(x)` or `Gateway(x)` through `invoke`.
It is a use of the class, and the call binds to the companion.

`TRACE` has a fixed topology. `WALK` has an explicit relation and depth.
`IMPACT` investigates values and their qualified transfers.
None establishes runtime behavior or unrestricted transitive reachability.
Discovery scope selects seeds; expansion scope restricts destinations.
Without an expansion scope, `EXPAND_RELATION`, `TRACE`, and a `WALK` without `maximumDepth` search the workspace.
A `WALK` with `maximumDepth` searches only the scope of each seed, `RETAINED_SEED`.
To compare a `WALK` with a `CALLERS` query, give both the same `expansionScope`.
`CALLERS` follows incoming calls; `CALLEES` follows outgoing calls, including constructors.

### Calls inside stored lambdas

Kast attributes some calls differently from IntelliJ IDEA.
IntelliJ call hierarchy and find usages name the function that encloses the call text.
A Kast caller is a declaration that runs the call. Each caller row has an `attribution`:

| `attribution.kind` | The row names | Proof |
| --- | --- | --- |
| `"lexical"` | The function that contains the call and runs it in its body, also through an inline lambda. | The compiler. |
| `"callback-in-place"` | The function that contains a lambda that runs before its callee returns. | `proof.kind` is `compiler-scan`, `binary-contract`, or `pack-rule`. |
| `"callback-invoker"` | The member that a pack rule names as the code that later runs the stored lambda. | `rule` names the pack rule. |
| `"callback-deferred"` | The property whose `by lazy` delegate runs the lambda on its first read. | The `kotlin.lazy` binary. |

When Kast cannot prove when a lambda runs, the lambda is stored: for example, a lambda passed to a `fun interface` constructor, a class constructor, or a non-inline parameter.
For `fun build() = Gateway { target() }`, IntelliJ reports `build` as a caller of `target`. Kast does not.
Kast records the call in `relation_observations[].callback_observations`, and `excluded_callback_calls` counts it.
Its `named_policy` has type `EXCLUDED` and reason `NON_INLINE_ARGUMENT`.
The actual caller is the code that later invokes the interface method.

`TRACE` includes these calls as source relationships.
An explicit `CALLERS` query can reject with `CALLBACK_GRAPH_UNPROVEN` when Kast cannot prove who runs a stored lambda.
Do not report the enclosing function as a caller from that evidence. A pack rule whose invoker is a library member does not close the answer.

The rejection keeps the proven callers as retained evidence.
For an exact `CALLERS` query over the workspace or a `SOURCE_DOMAIN`, `.document.rejection.detail.evidence.seedQuery` holds a second request.
Save that object and pass it with `kast query --request FILE`.
It finds every source use of the same symbols, with the declaration that contains each use.
It keeps the same `expansionScope`.
It is a separate question. It does not name who runs a stored lambda.

With a `SOURCE_DOMAIN`, `.document.rejection.detail.proofDependency` names the stored lambda as a proof dependency.
It is not a destination, and it can lie outside the scope.
A declaration inside the scope can invoke that lambda, so the lambda decides which callers the scope has.

If the workspace has a `kast-packs.json`, its callback effect packs can declare who runs a stored lambda.
Run `kast packs check` first: it lists each pack and what a `--packs` query does with each rule, without running a query.
A `BOUND` rule closes the answer; a `COMPILER_PROVEN`, `CONTRADICTED`, or `UNPROVEN` rule does not.
A bound `INVOKED_BY` rule gives a `callback-invoker` row. A bound `IN_PLACE` rule gives a `callback-in-place` row with proof `pack-rule`.
Then repeat the query with `--packs`, or `--packs=ID` for one pack. A rule is the workspace's claim, not compiler proof.
An answer that used one reports `COMPILER_RESOLVED_DECLARED_EFFECTS_V1` and names each applied rule; say so when you report it.
Do not write a pack yourself unless the user asks.

## Compose retained results

`--retain` publishes the complete investigation as an immutable result on the current read basis.
`--from RESULT` starts a new pipeline from it. `--all` enumerates declarations in the `--in` and `--source-set` scope.
Pipeline flags lower to `steps` in the order that they appear:

```sh
kast query --all --kind function --in services/orders --source-set main --visibility public \
  --without "$tested" --fields name,signature,location
```

`--minus` lowers to `DIFFERENCE`. `--with` and `--without` lower to semi and anti `JOIN` stages.
`--minus` and `--without` reject a right side without complete coverage.
Inner joins and binding rows still need a request document.

`--relation-in DIR`, `--relation-source-set NAME`, `--relation-production-only`, and `--relation-exclude-generated` lower to one `SOURCE_DOMAIN` expansion scope.
That scope applies to every `EXPAND_RELATION` stage and to a `TRACE` terminal. It restricts destinations before native enumeration.
Omit the source-set flags to include all imported source sets in scope. Without the two policy flags, the scope includes test and generated sources.
These flags reject when the query has no relation stage and no trace.

## Request documents

For `WALK`, `IMPACT`, retention, or composition, adapt one installed example.
List the summaries, then select one example by its summary:

```sh
kast describe query --section examples --jq '.content | map(.summary)'
kast describe query --section examples \
  --jq '.content[] | select(.summary | startswith("Trace callers for two hops")) | .value'
```

Replace each placeholder ref with an issued ref. For a `RUN` request, set `request.executionBudget.maxResults`.
Pass the document with `kast query --request FILE`, or with `--request -` when stdin holds it.
If the example leaves a schema question, read the root page, then follow returned pointers:

```sh
kast describe query --section input --pointer ''
```

## Retained output

`result read` and `result resume` deliver existing evidence without another semantic investigation.
Use a retained cursor with `result read`. Use `result resume --continuation TOKEN` only with an issued output continuation.
Each command emits one page. Never treat a visible page as full membership.
Retained policy rejection remains unsuccessful on every page.
Omitted `--fields`, empty `--fields ''`, and explicit fields have distinct meanings.

## Failures

`--jq` projects complete, qualified, and rejected answers. The exit status keeps the verdict, so a nonzero status with projected output is still a qualified or rejected answer.
On a rejected answer, project the cause and its recovery, for example `--jq '.document | {rejection, next_action}'`; a retained rejection names `nextQuery` under `.document.rejection.detail.evidence`.
If the filter fails on a qualified or rejected answer, Kast prints the original document instead. Command, runtime, I/O, and protocol failures always print their whole document.
Read `.document.rejection`, `.document.failure`, and `.document.next_action`.
Never repeat an identical failed call. Change an input or a prerequisite first.

| Exit | Meaning | Action |
| --- | --- | --- |
| 2 | Invalid command, flag, value, or request | Inspect the flag, then correct the call. |
| 3 | Workspace root rejected, or a path outside it | Use the trusted workspace root. |
| 4 | Runtime or workspace preparation failure | Act on the cause code below. |
| 10 | Semantic rejection or qualified result | Report the cause. Act on `next_action`. |
| 11 | Byte limit reached before delivery | Narrow `--fields`, or raise `--max-returned-bytes`. |
| 124 | Explicit time limit reached | Native work can continue. Do not retry automatically. |

| Code | Meaning | Action |
| --- | --- | --- |
| `GRADLE_DISTRIBUTION_UNAVAILABLE` | No usable `gradle/wrapper/gradle-wrapper.properties` | Tell the user. Do not create a wrapper unless asked. |
| `GRADLE_JVM_UNAVAILABLE` | The Host could not select a JDK for Gradle | Report `.document.failure.cause.gradleJvm.reason` and the setting or action in `.document.recovery`. |
| `IMPORT_FAILED` | Gradle import failed | Report it. Do not repeat preparation until the build changes. |
| `UNLINKED_BUILD` | The Host does not own the Gradle link | This can follow a failed first import. Report the earlier cause. |
| `reacquire_authority` | The `next_action` for a reference that this Host does not accept | Select the declaration again and use the new ref. |
| `reimport_workspace` | The `next_action` when the query scope holds source in a directory that the imported model does not contain | Tell the user to import the Gradle project again. Repeat the query after that import. |
| `CALLBACK_GRAPH_UNPROVEN` | Kast cannot prove who runs a stored lambda | Do not name the enclosing function as the caller. Run `seedQuery` for its source uses, or `--packs` when `kast packs check` shows a `BOUND` rule. |

If Kast cannot answer, use ordinary source reads and state the limitation.
A client timeout or cancellation leaves Host settlement uncertain. Keep the failure and its recovery facts.
Set `KAST_DEBUG=1` to send preparation stages to stderr.

## Optional MCP tools

The Kast plugin can register the Kast MCP server.
The CLI and MCP share the managed workspace Host and semantic contracts.
The server lists `query_symbols`, `check_diagnostics`, `add_declaration`, `replace_body`, and `health_check`.
Read each tool's input schema from `tools/list` before the first call.
Select an exact declaration with `query_symbols` before a relationship query or a source change.
Source changes need the user's request and an issued exact target.
Do not infer live readiness from registration or schema admission.

## Fresh sessions

A core update interrupts owned work and invalidates Host-issued references after a Host transition.
Kast writes no agent configuration and does not refresh exported skills.
After an update, the user re-exports the skill and starts a fresh agent session.
A standalone skill export keeps its bytes until explicit removal or another output directory.
