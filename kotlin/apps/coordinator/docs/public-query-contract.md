# Public tool and query contracts

The caller supplies intent; Kast establishes semantic evidence. Each public operation has one schema-bound admission.

## Current intent surface

`tools.schema.json` is the authored authority for four operations. Its `contractVersion` names the current grammar.
`packaging/internal/query/generate-public-query.py` generates their DTOs, defaults, identities, descriptions, and admission parameters.
Edit the authored schema. Run the generator after authored changes converge.
`kast describe` prints the packaged schemas of the installed release.

| Schema entry | Canonical owner | Public command |
|---|---|---|
| `query_symbols` | `query.run` | `kast query`, `kast result`, `kast source` |
| `check_diagnostics` | `diagnostic.check` | `kast diagnostic check` |
| `add_declaration` | `change` | `kast edit add-declaration` |
| `replace_body` | `change` | `kast edit replace-body` |

The schema entry names are internal. A user or an agent types the public command.

### Query actions and terminal output

`kast query --request` reads one JSON document from a file or stdin. Its `request` object holds exactly one action:

| Action | Required input | Meaning |
|---|---|---|
| `RUN` | `source`, `terminal_step` | Run optional ordered transformation `steps`, then the selected `EMIT` or `TRACE` terminal. |
| `RESUME` | Issued `continuation` | Deliver already-produced output with an issued `query-output:v1` continuation and an optional presentation budget. No semantic stages run. No public action issues such a continuation today. |
| `READ_RESULT` | Issued `result` | Present immutable retained rows with an optional `cursor` and matching typed `output`. No query stages run. |
| `READ_SOURCE` | Issued `candidate_ref` | Read the exact source anchor through the source owner and preserve its authority and freshness failures. |

A `RUN` source can select declarations, one declaration by its key, indexed text, a declaration at a file offset, exact-symbol references, or a retained result.
It can also select an impact investigation.
Exact case-sensitive name matching is the discovery default. Source scope restricts discovery only, and ordered steps stay ordered.
Omitted, null, or empty `steps` means no transformations. A retained-result source accepts optional issued `row_ids`.

A `RUN` requires exactly one non-null `terminal_step` object tagged `EMIT` or `TRACE`.
`EMIT.output` selects `SYMBOLS`, `OCCURRENCES`, `TRAVERSAL_RECORDS`, `BINDING_ROWS`, `VALUE_PATHS`, or `IMPACT_WITNESS` for the admitted final row kind.
`TRACE.output` accepts only `SYMBOLS`. Its `expansion_scope` belongs directly on the terminal and defaults to workspace expansion when omitted or null.
`TRACE` cannot appear in `steps`. RUN-level `output` and `trace_options` reject.
Retention and execution budget remain on `RUN` and govern the whole query.
EMIT permits at most 1000 transformation steps. TRACE permits 999 before its canonical TRACE suffix.
The other three actions reject `terminal_step`.

`READ_RESULT` supports the same output vocabulary for the retained row kind.
Its `output` field stays on `READ_RESULT`.
Omitted or null terminal output or `READ_RESULT.output` selects `SYMBOLS` with `NAME` and `LOCATION`.
Explicit symbol output requires `fields`. An empty array requests identity and kind only.
Occurrence output preserves each relation fact and repeated use site. Traversal-record output preserves depth and its relation fact.

Use `READ_RESULT` with matching typed output to present retained occurrence or traversal-record rows.
Delivery does not rerun the query. Other omitted or null controls use the authored defaults.
For a result source, omitted or null `row_ids` selects all rows. An empty `row_ids` array selects no rows.
A selected result keeps its original qualification and omissions. A subset cannot prove coverage of excluded rows.

Example handles are illustrative. Schema admission proves syntax, not issued authority.
Use unchanged handles from preceding responses in the current workspace.

### Declaration keys

The `KEY` field returns `{"type":"AVAILABLE","value":KEY}`, or `{"type":"UNAVAILABLE","reason":REASON}` for a declaration without a key.
A `DECLARATION_KEY` source takes that value unchanged in `declaration_key`, with an optional `scope`.
`DeclarationKey` in the symbol contract owns the format:

```text
v1:<kind>:<qualified name>[:<overload>]
```

`<kind>` is `class`, `constructor`, `enum_entry`, `function`, `property` or `type_alias`.
Functions and constructors always have an overload. Its parts have one order, and each part except the value parameters is absent when it is empty:

| Part | Example |
|---|---|
| Type parameters with their bounds | `<T:kotlin.Number&kotlin.Comparable<T>,R>` |
| Context parameter types | `context[demo.Log,demo.Clock]` |
| Extension receiver type | `[kotlin.String]` |
| Value parameter types | `(kotlin.Int,vararg kotlin.String?)` |
| Type of a hidden declaration | `:kotlin.Int` |

Kast writes each type itself, so an update of the compiler does not change a key:

| Type | Text |
|---|---|
| Class | Its qualified name. A name that needs backticks in source has them: ``demo.`Some Test` ``. |
| Function type | Its class: `kotlin.Function1<kotlin.Int,kotlin.Unit>`. |
| Nullable, and definitely not null | `T?`, `T&Any` |
| Projection | `out kotlin.Number`, `in kotlin.Int`, `*` |
| Java type with unknown nullability | `kotlin.String!`, or `(LOWER..UPPER)` when the two ends differ in more than null |

| Declaration | Key |
|---|---|
| Overload | Its overload part makes it different: `v1:function:demo.add:(kotlin.Int)` and `v1:function:demo.add:(vararg kotlin.Int)`. |
| Extension function or property | It states its receiver: `v1:property:demo.size:[kotlin.String]`. |
| Constructor | It states its class: `v1:constructor:demo.Order:(kotlin.String)`. |
| `@Deprecated` with the level `HIDDEN` | It also states its own type, because Kotlin permits a second declaration that differs only there: `v1:function:demo.total:():kotlin.Int`. No other key states a return or property type. Two hidden declarations that differ only in `@JvmName` share a key, which answers `AMBIGUOUS`. |
| Private top-level declaration | Two files of one package can each declare it with the same key. `scope` separates them only when their directories or source sets differ. |
| Generated member, such as `copy` | It has no source declaration, so no row and no key. Use the class or the constructor property. |
| Local declaration, or a member of a local class | `UNAVAILABLE` with `LOCAL_DECLARATION`. |
| Function of the JDK or of another library | It has a [library key](#library-keys). |
| Other library declaration | `UNAVAILABLE` with `LIBRARY_DECLARATION`. No kind of key names a class, constructor, property or field of a library. |
| Declaration in a generated source root | `UNAVAILABLE` with `NOT_AUTHORED_SOURCE`. The search for a key reads authored source only. |
| Declaration with a type that does not resolve, or with a name that the JVM does not permit | `UNAVAILABLE` with `UNSUPPORTED_SIGNATURE`. |

These changes keep the key: a move within a file, a move to another file of the package, a different alias for the same type, a new name for a parameter, and a new return type of a declaration that is not hidden.
These changes give another key: a new name for the declaration, its class, its package or a type parameter in its overload, and a different bound, receiver, context or parameter type.
A key holds no file, snapshot or workspace, so another checkout of the repository gives the same one.

#### Library keys

A function that a class file declares has a key with the kind `library`. The functions that the compiler adds, such as `values()` of an enum and the accessors of a Java record, have none. The key of a function whose class has no package gives `SEARCH_INCOMPLETE`. A second kind says how the library declares the function, and so how the key writes the parameters:

| Function | Key |
|---|---|
| Method of a Java class | `v1:library:java_method:java.nio.file.Path.of:(java.lang.String,java.lang.String[])` |
| Kotlin function | `v1:library:function:kotlin.io.println:(kotlin.Any?)` |

A Java method states the erased Java type of each parameter: `java.util.List` without its type argument, the first bound of a type parameter, and an array for `String...`. The Kotlin type is not stable there, because a new version of a library can add `@NotNull` to a parameter. A Kotlin function has the overload part of a source key.

The key names no library and no version. The build can hold more than one copy of a function, such as the JDK of two toolchains or two versions of a library, and a call binds to one of them. So a library key means each copy, and the query starts from all of them. A row can appear once for each copy.

Kotlin knows some Java methods under another name when their class implements a Kotlin type. For example, `size()` of `java.util.ArrayList` is the property `size`, `remove(int)` is `removeAt`, and `intValue()` of `java.math.BigDecimal` is `toInt()`. Such a method has no key, and Kast rejects one that you write with `DECLARATION_WITHOUT_KEY`. Its overloads keep their keys, so `v1:library:java_method:java.util.ArrayList.remove:(java.lang.Object)` finds each use of that overload.

The copies have one key only while the function is the same in each version:

- When one version declares the function in Java and another in Kotlin, no key names both. Kast rejects both keys with `SEARCH_INCOMPLETE`. Use one version of the library.
- A new version can change the text of the key: a new parameter, also one with a default value, a new name for a type parameter, or `T?` in place of `T`. The key then names the versions with the old text only. Ask with each key that `kast query --library` prints for the name.

Kast searches for the class or package that the name gives, so a common name such as `start` does not make the search longer. It reads class files only, so a function that only a source archive declares is `NOT_FOUND`. A library key admits no `scope`, because a scope selects source. Kast can add other kinds later, for example for one library or for a JVM descriptor. The two kinds above then keep their meaning.

For a source key, Kast searches the scope for the name and compares the compiler identity of each match. A match runs the rest of the query on that declaration.
The search always must be complete, also when `accepted_completeness` is `PARTIAL`. It uses the budget of the query.
`DECLARATION_KEY_REJECTED` states the key and one reason:

| Reason | Meaning | `next_action` |
|---|---|---|
| `NOT_FOUND` | No declaration has the key. `candidates` lists those with the same name and kind. | `CORRECT_REQUEST` |
| `AMBIGUOUS` | More than one source declaration has the key. `candidates` lists them. Narrow `scope`. | `CORRECT_REQUEST` |
| `SCOPE_WITHOUT_LIBRARIES` | The key names a library function and the source has a `scope`. Remove `scope`. | `CORRECT_REQUEST` |
| `SEARCH_INCOMPLETE` | The search did not finish, or two versions of a library declare the function in Java and in Kotlin. So it proves neither. | `ADJUST_BUDGET_OR_SCOPE` |
| `DECLARATION_WITHOUT_KEY` | The search finished, but the compiler gives no key to the library function, or to an overload that Kast cannot tell from it. This is so for a Java method that Kotlin knows under another name, and for a library function with a type that does not resolve. A larger budget does not help. Use another declaration. | `CORRECT_REQUEST` |

Each candidate has its key, file and offset. The list holds at most 20, and `omitted_candidates` counts the rest.

### Filters, sets, and joins

The `WHERE` step carries one structured predicate.
A `VISIBILITY` predicate has a nonempty unique `values` list drawn from compiler-established visibility states.
A `PRIMITIVE` predicate selects `NAME`, `KIND`, or `FILE` and one operator: `EQUALS`, `NOT_EQUALS`, `STARTS_WITH`, or `ENDS_WITH`.
Its literal must be nonblank and contain at most 512 characters.
A `NOT_CALLED_IN` predicate has an `expansion_scope`, as an `EXPAND_RELATION` step has. It keeps the functions that no source in that scope calls.
One call removes the row, also when the rest of the search is incomplete. A search that is complete and has no call keeps it.
In each other case the row leaves the answer, `failures` or the omissions name the reason, and the answer is incomplete.
The full schema rejects unknown variants, fields, operators, and malformed values before canonical lowering.
Typed lowering preserves the admitted field, operator, literal, and visibility values.

`CONCAT` accepts exact-reference or retained-result inputs and preserves order and multiplicity.
`INTERSECT`, `UNION`, `DIFFERENCE`, and `JOIN` compare their rows with a [right operand](#right-operands).
They compare canonical semantic identities and keep qualification. An incomplete right operand cannot establish absence for `DIFFERENCE`.
`DISTINCT_SYMBOLS` removes duplicate identities only where explicitly placed.

A retained result owns its row IDs.
These IDs cannot substitute for result references, exact-symbol references, execution continuations, or presentation cursors.

`JOIN` compares canonical symbol identity.
An `INNER` join yields binding rows with two distinct column names.
Each pair keeps both exact references, relation evidence, occurrence evidence, and multiplicity.
`PROJECT_BINDING` selects one named cell and returns to symbol stages, including `DISTINCT_SYMBOLS` and `WALK`.

A retained binding result can seed a later run. Issued row IDs select pairs before projection.
The selected cell keeps its own evidence. The result keeps coverage, omissions, and failures.
Incompatible stages and unknown column names reject during admission.

`SEMI` and `ANTI` joins keep the left symbol stream and can feed later stages.
An incomplete right operand rejects `ANTI` join.
`READ_RESULT` presents retained binding rows with `BINDING_ROWS` output and preserves pairs and row IDs.
Binding rows cannot serve as the right operand of a symbol join. The public grammar has no alternate join key.

### Right operands

A right operand is a retained result, optionally selected by its issued row IDs, or a sub-query:

```json
{"type":"QUERY","source":{"type":"ALL_DECLARATIONS","declaration_kinds":["FUNCTION"]},"steps":[{"type":"EXPAND_RELATION","relation":"CALLEES"}]}
```

Kast runs each sub-query before the query that holds it, in the same invocation and on the same read basis.
The sub-queries and the outer query share one execution budget. Two equal sub-queries run once.
The answer of a sub-query stays inside the invocation. Kast issues no result reference for it.

A sub-query uses every source except `IMPACT` and has no `terminal_step`. Its last step must leave declarations.
After an `INNER` join, add `PROJECT_BINDING`. Sub-queries nest at most 8 levels.
Admission rejects any other shape and names the rule in `steps.right`.

`DIFFERENCE` and `ANTI` join accept only a complete sub-query, also when the run accepts a partial answer.
Otherwise the query rejects with `RIGHT_INPUT_INCOMPLETE`. The rejection does not name the step or the missing evidence.
Run the sub-query alone to see them. For the other steps, the gaps of a sub-query reach the answer.

The [generated row compatibility table](../../../../agent-tools/references/query-row-compatibility.md) records the existing `QueryRowAdmission` transitions.
Terminal selection does not prove row compatibility. Impact witness output keeps its protocol route through value paths before presentation.

### Traversal and completeness

`WALK` takes a relation and defaults to exhaustive breadth-first traversal within the workspace expansion domain. Omitted or null `maximum_depth` selects the canonical `EXHAUSTIVE` extent. An explicit `maximum_depth` from 1 to 1000 selects `THROUGH_DEPTH` and remains subject to the hosted bounded-depth ceiling; its omitted expansion policy retains the seed domain. An explicit `expansion_scope` is preserved in either case. Resource limits preserve the original extent and reject when requested completeness is unproven. Optional bounded-fan-out exploration preserves its qualifications. The stage composes the existing traversal domain operation under the query execution budget.

Query results keep depth-bearing records and walk observations with frontier, progress, strategy, partial expansions, and coverage.
Public RUN needs complete semantic execution by default. It has no implicit work or time limit; `max_elapsed_ms` sets an explicit timeout.
With `accepted_completeness` set to `PARTIAL`, it returns confirmed rows, which never prove absence.
Public RESUME only delivers already-produced output.
It cannot continue an unfinished walk or increase its semantic grant.

### Admission and public identities

`PublicToolContract` validates the full schema, decodes generated syntax, and performs pure lowering. `AdmittedPublicTool` has a private constructor and keeps tool identity, typed syntax, and a closed query, source, diagnostic, or change request. Re-encoding uses retained typed syntax; a request admitted for one tool cannot be reused under another tool's schema merely because both own `query.run`.

Null controls are an intentional property of this surface. Unknown/mixed shapes, duplicate sets, invalid lexical paths and unsupported controls reject. Parameter corrections contain only bounded static rules and parameter names. Raw input values and source payloads are not copied into correction text.

Tool identity is separate from canonical operation identity. The operation owns effect, approval, budget and output contract. Query composes the relation and traversal domains, and candidate lookup stays opt-in.

The query `OCCURRENCES` output presents individual relation facts after `EXPAND_RELATION`.
`TRAVERSAL_RECORDS` presents bounded multi-step reachability after `WALK`.

### Result evidence and tests

Query binding rows carry two named cells and preserve each matching pair. Query symbol rows carry exact-symbol references. Occurrence rows carry an exact reference and a structured relation fact; traversal-record rows add depth. Result omissions retain the exact subject, relation kind, and provider omission evidence. Walk observations retain strategy, progress, partial expansions, and incomplete coverage. Separate candidate lookup may return candidate references; these are not query output. Exact-symbol references, retained-result references, execution continuations, and result presentation cursors have different owners and cannot substitute for each other.

Runtime restoration owns authenticity, workspace, lifetime, epoch and scope. Input schema acceptance proves syntax only. Complete/partial/rejected outcomes, item failures, signatures, occurrence facts, and traversal evidence remain intact; a qualified empty result is not proof of absence.

The [question guide](../../../../docs/public/use.mdx) contains current examples.

## Discovery measurements in agent output

Compact discovery observations omit `examined_work_units`, `inventory_files`, `reacquired_files`, `examined_leaves`, `inventory_nanoseconds`, `declaration_scan_nanoseconds`, and `projection_nanoseconds`.
Omission means that this presentation does not supply a measurement. It does not mean zero work.
Verbose output keeps the exact values. Compact output keeps universe, ordering, progress, stop causes, authority, and required collections.

The hosted diagnostic owner receives one measurement offer after each native discovery page returns.
It writes `kast_discovery_page` records and publication counts in the read receipt.
Each read can publish at most 16 page records, subject to the configured diagnostic limit.
Suppression and logger failure keep separate finite outcomes. Neither outcome changes the semantic page or proves zero work.

## Admission and evidence

`tools.schema.json` is the only authored public query input grammar. Its generated Kotlin DTOs and admission parameters are checked by `:coordinator:verifyPublicQueryGeneration`. `PublicToolContract` validates the selected tool schema, decodes typed syntax and lowers it to the canonical operation. The schema and tool identities remain attached to the admitted request, so a validated value for another tool cannot be substituted.

Omitted or explicit null controls normalize once through the generated defaults. Invalid and empty values retain their own meaning. Unknown fields, duplicate sets, unsupported stages and lexical errors reject before effects.

Canonical query execution owns workspace, semantic basis, exact reference restoration, resource limits, coverage and compiler evidence. Schema admission grants no compiler authority. Ordered stages and exact token bytes survive lowering and encoding. Retained results are immutable, bounded, and bound to the semantic basis that produced them. Reusing a qualified result preserves its positive rows, incomplete coverage, and omissions; a qualified empty result cannot establish absence. A requested retention can fail for capacity without erasing the returned query result.

Public admission accepts only the `query-output:v1` retained-output token family with its bounded UUID syntax. It rejects internal `query:v1` execution continuations, malformed tokens and `result:v1` references before canonical lowering. The caller sends only issued output continuation bytes and an optional presentation budget. Output delivery preserves the original query, semantic basis and execution outcome; it never reruns semantic search or changes its grant. A result cursor addresses a presentation page inside one separately supplied retained result and never resumes semantic execution. Expired, evicted, mismatched and stale retained state rejects. Query set membership uses canonical semantic identity, not names or token-string equality.

## Verification

Run `:coordinator:verifyPublicQueryGeneration`, focused `PublicToolContractTest` and `PublicToolSchemaTest` after public admission changes. Run `verifyJsonContracts` and `verifyKastArchitecture` for the repository-wide contracts. A generated-schema check proves projection parity; it does not prove native compiler behavior or external model acceptance.
