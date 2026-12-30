# Public CLI reads
#surface/public-cli #kast

Keep request documents and issued references unchanged.

## Start a CLI session
#topic/session

The installed `kast` command answers Kotlin queries and makes controlled edits without agent registration.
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
| Who calls it, or what lies within N relationship hops? | Relation / traversal | `EXPAND_RELATION` follows one selected relation; `WALK` repeats it to `maximum_depth` | Symbols or individual occurrences; `TRAVERSAL_RECORDS` preserve walk depth |
| What declarations are affected through the standard use recipe? | `TRACE` terminal | Exact declarations; references, implementations or overrides, direct callers, and one further caller layer | Grouped symbols with proven connections and occurrences |
| Where does this produced value flow? | `IMPACT` source | A `producer_seed` from a `callers` row with `--output occurrences`, given unchanged with `--impact-seed`; a row without one names why in `producer_seed_unavailable`; forward Kotlin value flow | `VALUE_PATHS` or six `IMPACT_WITNESS` views, retaining model provenance and unresolved boundaries |
| Which declarations satisfy a compound condition? | Set stages over retained results | `--intersect`, `--union`, `--minus`, `--with`, `--without` with a retained right side | Symbols by canonical identity; absence stages need complete right coverage |

### Details — Climb supers and identify companion uses

Use `--relation supers` to climb from a callable or class to its transitive overridden declarations or base classes and interfaces.

With `--relation references --output occurrences`, each occurrence has a `context`.
`COMPANION` marks a class name that stands for the class's companion, as in `Verdict.error(x)` or `Gateway(x)` through `invoke`.
It is a use of the class, and the call binds to the companion.

Each occurrence also has a `usage`, which says what the occurrence does with its target.
`CALL` calls the function, constructor or Java method, also through an operator, a loop or a Java property name.
`FUNCTION_VALUE` passes the target as a value, as `::save` does. An inline function such as `map` calls it there, and other code can call it later.
`DOCUMENTATION` is a KDoc or Javadoc link.
`MENTION` names the target and runs nothing, as in an import, a type or an annotation.
A class, a property or an object is never the target of a `CALL`. Select its constructor or its `invoke`.

### Details — Set expansion scope

Discovery scope selects seeds; expansion scope restricts destinations.
Without an expansion scope, `EXPAND_RELATION`, `TRACE`, and a `WALK` without `maximum_depth` search the workspace.
A `WALK` with `maximum_depth` searches only the scope of each seed, `RETAINED_SEED`.
To compare a `WALK` with a `CALLERS` query, give both the same `expansion_scope`.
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
Pass the lambda to a final member, or add a declared effect for the member, to get a caller row.
Do not report the enclosing function as a caller from that evidence. A declared effect whose invoker is a library member does not close the answer.
A lambda that another declaration supplies also rejects, with the cause `UNSUPPORTED_CALLBACK_SUPPLY`: a default value that a call uses by omitting the argument, or a lambda that a factory function returns.
A `lazy` value rejects in the same way when no property delegates to it, such as `val client = lazy { ... }` or a local `by lazy`.
A `CALLEES` query names the call in `twice { target() }` with the attribution `CALLBACK_IN_PLACE` when Kast proves that `twice` runs the lambda before it returns. It rejects when a lambda can run and no row names the call in it, such as a lambda that `twice` stores. Query the callers of the target instead.
A lambda that nothing runs has no row, and the answer stays complete. A lambda inside another lambda needs a proof for each outer lambda too.
Such an answer is partial, so zero callers do not show that the function is unused. A default value that no call uses, or that its function never invokes, leaves the answer complete. A default value of an overridable function rejects with `OVERRIDABLE_CALLEE`.

### Details — Interpret caller attribution

A Kast caller is a declaration that runs the call. Each caller row has an `attribution`. A callee row has only `"LEXICAL"` or `"CALLBACK_IN_PLACE"`.

| `attribution.kind` | The row names | Proof |
| --- | --- | --- |
| `"LEXICAL"` | The function that contains the call and runs it in its body, also through an inline lambda. | The compiler. |
| `"CALLBACK_IN_PLACE"` | The function that contains a lambda that runs before its callee returns. | `proof.kind` is `COMPILER_SCAN`, `BINARY_CONTRACT`, or `DECLARED_EFFECT`. |
| `"CALLBACK_INVOKER"` | The member that a declared effect names as the code that later runs the stored lambda. | `rule` names the declared effect set and rule. |
| `"CALLBACK_DEFERRED"` | The property whose `by lazy` delegate runs the lambda on its first read. | The `kotlin.lazy` binary. |

### Details — Weigh callback evidence
#topic/callbacks/evidence

Each callback row has an `evidence_class`. The answer states the weakest class that it used in
`.document.question.proof_model.weakest_callback_evidence`. An answer that used no callback omits the field.
From the strongest class to the weakest:

1. `INLINE_PARAMETER`: the compiler does not let the function store the lambda.
2. `SCANNED_BODY`: Kast read the body and found each invocation.
3. `REVIEWED_STANDARD_LIBRARY_CONTRACT`: Kast has a reviewed model of this library function.
4. `ASSERTED_CONTRACT`: the dependency declares a `callsInPlace` contract that Kotlin does not verify.
5. `DECLARED_RULE`: a declared effect set in the workspace says so.

Report the first three as proven. For `ASSERTED_CONTRACT`, say that the answer relies on a contract that nobody verified,
and read the function. For `DECLARED_RULE`, cite the set and rule. An answer that reads or combines retained results
is as weak as its weakest input. The class says who runs the lambda, not how often. `IMPACT` answers do not state it.

### Example — Distinguish registration from invocation

A non-inline parameter can run a lambda before returning or store it for later. Check how the callee uses the parameter.
For `fun build() = Gateway { target() }`, IntelliJ reports `build` as a caller of `target`. Kast does not.
Kast records the call in `relation_observations[].callback_observations`, and `excluded_callback_calls` counts it.
Its `named_policy` has type `EXCLUDED` and reason `NON_INLINE_ARGUMENT`.
The actual caller is the code that later invokes the interface method.

## Recover callers after callback rejection
#topic/callbacks/recovery

`kast callers --ref "$ref"` does these reads for you and keeps the proven callers and the source uses apart.
For a raw `kast query`, inspect `.document.rejection.detail.cause.type` and the requests under
`.document.rejection.detail.evidence`.
Use only requests present in the answer. Preserve the original expansion scope.

- `next_query` reads retained evidence. A partial answer (exit 10) can contain proven callers and omissions.
  Zero retained rows leaves the caller question open.
- `.document.rejection.detail.header` gives the stop, the coverage and the count of confirmed rows.
  Its `absence` is always `NOT_PROVEN`.
- `omission_samples` in the original evidence summary lists up to five omitted locations as file, range and reason.
  `remaining` counts the omitted locations that the list does not show. To see them, limit the read to a
  directory with `--relation-in`.
- `unreadable_libraries` in the same summary names a library or a JDK that Kast cannot read, with its module. Such an
  omission has no location. A read names one, so repair it, run
  `kast stop` and ask again.
- `seed_query` asks for source uses of the same symbols. It can identify the enclosing declaration even when
  Kast cannot establish who executes a callback. An `INCOMPLETE_EXECUTION` rejection can omit this request.
  In that case use `kast uses --ref "$ref"` with the same relation scope for each exact ref.

### Example — Read retained callers

Save the rejection as `answer.json`. With external `jq`, extract the issued request unchanged and pass it
through standard input. Shell process substitution can produce an invalid request path.

```sh
request=$(jq -ec '.document.rejection.detail.evidence.next_query' answer.json) &&
  printf '%s\n' "$request" | kast query --request - --json
```

For source uses, substitute `seed_query` for `next_query` when present. Check the returned completeness on each read.

### Details — Check a proof dependency outside the scope

With a `SOURCE_DOMAIN`, `.document.rejection.detail.proof_dependency` names the stored lambda as a proof dependency.
It is not a destination, and it can lie outside the scope.
A declaration inside the scope can invoke that lambda, so the lambda decides which callers the scope has.

## Declared effect sets
#topic/callbacks/declared-effects

For `steps.step { target() }`, ask who calls **`target`**. Asking who calls `step` finds the registration site.
Use `kast find target --fields ref` or [select by signature](recipes.md#select-exactly) for overloads.
Keep the requested scope on both queries.
Start without declared effect sets. If you only need source uses, follow the [`seed_query` recovery](#recover-callers-after-callback-rejection).

Review the workspace's claims against source before opting in. Replace `acme-steps` with the reviewed ID.
Use `--declared-effects=ID,ID` for several sets, with no spaces. Bare `--declared-effects` selects all sets for that query.
A file with an unknown identity can block even a named selection.
If the user asks you to write a declared effect set, [define a rule](#define-a-rule-when-asked).

### Example — Compare callers with a reviewed set

```sh
kast query --ref "$ref" --relation callers --json
kast declared-effects check --json
kast query --ref "$ref" --relation callers --declared-effects=acme-steps --json
```

### Details — Check rule bindings

`kast declared-effects check` reads **all** sets. Inspect `.document.sets[].rules[].binding` and file failures. Exit `0`
means all rules are `APPLIES`. Exit `10` can mean a missing manifest, a rejected file or any of these other outcomes.

- `APPLIES` means the rule can supply missing evidence. A member that only clears a queue can still apply.
- `ALREADY_ANSWERED` means Kast answers the caller question without the rule. `proof` names the evidence. A
  `BINARY_CONTRACT` is a claim of the function's author that Kotlin does not verify. Verify invocation counts separately.
- `CONTRADICTED`, `NOT_APPLIED` and `INVALID` mean the claim conflicts with evidence, cannot close the gap
  or does not bind to exactly one declaration. Read the reason and leave the unresolved part open.

### Details — Verify callback attribution
#topic/callbacks/attribution

Use the full query for attribution and callback observations.
Read `.document.question.proof_model.id` and `.document.question.proof_model.declared_effect_sets[].rules[]`.
Under `COMPILER_RESOLVED_DECLARED_EFFECTS_V1`, cite the set and applied rule. An empty rule list means
no rule from that set was applied. For each `.document.items[].connections[].attribution`, distinguish
`LEXICAL` from `CALLBACK_INVOKER` and check the proof of `CALLBACK_IN_PLACE`. A `DECLARED_EFFECT` is a workspace claim.
Check [the evidence class](#details--weigh-callback-evidence) before you report a row or an answer as proven.
Use `--fields name,signature,location` to tell overloaded callers apart.

### Details — Check callback proof and scope

The callback observation can still show `named_policy.type` as `EXCLUDED` and `navigation.type` as
`UNPROVEN` after a rule supplies a caller. Look for `DECLARED_INVOKER` or `DECLARED_DEPENDENCY_CONTRACT`
in `flow.binding.type`. Confirm the completeness, applied rule and connection together. A partial answer
with no callers can also show `result_projection.type` as `ADMITTED`.

If the registration and invoker are in different directories, check which one is inside the
requested scope. A workspace-wide comparison can help you investigate a scoped negative.
Keep the original scope in your answer.

## Define a rule when asked
#topic/callbacks/rules

Only edit declared effect sets when the user asks. Read both workspace file schemas offline with
`kast describe declared-effects.check --section examples --json`. The check command itself takes no request document.
Trace the parameter through storage and every invocation first.
Follow local aliases in source, including implicit calls such as `val saved = block; saved()`.
If two members invoke the callback directly, leave the invoker unresolved.
An overload that only delegates to `drain()` adds no second invoker. A declared effect set declares behavior and runs no code.

After editing, [check the set and compare callers](#declared-effect-sets). Preserve any rejection or incomplete result.

### Example — Register a declared effect set

Suppose `demo.Steps.step(block: () -> Unit)` stores `block` and only `Steps.run()` invokes it.
Create `kast-declared-effects.json` at the workspace root or add the path to its existing `files` list.
Preserve other entries and check whether a glob already covers the file.

```json
{ "format": 2, "files": ["kast/effects/steps.json"] }
```

### Example — Declare an invoker

Use this rule only if `demo.Steps.step` stores its block and only `Steps.run` invokes it. Register the file in [the manifest](#example--register-a-declared-effect-set).

In `kast/effects/steps.json` use a unique set ID and a stable rule ID.

```json
{
  "format": 2,
  "set": { "id": "acme-steps", "version": 1 },
  "rules": [{
    "id": "steps.step",
    "callable": { "owner": "demo.Steps", "name": "step", "parameters": ["kotlin.Function0"] },
    "parameter": 0,
    "effect": { "type": "INVOKED_BY", "member": { "name": "run", "parameters": [] } }
  }]
}
```

Run the check and the named query again. For the example, look for `run` with `CALLBACK_INVOKER` and
`acme-steps` rule `steps.step`. Preserve any rejection or incomplete result.

### Details — Select the owner and count callback inputs

Use the declaring class, object or top-level package as `owner`. List all value parameter classifiers in order.
For `step(label: String, block: () -> Unit)`, use `["kotlin.String", "kotlin.Function0"]` and zero-based
`parameter` 1. The invoker must share the owner. Check overloads explicitly. For an extension function, add
`"receiver"` with its receiver classifier, such as `"kotlin.collections.Iterable"`. A rule without `receiver`
binds only a function without an extension receiver.

A rule can also name a method of a compiled Java class in a dependency or the JDK, static or not, with an
`IN_PLACE` effect. Use the declaring Java class as `owner`. Write each classifier as Kotlin reads it: a type
parameter by its name, and `java.lang.String` as `kotlin.String`. For JUnit
`Assertions.assertThrows(Class<T> expectedType, Executable executable)`, use owner
`org.junit.jupiter.api.Assertions`, `["java.lang.Class", "org.junit.jupiter.api.function.Executable"]` and
`parameter` 1. A Java method in the workspace cannot carry a rule.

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

## Compose retained results
#topic/retained/sets

`--retain` publishes the complete investigation as an immutable result on the current read basis.
`--from RESULT` starts a new pipeline from it. `--all` enumerates declarations in the `--in` and `--source-set` scope.

Pipeline flags lower to `steps` in the order that they appear.

`--minus` lowers to `DIFFERENCE`. `--with` and `--without` lower to semi and anti `JOIN` stages.
`--minus` and `--without` reject a right side without complete coverage.
Inner joins, binding rows and sub-queries need a request document.
In a request document, the right side of a set or join stage can be a `QUERY` instead of a result.
Kast runs that query first, in the same command. Use it for a question that you keep in a file.

### Example — Exclude tested functions

Use a complete retained set of callees as `$tested`.

```sh
kast query --all --kind function --in services/orders --source-set main --visibility public \
  --without "$tested" --fields name,signature,location
```

### Example — Find the callers of the overloads with one parameter list

```sh
kast query --name find --kind function --in services/orders --parameters '(kotlin.String)' --relation callers
```

[Filter flags](recipes.md#find-declarations-by-annotation-modifier-or-type) also select by annotation, modifier, modality and type. `--none annotation` keeps the declarations without one.
`--not-called-in DIR` keeps the [functions that no source below `DIR` calls](recipes.md#find-public-functions-without-direct-test-calls).

### Details — Limit relation destinations

`--relation-in DIR`, `--relation-source-set NAME`, `--relation-sources=production|test|all`, and `--relation-generated=exclude|include` lower to one `SOURCE_DOMAIN` expansion scope.
That scope applies to every `EXPAND_RELATION` stage and to a `TRACE` terminal. It restricts destinations before native enumeration.
With no relation scope flag, a hop searches every imported source set and follows the starting declaration on
generated sources, which a search excludes. With any relation scope flag, test and generated sources are
included unless a flag excludes them.
Read `relation_observations[].effective_domain` for the scope Kast used.
These flags reject when the query has no relation stage and no trace.

## Request documents
#topic/query/request

To walk one relation, run [`kast walk`](recipes.md#walk-several-hops-of-one-relation); it writes the request.
For any other `WALK`, `IMPACT`, retention, or composition, adapt one installed example.

Replace each placeholder ref with an issued ref. For a `RUN` request, set `request.execution_budget.max_results`.
Pass the document with `kast query --request FILE`, or with `--request -` when stdin holds it.

### Example — Commit a query to a file

A `QUERY_FILE` holds one `RUN` request and names the values that the caller chooses. Replace a `declaration_key`,
`relative_directory_path`, `directory` or `package_name` with `{"parameter":"NAME"}`:

```json
{"type":"QUERY_FILE","parameters":{"target":{"type":"DECLARATION_KEY"}},
  "request":{"type":"RUN",
    "source":{"type":"DECLARATION_KEY","declaration_key":{"parameter":"target"}},
    "steps":[{"type":"EXPAND_RELATION","relation":"CALLERS"}],
    "retention":"RETAIN","terminal_step":{"type":"EMIT"}}}
```

```sh
kast recipe collect --request callers.json --bind 'target=v1:function:demo.publish:(kotlin.Int)'
```

A parameter has the type `DECLARATION_KEY`, `DIRECTORY` or `PACKAGE`. Bind each one once with `--bind NAME=VALUE`.
Kast rejects an unused or unbound parameter, and a file that holds a ref, a result, an impact seed or a file offset.
`kast query` and `kast query plan` take the same two flags.

### Example — Check a committed rule

A `RULE_FILE` forbids direct calls of one function in one scope. `kast describe rule.check` prints its schema and an example.
For a JDK or library function, use its `v1:library:` key and leave `target.scope` out.

```sh
kast rule check rules/no-direct-refund.json
```

`result` is `VIOLATED` (exit 12), `PROVEN_ABSENT` (exit 0) or `NOT_PROVEN` (exit 10). Never report `NOT_PROVEN` as a pass:
read `completeness.gaps`, `unclassified` and `function_values`, which lists places such as `::refund` that can run the function.

`kast rule baseline FILE` prints the calls that exist today. Commit the output, and pass it to the check with `--baseline`.
In `baseline.differences`, `STALE` means that an entry has too many calls, and `EXCEEDED` means that a listed declaration has more calls than its entry.
`EXPIRED` means that the date of a waiver is over. Remove its calls, or ask its `owner`. Do not move the date.
`NOT_CONFIRMED` means that Kast could not read or name each caller. Keep that entry.
Do not add an entry or a waiver for a new call unless asked. When `kast rule baseline` exits 10, its output is a refusal and not a baseline.
`--format sarif` prints the report for code scanning. Read the JSON report yourself, because it has more facts.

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

`result read` delivers existing evidence without another semantic investigation. Pass the cursors that the last page returned.
Each call emits one page. Never treat a visible page as full membership.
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

`--jq` projects complete, partial, and rejected answers. The exit status keeps the completeness, so a nonzero status with projected output is still a partial or rejected answer.
On a rejected answer, project the cause and its recovery, for example `--jq '.document | {rejection, next_action}'`; a retained rejection names `next_query` under `.document.rejection.detail.evidence`.
If the filter fails on a partial or rejected answer, Kast prints the original document instead. Command, runtime, I/O, and protocol failures always print their whole document.
If the filter runs out of time on a complete answer, the `JQ_REJECTED` document holds that answer under `.answer`. Read it there, and do not run the query again. `WORKER_WAIT_LIMIT` and `WORKER_START_LIMIT` mean that the filter did not run. `TIME_LIMIT` means that the filter ran too long.

## Interpret CLI exit codes
#topic/recovery/exit-codes

A projected answer retains the original exit status. For exit 4, check the [cause code](#details--recover-from-runtime-and-query-failures).

| Exit | Meaning | Action |
| --- | --- | --- |
| 2 | Invalid command, flag, value, or request. A malformed or stale reference, a missing path, or an unknown result | Correct the call, or run the search again for a current reference. |
| 3 | Workspace root rejected, or a path outside it | Use the trusted workspace root. |
| 4 | Runtime or workspace preparation failure | Act on the cause code below. |
| 10 | A valid request without a complete proof. Every partial answer exits 10 | Report the cause and the gaps. Act on `next_action`. |
| 11 | Byte limit reached before delivery | Narrow `--fields`, or raise `--max-returned-bytes`. |
| 12 | `kast rule check` confirmed a violation | Report each entry of `violations`. Do not change the rule file unless asked. |
| 124 | Explicit time limit reached | Native work can continue. Do not retry automatically. |

### Details — Recover from runtime and query failures
#topic/recovery/runtime

| Code | Meaning | Action |
| --- | --- | --- |
| `GRADLE_DISTRIBUTION_UNAVAILABLE` | No usable `gradle/wrapper/gradle-wrapper.properties` | Tell the user. Do not create a wrapper unless asked. |
| `GRADLE_JVM_UNAVAILABLE` | The Host could not select a JDK for Gradle | Report `.document.failure.cause.gradle_jvm.reason` and the setting or action in `.document.recovery`. |
| `IMPORT_FAILED` | Gradle import failed | Report `cause`, `message`, `location` and `log` from `.document.failure.cause.gradle_import`, and the action in `.document.recovery`. Do not repeat preparation until the build changes. |
| `UNLINKED_BUILD` | The Host does not own the Gradle link | This can follow a failed first import. Report the earlier cause. |
| `BUSY` from `kast stop` | A request or a workspace preparation runs in that workspace. A preparation continues after the request that started it is cancelled. It ends when it finishes, reaches its deadline, or the Host exits. | Wait for the running work to end, then run `kast stop` again. Do not kill the Host. |

### Details — Recover from query rejections

| Code | Meaning | Action |
| --- | --- | --- |
| `READ_RETAINED_RESULT` | The `next_action` when Kast did not prove an answer complete but kept its confirmed rows | Run `next_query` unchanged. Report the rows as a partial answer. Inspect `omission_samples` for where rows can be missing. |
| `RERUN_ACCEPTING_PARTIAL` | The `next_action` when Kast refused before the read, because the answer cannot be complete | Read `evidence.omissions` for each gap and its cause. To read the confirmed rows, send the same request again with `accepted_completeness` set to `PARTIAL`, or add `--accepted-completeness=partial`. The answer is then a partial page with `completeness.state` `PARTIAL` and its `gaps`. Report those rows as a partial answer. |
| `REPORT_FAILURE` | The `next_action` when Kast kept no rows and no change to the request is known to help | Report the cause. Do not repeat the same request. |
| `REACQUIRE_AUTHORITY` | The `next_action` for a reference that this Host does not accept | Select the declaration again and use the new ref. |
| `REIMPORT_WORKSPACE` | The `next_action` when the declaration scope or a relation scope holds source in a directory that the imported model does not contain | Run the rejection's `recovery_command`, such as `kast stop --workspace /repo`, then repeat the query. The next Host start imports the Gradle project again. |
| `CALLBACK_GRAPH_UNPROVEN` | Kast cannot prove who runs a stored lambda | Do not name the enclosing function as the caller. Run `seed_query` for its source uses, or `--declared-effects` when `kast declared-effects check` shows an `APPLIES` rule. |

## Controlled edits
#topic/edit

`kast edit add-declaration` adds one declaration at an exact top-level target. `kast edit replace-body` replaces the
block body of one named, non-inline function. Each command reads one JSON request with `--request FILE` or
`--request -`: the issued `exact_target` and the `declaration` or `body` text.
Read the request documents with `kast describe edit.add-declaration --section examples --json`.
Select the exact target with `kast find NAME --fields ref` before a source change, and copy the ref unchanged.
Source changes need the user's request and an issued exact target.
Status `0` means a verified change receipt. Its `fresh_reference` names the replaced function for the next call.
Kast rejects an added declaration that existing code would then call in place of its earlier target, and restores the file.
Choose another name or place. The receipt of a verified added declaration names the compared scope in
`application.binding_comparison`; the comparison does not cover libraries.
Kast does not verify an added companion object, or an added type alias that is not of a function type.
Use your own edit tool for these.
Any other status means that Kast did not verify the edit. Read `error.explanation`: `message` gives the cause,
`next_action` gives the next step, and `source` tells what the file holds now. `compiler_errors` lists the errors that the
edit causes or that the file already had, at positions in the edited text.

| Next action | What to do |
| --- | --- |
| `CORRECT_EDIT` | Correct the declaration or the body, then send the edit again. |
| `FIND_TARGET_AGAIN` | Run `kast find` again and use the new ref. |
| `CHOOSE_ANOTHER_TARGET` | Select a target of the kind that `message` names. |
| `USE_ANOTHER_EDIT_TOOL` | Kast cannot make this edit. Use your own edit tool, then run `kast check`. |
| `MAKE_SOURCE_WRITABLE` | Tell the user that the file is read-only. |
| `CHECK_WORKSPACE_STATUS` | Run `kast status`. Send the edit again when the workspace is ready. |
| `INSPECT_SOURCE` | Look at the file and the diff, then run `kast edit restore`. Do not send the edit again before that. |
| `RESTORE_EARLIER_EDIT` | Run `kast edit restore`. When the earlier edit has ended, find the target again and send the edit again. |
| `READ_PHASE_DOCUMENT` | Read `error.plan` or `error.application` for the failure. For `SOURCE_ROOTS_NOT_IMPORTED`, run the `kast stop` command in `message`, find the target again, then send the edit again. |
| `REPORT_FAILURE` | Report the cause. Do not repeat the same request. |

A cancelled command or a missing answer does not prove that no write occurred. Inspect the source and the diff, and
never run the request again to find out.

### Details — Preview a call replacement
#topic/edit/call-replacement

`kast edit plan-call-replacement --request FILE` shows what one rule does to each use of a top-level Kotlin function.
It writes no file, so it needs no permission for a source change.
Read a request document with `kast describe edit.plan-call-replacement --section examples --json`.
`old`, `new` and `constructor` are declaration keys: read them with `kast query --name NAME --fields key --json`.
A parameter of the old function that the new call does not take needs an `ARGUMENT_IS_NULL_LITERAL` condition in `when`.

Status `0` means that `.document.plan` accounts for each use, also when calls stay. Report `summary` and each entry of
`reasons`: a use in `unchanged` is work that the rule does not do, and `detail` names the cause.
When a committed rule forbids the old function and its baseline has `waivers`, add `--rule RULE --baseline BASELINE`.
The calls that `kast rule check` reports as waived then stay with the reason `WAIVED`. Leave them, and report `waiver`.
Standard error names waivers that do not fit the source, such as `1 STALE` after a rename. Run the rule check, and tell
the user before you apply `changes`. `RULE_WAIVERS_NOT_CONFIRMED` means that there is no plan, because the check can miss
a waived call.
Apply `changes` only when the user asked for the edit, with your own edit tool. Apply only the entries with the
`placement` `OUTER`, from the end of each file to its start. Then remove the imports in `name_only` that no use needs,
and run `kast check` and the tests.
`SELECTION_INCOMPLETE` means that a use can be missing. Do not write a partial plan yourself: report `limitations`.
For `UNRESOLVED_TARGET`, run `kast check` on each file in `omission_samples`. `RESULT_LIMIT_REACHED` means more than
1,000 references, imports included: no smaller scope exists, so tell the user.

### Details — Restore a file after an interrupted edit
#topic/edit/restore

`kast edit restore` ends an edit whose Host stopped during the save. Use it when `kast status` shows an unfinished edit
that does not run now, when `source` is `UNCONFIRMED`, or when `kast stop` or `kast upgrade` reports `EDIT_UNFINISHED`.
Kast writes the original when the file holds the text of the edit, a part of a text, or nothing.
Status `0` means that the edit ended, and `.document.result.type` says how. A second run is safe.
To undo an edit that completed, add `--edit` with the `plan_identity` of its receipt. The same rules apply.
Status `10` with the cause `DECISION_REQUIRED` means that someone changed the file later, or removed it. Kast wrote nothing.
Show the user the difference between the file and `.document.cause.original`. Let the user choose between `--keep` and
`--overwrite`: `.document.commands` gives both. Never choose `--overwrite` yourself, because it loses the content.
`SEVERAL_UNFINISHED` lists one command for each edit. `EDIT_ENDED` means that the edit has another end already, and that
Kast wrote nothing: do not repeat the command.

### Details — Run an inspection profile
#topic/inspection

`kast inspection run --path src/main/kotlin --profile .idea/inspectionProfiles/Team.xml --json` runs the inspections that the
profile enables and writes no file. `.document.result.findings` gives each rule, severity, file and line. Status `0` means that
each enabled inspection read each file, also when it has findings. Status `10` means that `.document.result.gaps` names what
Kast did not read: with a gap, an empty list of findings proves nothing.

Run `kast edit cleanup` with the same flags only when the user asked for the cleanup. It makes the edits of the findings whose
`cleanup` is `AVAILABLE`. `.document.result.applied` lists them, and `.document.result.remaining` lists each finding that stays
with its reason. Do not make the edit of a `NEEDS_CHOICE` finding yourself: show it to the user.
`OVERLAPS_ANOTHER_EDIT` means that a second run can make the edit. `SOURCE_CHANGED` means that Kast wrote nothing: run it again.
Kast compiles only the changed files. After a cleanup, run `kast check .` and the tests.

## Fresh sessions
#topic/session/update

A core update interrupts owned work and invalidates Host-issued references after a Host transition.
Kast writes no agent configuration and does not refresh exported skills.
After an update, refresh the agent plugin or re-export the standalone skill, then start a fresh agent session.
A standalone skill export keeps its bytes until explicit removal or another output directory.
