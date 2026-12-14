# Public CLI reads
#surface/public-cli #kast

Keep request documents and issued references unchanged.

## Start a CLI session
#topic/session

The installed `kast` command answers Kotlin queries without MCP registration.
Kast supplies a private IntelliJ Host; no user IDEA installation is needed.
Session hooks and discovery remain passive. Use the first useful operation rather than a readiness probe.
Queries do not fetch releases. A missing runtime requires explicit management repair.

Semantic results, errors, plans and descriptors use JSON by default.

## Choose the operation first
#topic/query

`query` runs one pipeline. Choose selection, traversal, trace or impact.

`TRACE` has a fixed topology. `WALK` has an explicit relation and depth.
`IMPACT` investigates values and their qualified transfers.
None establishes runtime behavior or unrestricted transitive reachability.

### Details — Choose a pipeline by question

| Question | Operation | Inputs and expansion | Evidence returned |
| --- | --- | --- | --- |
| Which declaration is this? | Selection | Name, scope, location, or issued exact refs; no implicit relationship expansion | Exact symbols with signatures and locations |
| Who calls it, or what lies within N relationship hops? | Relation / traversal | `EXPAND_RELATION` follows one selected relation; `WALK` repeats it to `maximumDepth` | Symbols or individual occurrences; `TRAVERSAL_RECORDS` preserve walk depth |
| What declarations are affected through the standard use recipe? | `TRACE` terminal | Exact declarations; references, implementations or overrides, direct callers, and one further caller layer | Grouped symbols with proven connections and occurrences |
| Where does this produced value flow? | `IMPACT` source | A `producerSeed` from a `callers` row with `--output occurrences`; a row without one names why in `producerSeedUnavailable`; forward Kotlin value flow | `VALUE_PATHS` or six `IMPACT_WITNESS` views, retaining model provenance and unresolved boundaries |
| Which declarations satisfy a compound condition? | Set stages over retained results | `--intersect`, `--union`, `--minus`, `--with`, `--without` with a retained right side | Symbols by canonical identity; absence stages need complete right coverage |

### Details — Climb supers and identify companion uses

Use `--relation supers` to climb from a callable or class to its transitive overridden declarations or base classes and interfaces.

With `--relation references --output occurrences`, each occurrence has a `context`.
`COMPANION` marks a class name that stands for the class's companion, as in `Verdict.error(x)` or `Gateway(x)` through `invoke`.
It is a use of the class, and the call binds to the companion.

### Details — Set expansion scope

Discovery scope selects seeds; expansion scope restricts destinations.
Without an expansion scope, `EXPAND_RELATION`, `TRACE`, and a `WALK` without `maximumDepth` search the workspace.
A `WALK` with `maximumDepth` searches only the scope of each seed, `RETAINED_SEED`.
To compare a `WALK` with a `CALLERS` query, give both the same `expansionScope`.
`CALLERS` follows incoming calls; `CALLEES` follows outgoing calls, including constructors.

## Calls inside stored lambdas
#topic/callbacks/attribution

Kast attributes some calls differently from IntelliJ IDEA.
IntelliJ call hierarchy and find usages name the function that encloses the call text.

A Kast caller is a declaration that runs the call.

`TRACE` includes these calls as source relationships.
An explicit `CALLERS` query can reject with `CALLBACK_GRAPH_UNPROVEN` when Kast cannot prove who runs a stored lambda.
A lambda passed to an interface, abstract or open member is a stored lambda for this rule. Kast reads only the body of the declared member, and an implementation or override can run or keep the lambda.
The rejection cause names the member kind: `UNIMPLEMENTED_CALLEE` for a member with no body, and `OVERRIDABLE_CALLEE` for a member that an override can replace.
Pass the lambda to a final member, or add a pack rule for the member, to get a caller row.
Do not report the enclosing function as a caller from that evidence. A pack rule whose invoker is a library member does not close the answer.

### Details — Interpret caller attribution

A Kast caller is a declaration that runs the call. Each caller row has an `attribution`:

| `attribution.kind` | The row names | Proof |
| --- | --- | --- |
| `"lexical"` | The function that contains the call and runs it in its body, also through an inline lambda. | The compiler. |
| `"callback-in-place"` | The function that contains a lambda that runs before its callee returns. | `proof.kind` is `compiler-scan`, `binary-contract`, or `pack-rule`. |
| `"callback-invoker"` | The member that a pack rule names as the code that later runs the stored lambda. | `rule` names the pack rule. |
| `"callback-deferred"` | The property whose `by lazy` delegate runs the lambda on its first read. | The `kotlin.lazy` binary. |

### Details — Read in-place proof without a pack

Kast gives a `callback-in-place` row without a pack in these cases:

- `compiler-scan`: Kast reads the callee body and finds every invocation of the parameter before it returns.
- `binary-contract`: the dependency binary declares a `callsInPlace` contract for the parameter.

An inline parameter runs its argument in place, so its calls are `lexical`.
Kast also reads some library functions with its own reviewed model. A pack cannot change that model.

### Example — Distinguish registration from invocation

A non-inline parameter can run a lambda before returning or store it for later. Check how the callee uses the parameter.
For `fun build() = Gateway { target() }`, IntelliJ reports `build` as a caller of `target`. Kast does not.
Kast records the call in `relation_observations[].callback_observations`, and `excluded_callback_calls` counts it.
Its `named_policy` has type `EXCLUDED` and reason `NON_INLINE_ARGUMENT`.
The actual caller is the code that later invokes the interface method.

## Recover callers after callback rejection
#topic/callbacks/recovery

Inspect `.document.rejection.detail.cause.type` and the requests under `.document.rejection.detail.evidence`.
Use only requests present in the answer. Preserve the original expansion scope.

- `nextQuery` reads retained evidence. A qualified answer (exit 10) can contain proven callers and omissions.
  Zero retained rows leaves the caller question open.
- `seedQuery` asks for source uses of the same symbols. It can identify the enclosing declaration even when
  Kast cannot establish who executes a callback. An `INCOMPLETE_EXECUTION` rejection can omit this request.
  In that case use `kast recipe call-sites --ref "$ref"` with the same relation scope for each exact ref.

### Example — Read retained callers

Save the rejection as `answer.json`. With external `jq`, extract the issued request unchanged and pass it
through standard input. Shell process substitution can produce an invalid request path.

```sh
request=$(jq -ec '.document.rejection.detail.evidence.nextQuery' answer.json) &&
  printf '%s\n' "$request" | kast query --request - --json
```

For source uses, substitute `seedQuery` for `nextQuery` when present. Check the returned verdict on each read.

### Details — Check a proof dependency outside the scope

With a `SOURCE_DOMAIN`, `.document.rejection.detail.proofDependency` names the stored lambda as a proof dependency.
It is not a destination, and it can lie outside the scope.
A declaration inside the scope can invoke that lambda, so the lambda decides which callers the scope has.

## Callback effect packs
#topic/callbacks/packs

For `steps.step { target() }`, ask who calls **`target`**. Asking who calls `step` finds the registration site.
Use `kast find target --fields ref` or [select by signature](recipes.md#select-exactly) for overloads.
Keep the requested scope on both queries.
Start without packs. If you only need source uses, follow the [`seedQuery` recovery](#recover-callers-after-callback-rejection).

Review the workspace's claims against source before opting in. Replace `acme-steps` with the reviewed ID.
[Select the packs](#details--select-packs-for-a-query) for each query.
If the user asks you to write a pack, [define a rule](#define-a-rule-when-asked).

### Example — Compare callers with a reviewed pack

```sh
kast query --ref "$ref" --relation callers --json
kast packs check --json
kast query --ref "$ref" --relation callers --packs=acme-steps --json
```

### Details — Select packs for a query

A query applies packs only when you pass `--packs`. Bare `--packs` applies every declared pack.
`--packs=ID,ID` applies the named packs. Do not put spaces in the list.
A query rejects if a selected pack fails to load or one of its rules does not bind to exactly one function.
A pack file that fails before Kast reads its pack ID rejects every `--packs` query, because that file can declare any pack.
A broken pack that `--packs=ID,ID` does not name does not reject the query.
`kast recipe verdict` passes `--packs` to its query and prints the pack basis with its verdict.

### Details — Check rule bindings

`kast packs check` reads **all** declared packs. It reads each rule's parameter with the compiler alone.
Each binding says what a `--packs` query does with the rule on the current read:

| Binding | Meaning |
| --- | --- |
| `BOUND` | The compiler leaves the rule's question open, and the rule closes it. |
| `COMPILER_PROVEN` | The compiler already proves the answer, so the rule changes nothing. `proof` is `SCAN`, `BINARY_CONTRACT`, or `INLINE_PARAMETER`. |
| `CONTRADICTED` | Compiler evidence refutes the rule. A query keeps the rule in its evidence and fails. |
| `UNPROVEN` | The rule cannot close what the compiler leaves open. `reason` names the cause. |
| `REJECTED` | The rule does not bind to exactly one function, or another rule binds the same parameter. |

### Details — Read the pack check status

Inspect `.document.packs[].rules[].binding` and file failures.
A member that only clears a queue can still bind. For `COMPILER_PROVEN`, verify invocation counts separately.
For `CONTRADICTED`, `UNPROVEN` and `REJECTED`, read the reason and leave the unresolved part open.
An `UNPROVEN` reason is `NOT_A_FUNCTION_PARAMETER`, `TARGET_UNGROUNDED`, `REVIEWED_MODEL`, `CAUSE_NOT_CLOSED`, or `LIMIT_REACHED`.

Exit `0` means that every rule is `BOUND`. Exit `10` names each cause in all other cases.
The qualification is `RULES_COMPILER_PROVEN` when every rule binds and the compiler proves at least one.
It is `PACKS_REJECTED` when a pack or rule is rejected, contradicted, or unproven.
The check also exits `10` when the manifest is missing or invalid.

### Details — Run the pack check in CI

Run `kast packs check` in CI after a dependency or pack change, so that a rule that no longer binds fails before a query uses it.

The check reads each rule's parameter one time, with the budget of a query. A query reads each call site.
At a call that the parameter read cannot see, a query can give a different answer.

### Details — Verify callback attribution
#topic/callbacks/attribution

Use the full query for attribution and callback observations.
Read `.document.question.completion.model` and `.document.question.completion.packs[].rules[]`.
Under `COMPILER_RESOLVED_DECLARED_EFFECTS_V1`, cite the pack and applied rule. An empty rule list means
no rule from that pack was applied. For each `.document.items[].connections[].attribution`, distinguish
`lexical` from `callback-invoker` and check the proof of `callback-in-place`. A `pack-rule` is a workspace claim.
Use `--fields name,signature,location` to tell overloaded callers apart.

### Details — Know what a pack changes

A rule supplies only proof that the compiler lacks. Compiler evidence that contradicts a rule refutes it.
A compiled `callsInPlace` contract outranks a rule.

- Packs change `CALLERS` answers. Value impact uses binary contracts only, so a pack does not change a `kast recipe impact` answer.
- The MCP `query_symbols` tool can apply packs, as `kast query` does. No MCP tool checks a pack. Run `kast packs check` from the CLI.

### Details — Check callback proof and scope

The callback observation can still show `named_policy.type` as `EXCLUDED` and `navigation.type` as
`UNPROVEN` after a rule supplies a caller. Look for `DECLARED_INVOKER` or `DECLARED_DEPENDENCY_CONTRACT`
in `flow.binding.type`. Confirm the verdict, applied rule and connection together. A qualified answer
with no callers can also show `result_projection.type` as `ADMITTED`.

If the registration and invoker are in different directories, check which one is inside the
requested scope. A workspace-wide comparison can help you investigate a scoped negative.
Keep the original scope in your answer.

## Define a rule when asked
#topic/callbacks/rules

Only edit packs when the user asks. Read both workspace file schemas offline with
`kast describe packs.check --section examples --json`. The check command itself takes no request document.
[Trace the parameter](#details--trace-the-parameter-before-you-declare-a-rule) before you declare a rule.

After editing, [check the pack and compare callers](#callback-effect-packs). Preserve any rejection or incomplete result.

### Details — Trace the parameter before you declare a rule

Trace the parameter through storage and every invocation first.
Follow local aliases in source, including implicit calls such as `val saved = block; saved()`.
If two members invoke the callback directly, leave the invoker unresolved.
An overload that only delegates to `drain()` adds no second invoker. A pack declares behavior and runs no code.

### Example — Register a callback pack

Suppose `demo.Steps.step(block: () -> Unit)` stores `block` and only `Steps.run()` invokes it.
Create `kast-packs.json` at the workspace root or add the path to its existing `packs` list.
Preserve other entries and check whether a glob already covers the file.

```json
{ "format": 1, "packs": ["kast/packs/steps.json"] }
```

### Example — Declare an invoker

Use this rule only if `demo.Steps.step` stores its block and only `Steps.run` invokes it.
Register the file in the manifest of the previous example.

In `kast/packs/steps.json` use a unique pack ID and a stable rule ID.

```json
{
  "format": 1,
  "pack": { "id": "acme-steps", "version": 1 },
  "callbacks": [{
    "id": "steps.step",
    "callable": { "owner": "demo.Steps", "name": "step", "parameters": ["kotlin.Function0"] },
    "parameter": 0,
    "effect": { "type": "INVOKED_BY", "member": { "name": "run", "parameters": [] } }
  }]
}
```

Run the check and the named query again. For the example, look for `run` with `callback-invoker` and
`acme-steps` rule `steps.step`. Preserve any rejection or incomplete result.

### Details — Select the owner and count callback inputs

A rule can name a Kotlin function in the workspace or in a Kotlin library dependency. A Java function cannot carry a rule.
Use the declaring class, object or top-level package as `owner`. List all value parameter classifiers in order.
For `step(label: String, block: () -> Unit)`, use `["kotlin.String", "kotlin.Function0"]` and zero-based
`parameter` 1. The invoker must share the owner. Check overloads explicitly, including extension receivers.

Count the callback's inputs separately from its position in the parameter list. For ordinary function types,
`(Item) -> Unit` and `Item.() -> Unit` both use `kotlin.Function1`. Destructuring one item still counts as
one input. A callback taking two arguments uses `kotlin.Function2`.

### Details — Declare in place execution

For a callback that runs before return and never escapes, an effect can be
`{"type":"IN_PLACE","invocation":"EXACTLY_ONCE"}`. Choose `EXACTLY_ONCE`, `AT_MOST_ONCE`, `AT_LEAST_ONCE`
or `UNKNOWN` according to the invocation count. `UNKNOWN` still claims in-place execution.

When a dependency controls execution, inspect its resolved version before declaring the rule.
For example, if a wrapper calls `result.peek { init(it) }`, check the exact `peek` implementation in source
or run `javap -classpath "$jar" -c -p "$class"` on the resolved JAR. A success branch that invokes the
consumer once before returning and a failure branch that skips it support `AT_MOST_ONCE` if neither
path stores or forwards the consumer elsewhere. Leave the claim open if you cannot verify those paths.

### Details — Declare a rule for each lambda in a chain

A call inside nested lambdas, such as `outer { async { emitCatching { target() } } }`, runs only when each enclosing lambda also runs.
A rule for the innermost callable alone leaves the enclosing lambdas unproven, and `CALLERS` still rejects with `CALLBACK_GRAPH_UNPROVEN`.
Declare a rule for each callable in the chain. The complete answer names every rule that it depends on in `.document.question.completion.packs[].rules[]`.

## Compose retained results
#topic/retained/sets

`--retain` publishes the complete investigation as an immutable result on the current read basis.
`--from RESULT` starts a new pipeline from it. `--all` enumerates declarations in the `--in` and `--source-set` scope.

Pipeline flags lower to `steps` in the order that they appear.

`--minus` lowers to `DIFFERENCE`. `--with` and `--without` lower to semi and anti `JOIN` stages.
`--minus` and `--without` reject a right side without complete coverage.
Inner joins and binding rows still need a request document.

### Example — Exclude tested functions

Use a complete retained set of callees as `$tested`.

```sh
kast query --all --kind function --in services/orders --source-set main --visibility public \
  --without "$tested" --fields name,signature,location
```

### Details — Limit relation destinations

`--relation-in DIR`, `--relation-source-set NAME`, `--relation-production-only`, and `--relation-exclude-generated` lower to one `SOURCE_DOMAIN` expansion scope.
That scope applies to every `EXPAND_RELATION` stage and to a `TRACE` terminal. It restricts destinations before native enumeration.
Omit the source-set flags to include all imported source sets in scope. A `SOURCE_DOMAIN` includes test and generated
sources unless the policy flags exclude them. The default workspace caller query excludes generated sources.
Read `relation_observations[].effective_domain` for the scope Kast used.
These flags reject when the query has no relation stage and no trace.

## Request documents
#topic/query/request

For `WALK`, `IMPACT`, retention, or composition, adapt one installed example.

Replace each placeholder ref with an issued ref. For a `RUN` request, set `request.executionBudget.maxResults`.
Pass the document with `kast query --request FILE`, or with `--request -` when stdin holds it.

### Example — Select an installed request

List the summaries, then select one example by its summary:

```sh
kast describe query --section examples --jq '.content | map(.summary)'
kast describe query --section examples \
  --jq '.content[] | select(.summary | startswith("Trace callers for two hops")) | .value'
```

### Example — Inspect the request schema

If the example leaves a schema question, read the root page, then follow returned pointers:

```sh
kast describe query --section input --pointer ''
```

## Retained output
#topic/retained/pages

`result read` and `result resume` deliver existing evidence without another semantic investigation.
Use a retained cursor with `result read`. Use `result resume --continuation TOKEN` only with an issued output continuation.
Each command emits one page. Never treat a visible page as full membership.
Retained policy rejection remains unsuccessful on every page.
Omitted `--fields`, empty `--fields ''`, and explicit fields have distinct meanings.

## Failures
#topic/recovery/cli

Read `.document.rejection`, `.document.failure` and `.document.next_action`. Keep the exit status even when `--jq` returns output.

Never repeat an identical failed call. Change an input or a prerequisite first.

If Kast cannot answer, use ordinary source reads and state the limitation.
A client timeout or cancellation leaves Host settlement uncertain. Keep the failure and its recovery facts.
Set `KAST_DEBUG=1` to send preparation stages to stderr.

### Details — Project a rejected answer

`--jq` projects complete, qualified, and rejected answers. The exit status keeps the verdict, so a nonzero status with projected output is still a qualified or rejected answer.
On a rejected answer, project the cause and its recovery, for example `--jq '.document | {rejection, next_action}'`; a retained rejection names `nextQuery` under `.document.rejection.detail.evidence`.
If the filter fails on a qualified or rejected answer, Kast prints the original document instead. Command, runtime, I/O, and protocol failures always print their whole document.

## Interpret CLI exit codes
#topic/recovery/exit-codes

A projected answer retains the original exit status. For exit 4, check the [cause code](#details--recover-from-runtime-and-query-failures).

| Exit | Meaning | Action |
| --- | --- | --- |
| 2 | Invalid command, flag, value, or request | Inspect the flag, then correct the call. |
| 3 | Workspace root rejected, or a path outside it | Use the trusted workspace root. |
| 4 | Runtime or workspace preparation failure | Act on the cause code below. |
| 10 | Semantic rejection or qualified result | Report the cause. Act on `next_action`. |
| 11 | Byte limit reached before delivery | Narrow `--fields`, or raise `--max-returned-bytes`. |
| 124 | Explicit time limit reached | Native work can continue. Do not retry automatically. |

### Details — Recover from runtime and query failures
#topic/recovery/runtime

| Code | Meaning | Action |
| --- | --- | --- |
| `GRADLE_DISTRIBUTION_UNAVAILABLE` | No usable `gradle/wrapper/gradle-wrapper.properties` | Tell the user. Do not create a wrapper unless asked. |
| `GRADLE_JVM_UNAVAILABLE` | The Host could not select a JDK for Gradle | Report `.document.failure.cause.gradleJvm.reason` and the setting or action in `.document.recovery`. |
| `IMPORT_FAILED` | Gradle import failed | Report it. Do not repeat preparation until the build changes. |
| `UNLINKED_BUILD` | The Host does not own the Gradle link | This can follow a failed first import. Report the earlier cause. |

### Details — Recover from query rejections

| Code | Meaning | Action |
| --- | --- | --- |
| `reacquire_authority` | The `next_action` for a reference that this Host does not accept | Select the declaration again and use the new ref. |
| `reimport_workspace` | The `next_action` when the query scope holds source in a directory that the imported model does not contain | Tell the user to import the Gradle project again. Repeat the query after that import. |
| `CALLBACK_GRAPH_UNPROVEN` | Kast cannot prove who runs a stored lambda | Do not name the enclosing function as the caller. Run `seedQuery` for its source uses, or `--packs` when `kast packs check` shows a `BOUND` rule. |

## Optional MCP tools
#topic/mcp

The Kast plugin can register the Kast MCP server.
The CLI and MCP share the managed workspace Host and semantic contracts.
The server lists `query_symbols`, `check_diagnostics`, `add_declaration`, `replace_body`, and `health_check`.
Read each tool's input schema from `tools/list` before the first call.
Select an exact declaration with `query_symbols` before a relationship query or a source change.
Check callback packs with the CLI. Neither MCP catalog lists a pack check tool.
To select a reviewed pack with `query_symbols`, add `"packs":{"type":"NAMED","ids":["acme-steps"]}` to
`arguments.request`. Read `structuredContent.question.completion` and
`structuredContent.items[].connections[].attribution`.
Source changes need the user's request and an issued exact target.
Do not infer live readiness from registration or schema admission.

## Fresh sessions
#topic/session/update

A core update interrupts owned work and invalidates Host-issued references after a Host transition.
Kast writes no agent configuration and does not refresh exported skills.
After an update, refresh the agent plugin or re-export the standalone skill, then start a fresh agent session.
A standalone skill export keeps its bytes until explicit removal or another output directory.
