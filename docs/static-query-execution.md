# Static query execution

This contributor reference explains query execution, callback proof and the rules for reuse of facts.
For a first explanation of the results, see [What does a complete answer prove?](public/answers.mdx).
Only a named test establishes its stated behavior.

## Scale acceptance target

The target workload is a current semantic index for 500–750 modules and roughly
30 million Kotlin lines. The acceptance ceiling is 60 seconds for a complete
query, including its RETAINED RESULT and completion evidence. Compilation,
project import, and initial indexing are measured separately. This is an
acceptance target, not a measured capacity claim.

## Execution and composition

Use exact declaration identities and the existing typed pipeline. Apply cheap
name, kind, directory, and source-set constraints before collecting candidates.
`WHERE` filters a stream; `PROJECT_BINDING` selects a named cell; relation
expansion maps each admitted declaration to its related rows. Set operations
combine by exact identity, and joins preserve both cells and their evidence.
These operators already express much of the proposed map/flatMap algebra.

`WALK` expands a deterministic priority frontier and suppresses repeated node
expansion while preserving incoming edge evidence. Its default extent is
`EXHAUSTIVE`: completion proves exhaustion of the reachable finite graph inside
the declared expansion domain. Resource grants retain an unfinished frontier;
they never shorten the original question. Explicit `THROUGH_DEPTH` extent proves
only the selected depth-bound question. Public `maximum_depth` selects this
bounded variant; omission or null selects exhaustive traversal. Exhaustive walks
default to workspace expansion, while explicit depth-bound public walks retain
the seed-domain default. An explicit expansion policy overrides either default.
A composite relation expression per hop needs a separate typed contract; the
current walk selects one relation kind. Depth representation overflow remains
`DEPTH_REPRESENTATION_EXHAUSTED`, distinct from reaching a requested bound.

Automatic execution now drains symbols, occurrences, traversal records, and
binding rows under one invocation allowance. It follows issued continuations,
including empty pages, without rerunning the source search. Binding names and
mode survive accumulation. Mixed row families or binding modes fail closed.
Strict value paths accumulate against the original investigation ledger. Completion
requires every original path exactly once and discharged ledger obligations. A
complete-only impact witness first completes that same investigation, then presents
a retained section with the original question and path identities. Shared ledger
objects are charged once; each page still charges its rows and references.

Presentation size is separate from SEMANTIC COMPLETION. A bounded preview may
point to retained rows and independent evidence pages. Reading a RETAINED RESULT
does not run the semantic query again. An exhausted upstream prefix cannot become
complete merely because its preview fits.

A `RUN` accepts only a complete answer by default. With `accepted_completeness` set to `PARTIAL`, it returns the
confirmed rows of a partial answer, which never proves that a row is absent. The proof model is
`COMPILER_RESOLVED_STATIC_V1`, or `COMPILER_RESOLVED_DECLARED_EFFECTS_V1` when a
run applies a declared effect set. The retained original question
records the model. Public RESUME accepts only already-produced output;
semantic page continuation belongs to the internal runner.
Unproven completion is a closed rejection variant. Investigation failures distinguish
missing original evidence, incomplete original path selection, and unresolved required
obligations. Mutable flow, cyclic path expansion, unsupported transfers, and exhausted
budgets still reject strict completion; retained evidence preserves their qualifications.
Rejected prefixes retain their full evidence when bounded storage admits them;
storage rejection is explicit. Evidence reads retain the completeness and
original coverage separately. A historical producer checkpoint does not grant a
new strict execution allowance.

A retained policy rejection is published only when its fitted rejection matches
the prepared page exactly. Host freshness, deadline, and lifetime failures still
revoke unpublished evidence. Publishing the evidence preserves the
rejection.

## Callback evidence

The strict completion policy admits a finite static callback graph from exact
direct and bound argument flows. Typed nodes distinguish named callables,
anonymous bodies, and supplier-specific formals. Typed edges distinguish supply,
forwarding, invocation, and a body's call to a named target. Graph admission
checks exhaustive scans, exact owners, the original workspace basis, and absence
of unresolved obligations.

A bound argument's `EXHAUSTED_GRAPH` forwarding
witness inventories every reachable exact formal and compiler-confirmed edge,
including edges that close a recursive component.

Forwarding through local
immutable aliases retains the ordered compiler transfer chain on the forwarding
edge: each local binding and read carries its exact owner, source site, destination
site, and role. Direct forwarding carries an explicit empty transfer list. Mutable
aliases retain their escape obligation. Each formal body is scanned once. The enclosing query must separately exhaust its observation inventory.
Existing flow projections retain
the derivation witnesses without converting lexical containment into a named
call edge.

A callback parameter summary contains detached compiler evidence for one exact
formal parameter and SEMANTIC BASIS. Its finite graph retains all forwarding
edges; each terminal invocation retains one simple rooted path. The relation
request may reuse an exhaustive summary for several supplied callbacks. Each
reuse separately validates its supplier binding, anonymous body, and owner
activation obligations. The cache is
request-owned, contains no PSI, and shares the existing retention budget.

This does not establish runtime activation. Mutable storage, unmodeled captures,
external transfers, and unresolved callback routes retain their typed obligations. An exhausted closed
recursive graph with no terminal invocation is a complete static empty invocation
inventory. It does not prove that the supplied callback executes, or that the
recursive code terminates at runtime. Missing graph inventory, unproven forwarding,
and exhausted resource grants remain typed rejections.

Kotlin `lazy` initializers use a separate deferred-supply proof with exact compiler mapping and a reviewed set of binary class digests.
The graph keeps property suppliers and constructor references without an invocation count. A `by lazy` property delegate is the `callback-deferred` caller of the calls in its initializer; any other use of `lazy` names no caller.
Unknown binary sets and unsupported supplies keep finite rejections.

## Captured assignments in forward impact

To tell which value reaches a read of a local `var`, follow its `LOCAL_BINDING`
and `LOCAL_READ` transfers. A `ValueCapturedAssignment` links the exact producer
call and assignment to the outer declaration. For example, in
`run { value = replacement() }`, the new definition becomes available when
`run` completes normally. A later assignment supersedes it. A refinement of the
old definition cannot qualify a read of the new one.

Kast admits the top-level and receiver overloads of Kotlin `run`, plus `let`,
`also`, `apply` and `with`, when the compiler resolves the selected callback
parameter to an `EXACTLY_ONCE` binary contract. The call must be a direct
statement in the local's block. The lambda must contain a single direct
assignment with a resolved producer call. Kast checks the complete write
inventory for that declaration. Assigning a value to the local gives no
evidence that the receiver or the scope function result carries that value.

If a query requests reads on both sides of the call, a single producer can
reach only its own reads. Kast keeps `REQUESTED_SITE_RELATIONSHIP` for any
requested site with neither a witnessed path nor a proven scope exclusion.
The assignment itself can still be resolved.

A conditional write, early return, stored lambda, deferred call or competing
unmodeled write leaves the mutation unresolved. See `NativeCapturedMutationTest`
for exact consumer markers, `NativeCapturedMutationLifecycleTest` for paged
reads and stale evidence, and `NativeCapturedMutationQueryTest` for retained
impact paths and checkpoint restoration.

## Validation boundaries

Run the repository's release-aware routine gate so packaged metadata uses a
current numeric release version:

```shell
mise exec -- python3 distribution/release/run_product_gate.py
```

The routine gate checks production rules, generated contracts, packaging, and
architecture. It does not establish live IntelliJ semantic behavior or enterprise
query latency. Report native tests that the runner skips separately.

Focused production-rule tests compare automatic and explicit page draining,
including empty pages, independent evidence pagination, retained reads, and row
families. Formal-summary tests use two suppliers for one formal, reject a different
basis or parameter, and exercise retention limits. Snapshot relation tests compare
independent expected edges at several page grants with unrelated and wrong-kind
negative controls.

### Static callback fixture

`fixtures/static-callback-fixture` has three modules. They separate
lambda suppliers, the forwarding component, and a terminal parameter invocation.
The component includes a self cycle, self recursion with a direct parameter
invocation, and mutual recursion with a terminal route into the invocation module.
This preserves acyclic Gradle module dependencies while exercising recursive
formal edges. The composed Host boot check and the installed lifecycle probe open copies of this fixture.

`fixtures/immutable-callback-fixture` supplies sources that the `:relation:intellij` tests compile.

Named callable references retain a separate callable-value observation. The
reference site does not become a named `CALLERS` or `CALLEES` edge.

## Immutable callback flow

A complete graph of an immutable callback value does not prove a complete caller list or callee list.
`CallbackRunner` proves who runs one callback body, with each enclosing lambda taken into account. `CallbackRow` reads that proof for a `CALLERS` row and for a `CALLEES` row, so the two answers name the same runs.
`CompleteCallbackCallAccount` admits an observation only with a `CallbackCallAccount`: a row holds the call, or the proof shows that no declaration the list could name runs it.
The adapter records `OVERRIDABLE_CALLEE` for a default value of an overridable member, so its graph is not complete.
A supplied use runs the value unless an exhaustive scan finds no invocation. The scan reads each formal that receives the value, so a forwarding edge alone is no run.
A `lazy` value outside a property delegate has no such row, because any reader of the value can run its body.
A `CALLEES` row names the call in a direct argument only when the receiver runs the argument in place.
A declared invoker or a `lazy` delegate runs the call later and is its caller. The function that supplies the lambda has no `CALLEES` row for the call, and its list stays unproven.
A value that runs with no row rejects completion with `UNSUPPORTED_CALLBACK_SUPPLY`.
A source-relationship answer that ends in `TRACE` keeps its own admission.

Immutable callback transport now reuses the normal try/catch result proof owner.
Forward use enumeration and backward supplier resolution retain each branch's
exact try range, branch range, catch ordinal, and `NORMAL_COMPLETION` condition.
Nested branches preserve their ordered witnesses through local aliases and
factory returns. Each candidate consumes the existing shared work grant; retained
branch witnesses consume the callback evidence budget. This proof describes
possible static flow, not exception feasibility or runtime activation.

`finally` remains unsupported. Explicit factory returns crossing a finally boundary
are rejected with `FINALLY_UNSUPPORTED`, including a return overridden by the
finally body. Abrupt callback factory alternatives retain `ABRUPT_COMPLETION`;
Unit or unavailable compiler types and exhausted grants remain rejected.

A factory's returned body can hold immediate explicit call expressions, exact
captured-formal invocations and named compiler targets. Compiler-backed capture
checks reject unmodeled nonlocal properties and getters.
Operations, subjectful `when` equality, array access, interpolated templates, loops,
destructuring, delegates,
and object or class declarations reject with `UNSUPPORTED_CALLBACK_SUPPLY` until
their implicit execution has an owned proof. Constant strings and simple explicit
calls remain supported.

## Fact eligibility

Three fact families have separate eligibility boundaries. Complete formal
summaries depend on their module dependency closure. Exhaustive reverse supplier
inventories depend on the full workspace, including the absence of additional
suppliers. Complete initial named `CALLERS` and `CALLEES` partitions admit only
named facts: `CALLERS` depends on the full workspace and `CALLEES` on the subject's
module dependency closure. Mixed callback evidence, omissions, incomplete results,
and continuation pages are ineligible for this named-fact cache. Continuations and
retired references are never rebound to a new read authority. Each reused fact is
instantiated against independently revalidated current inputs before publication.
