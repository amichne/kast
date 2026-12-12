# Kast recipes

Read the section that a question needs. The [skill](SKILL.md) covers `kast find`, the default lookup.
Run every command from the workspace root.

## Find options

`kast find deleteByPrefix` prints:

```text
deleteByPrefix: complete.
- demo.Store.deleteByPrefix at src/main/kotlin/demo/Store.kt lines 12-30, used 3 times.
  - src/main/kotlin/demo/Cleanup.kt: 1
  - src/test/kotlin/demo/StoreTest.kt: 2
Text matches that no declaration or use accounts for, 1:
  - src/main/kotlin/demo/Admin.kt: 1
```

- Name several symbols in one call, such as `kast find save load`. Each name prints its own answer.
- The span after `at` is the declaration's file and lines. Read only those lines when that is all you need.
- Each file below a declaration counts its compiler-resolved uses there.
  The count leaves out imports, documentation links, callable references such as `::deleteByPrefix`, and labels such as `this@save`.
- A use of a class includes each place where its name stands for its companion: `Verdict.error(x)`, and
  `Gateway(x)` through the companion's `invoke`. An import alias of the class counts in the same way.
  `error(x)` without the class name is a use of `error` only.
- The text matches count, per file, the lines with a word match that no declaration or resolved use accounts for,
  such as comments, strings, and reflection. Each match needs its own resolved use: a line with one resolved use and
  one other match is listed.
  A declaration accounts for its name token even after a comment or annotation. A listed Java class also
  accounts for its constructors' names. If constructor selection is incomplete, keep the remaining text leads.
  When no declaration matches, the text is the answer, so the lines are listed.
- A rejected or incomplete search says `not complete` and names its reason, on the answer or on one declaration.
- Each list shows its first 10 files or lines and says how many more it leaves out. The totals count every entry.
  Pass `--max-sites N` or `--max-sites all` for more.
- `--fields` adds data only when you ask for it. Pass a comma-separated list:
  - `lines`: each use and text match as `line: text`, grouped by file.
    A file under a Gradle test source set, such as `src/test/` or `src/integrationTest/`, keeps its count.
  - `tests`: the lines of test files too
  - `ref`: each declaration's exact ref, for `kast recipe call-sites` and `kast recipe verdict`
  - `verdict`: the verdict of each use list
  - `counts`: the documentation links, imports, callable references, and labels left out of the counts
- `--json` prints one JSON line per name for a script: `declarations` with `at`, `sites` and `sites_total`, then
  `text_only` and `text_only_total`.
- `--in DIR` and `--kind KIND` select among same-named declarations.
- Declarations inside function bodies are not searched unless you add `--locals`, which reads source and is slower.
  The answer says `Locals not searched.` when they were left out.
  More than 10 is refused with the total and the first 20 candidates by file. Select one, or raise `--max-declarations N`.
- `--relation-in DIR`, `--relation-source-set NAME`, `--relation-production-only`, and `--relation-exclude-generated`
  scope the uses. `--relation-in DIR` also scopes the text search.

An answer is complete only when the declaration search and every use list are complete.
A name with text matches and no declaration is never complete. It can be a local or a library symbol.

## What only Kast can do

Choose the strongest capability that answers the task:

1. **Prove absence.** A complete, empty result proves that no match exists in the stated scope.
   Text search can show presence. It cannot prove absence.
2. **Combine exact sets.** Keep results with `--retain` and combine them by compiler identity.
   Use intersection, union, difference, semi joins, and anti joins. Overloads and same-named declarations stay distinct.
3. **Map an edit, then verify it.** `TRACE` lists the affected declarations and files before the edit.
   After the edit, `diagnostic check` compiles exactly those files without a Gradle build.
4. **Follow values.** `IMPACT` follows a produced value forward and records each boundary that it cannot resolve.
5. **Separate stored lambdas.** Each `callers` row tells why it is a caller: the call text, a lambda that runs in place, the member that runs a stored lambda, or a `by lazy` property.

## Decide first

Use Kast for any lookup of a specific symbol, with `find` as the default. Reach for the other recipes when the claim
depends on resolution or on completeness:

- which overload or same-named declaration a name or call selects
- callers, callees, implementations, overrides, or references outside one file
- "none", "never", "only", "all", or "unused" in the claim
- compound questions over two or more relationships
- the affected surface of an edit, and its compiler diagnostics afterward
- any answer that depends on input outside the tracked files, such as a binary dependency's declarations or the projects that the build imports

Source text alone cannot decide that last kind of question. Query Kast before you report that the evidence is insufficient.

Read a file directly for its content. Search strings, log messages, comments, docs, and build files with `grep` or `rg`.

## Run queries through `kast recipe`

`kast recipe` runs Kast, reads every result page, and prints one answer as text. `--json` prints the JSON document.
It runs the `kast-recipe` script in this skill's directory, so `scripts/kast-recipe` takes the same arguments.

```sh
kast recipe verdict --name OrderService --in services/orders --source-set main --kind class \
  --fields name,signature,location
```

Pass ordinary `kast query` flags. The command adds `--retain`, `--jq`, and a large return budget, so do not pass them.
Read the verdict, its basis and the rows together.

- The `Verdict:` line says `complete` with the row count, or names what keeps the result from being complete:
  its status, a search that is not exhaustive, failures, omissions, and incomplete evidence.
  It also counts the stored-lambda calls that have no caller row.
- The model and each selected pack show the basis of a caller answer. A selected pack can have no applied rules.
  With `--json`, inspect `verdict.completion.model` and `verdict.completion.packs[].rules[]`.
- The `Result:` line names the retained result. Pass it to `--from` or to a set stage.
- Each caller row gives its connections. With `--json`, inspect `items[].connections[].attribution` for symbols
  or `items[].relation.attribution` for occurrences. Check each connection for callers with several sites.

A result is **complete** only when its verdict line says `complete`. With `--json`, that means `verdict.type` and
`verdict.status` are `complete`, `exhaustive` is `true`, `failures` and `omissions` are `0`, and `evidence_complete` is `true`.
Check text-only matches and unresolved dependencies before inferring absence from the imported model.
Match the strength of each claim to the verdict:

| Verdict | Claim |
| --- | --- |
| Complete with rows | "Exactly these, in this scope." |
| Complete and empty | "None found in this scope and imported model." |
| Qualified or rejected | "At least these." Report the omissions and failures. Never claim absence. |

A Kast rejection prints its document as an outline, with Kast's status. A refusal by the recipe prints `Refused:` and its reason.
Never repeat a query to recover output.

## Select exactly

Put each known constraint on the first call:

```sh
kast recipe verdict --name OrderService --in services/orders --source-set main --kind class \
  --fields name,signature,location
```

Select one row by its file and signature, then copy its `ref` unchanged.
When you know the declaration file, pass `--name NAME --file PATH` to `call-sites` or `verdict`. Add `--line LINE` to select the declaration containing that 1-based line, or use `--file PATH --offset N` with a known UTF-16 offset. If several declarations match, the recipe lists each location, signature and ref so you can select the intended row.
A name can match overloads and declarations in other packages. Never take the first row when several rows match.
For a position in a file, use `--file PATH --offset N`. The offset counts UTF-16 code units.
Copy `N` from the `range` of a Kast result. Do not compute it from the file's bytes.

File paths in results are relative to the workspace root, which `live.root` names. Pass them to `--file` and `--in` unchanged.
An absolute path is a file outside the workspace, such as a library.

Follow relations from an exact declaration. Each `--relation` adds one hop, in the order given:

```sh
kast recipe verdict --ref "$ref" --relation callers
kast recipe verdict --ref "$ref" --relation implementations --relation callers
```

Relations are `references`, `callers`, `callees`, `implementations`, `inheritors`, `overrides`, `supers`, and `type-uses`; `supers` climbs from a callable or class to its transitive overridden declarations or base classes and interfaces.

A `callers` row names a calling declaration. Distinguish a lexical call from a `callback-invoker`
or a `callback-in-place` connection. For a workspace rule, cite the pack and rule and review the claim in source.
See [calls inside stored lambdas](public-cli.md#calls-inside-stored-lambdas) for the full query and recovery steps.
When Kast cannot establish who runs a stored lambda, report any proven callers and leave that edge open.
To list source uses, including calls inside stored lambdas, use `call-sites`.

```sh
kast recipe call-sites --ref "$ref" --relation-in core/src/main/kotlin
```

Each file lists the lines of its uses, with the context when it is not ordinary code. Kast supplies the line.
The command omits documentation links and imports, and counts them on its `Left out:` line.
A callable reference such as `::build` or `PartEvent::content` passes the function as a value and does not call it. The command omits these and counts them as callable references.
A label such as `this@build` or `return@build` names the function's scope and does not call it. The command omits these and counts them as labels.
The scope flags are `--relation-in`, `--relation-source-set`, `--relation-production-only`, and `--relation-exclude-generated`.

## Build a working set

Every `verdict` keeps its result. Record each `Result:` reference with the question that it answers.

For `dispatch-sites`, the final site set is a set. Copy only the recipe's site lines and keep each one's repository-relative `file:line`.
Remove exact duplicates. Keep no declaration or implementation rows unless the recipe itself reports them as use sites. Return each unique string once.
A retained result holds every row of the investigation, not only the presented page.
It is immutable. Later stages reuse it without semantic work.

Start a pipeline from a retained result with `--from`, or enumerate a scope with `--all`:

```sh
kast recipe verdict --all --kind function --in services/orders --source-set main --visibility public
```

Pipeline flags apply in the order that you write them:

| Flag | Stage | Keeps |
| --- | --- | --- |
| `--relation R` | one relation hop | the related declarations |
| `--visibility public,internal` | visibility filter | the declarations with these visibilities |
| `--intersect RESULT` | intersection | the declarations also in `RESULT` |
| `--union RESULT` | union | the declarations from either side |
| `--minus RESULT` | difference | the declarations not in `RESULT` |
| `--with RESULT` | semi join | the left rows with a match in `RESULT` |
| `--without RESULT` | anti join | the left rows with no match in `RESULT` |

`--minus` and `--without` need complete coverage of `RESULT`. A qualified right side rejects the stage.
Confirm that each right side is complete before you use it.
A retention can fail with a capacity rejection. Narrow the scope, then run the query again.

Each `--relation` hop searches the whole workspace by default.
Restrict its destinations with `--relation-in DIR` and `--relation-source-set NAME`.
Add `--relation-production-only` or `--relation-exclude-generated` to narrow them further.
These flags apply to every `--relation` hop and to `--terminal trace`.
Kast applies them before enumeration, so a restricted hop also costs less.
Without `--relation-source-set`, destinations include all imported source sets in scope.

Retained results and refs belong to the current Host and its read basis.
They expire after 10 minutes by default.
After a source edit or a Host transition, expect a basis or authority rejection. Select again on the new basis.

## Recipes

Each recipe states its claim. Report the claim only when every result in the recipe is complete.

**Callers of both `A` and `B`:**

```sh
# Save the Result: reference as callersA.
kast recipe verdict --ref "$A" --relation callers
kast recipe verdict --ref "$B" --relation callers --intersect "$callersA"
```

**A module boundary: nothing in `app/` uses `legacy/`:**

Seed every declaration kind in `legacy/`. Do not add `--kind`.
`callers` on a class finds its constructions, so a function-only seed misses `LegacyClient()`.

Read occurrences, not symbols. A symbol row needs a declaration owner, so an import-only use has no symbol row.

```sh
kast recipe verdict --all --in legacy --source-set main --relation references \
  --relation-in app --relation-source-set main --output occurrences
```

Each row names the `legacy/` target, the `app/` file, and the context: `CODE`, `TYPE`, or `IMPORT`.
A complete, empty result proves that no `main` code in `app/` references a declaration from `legacy/`.
That claim covers calls, constructions, imports, property reads, and type uses.
`--all` includes Java classes, methods, and fields. A Java enum, record, or annotation type in `legacy/` leaves its kinds unproven.
Keep `--all`: a fuzzy name selects Kotlin declarations only, so Java source in `legacy/` leaves that seed unproven.
For calls and constructions only, use `--relation callers`. Its symbol rows name the calling declarations.
The seed covers classes, enum entries, functions, properties, and type aliases. Constructors count through their class.
Reflection, dependency injection, and other uses outside static resolution stay outside the claim.

**Public functions that no test calls directly:**

```sh
# Save the Result: reference as tested.
kast recipe verdict --all --kind function --in services/orders --source-set test --relation callees
kast recipe verdict --all --kind function --in services/orders --source-set main --visibility public \
  --without "$tested"
```

This proves direct test calls to functions only. Constructors and properties stay outside the claim.
`--all --kind function` includes Java methods in `services/orders`. A fuzzy name in place of `--all` selects Kotlin
functions only, so Java source there leaves either result unproven.
`callees` cannot read a Java method, so a Java test leaves the first result unproven.
Indirect calls, reflection, and framework entry points also stay outside it.

**Blast radius before an edit, then compiler verification after it:**

```sh
kast recipe verdict --ref "$ref" --terminal trace
```

`TRACE` collects references, implementations or overrides, direct callers, and one more caller layer.

**Review a change: the uses that a diff leaves unedited:**

```sh
kast recipe affected --base main --relation-in services/orders
```

The report maps each changed line to the smallest declaration that holds it, and to each constructor that holds it.
A new constructor property such as `val flagged: Boolean = false` therefore also lists the calls of its constructor,
which a positional Java call breaks. A Java call that the diff already breaks no longer resolves, so the constructor's
uses are not complete: check its Java callers. A Java field line maps to the field, not its class. An inserted blank line maps
to nothing. For each such declaration, it lists the uses outside the diff as `file:line`, each marked production or test, and counts the uses that the diff itself
edits. A callable reference such as `items.any(helper::isEligible)` is a listed use, because a changed signature
breaks it as it breaks a call. Check every listed use against the diff, as the report's last line asks, and report each use that the diff
breaks at that use's own file and line. A review that did this found the omitted call in every measured case.
A review that only read the lists found it in three cases of four.

The report is complete only when every declaration listing and every use list is complete, and no untracked source
exists. Otherwise it names each file whose listing was qualified or rejected. A rejected listing keeps the reason
Kast gave, as in `DECLARATIONS_REJECTED:execution-rejected/discovery-source-set-not-in-model:FILE`, or `unreported`
when Kast gave none. It counts changed lines outside any declaration.
A changed Kotlin script outside every source root, such as `build.gradle.kts`, is listed under
`Kotlin scripts outside every source root`. Kast compiles it apart from the sources, so no source file can use its
declarations, and it leaves the report complete. A script that Kast rejects for any other reason, such as one in a
source root that the scope leaves out, keeps its rejection.
Record the affected files before the edit. An edit can invalidate refs from this result.
After the edit, check each affected file or its smallest shared directory:

```sh
kast diagnostic check --path services/orders/src/main/kotlin --max-diagnostics 50 \
  --jq '{type, coverage: .document.coverage, diagnostics: .document.diagnostics}'
```

Report the diagnostics and their coverage. An incomplete empty diagnostic result does not prove a clean scope.

**Change a signature without rebinding callers**

Before editing, run `call-sites --name NAME --file PATH --line LINE` on the declaration and keep its complete list of sites.
Make the edit. Select the changed declaration again at its current name, file and line, and run `call-sites` on that fresh basis.
With complete results in the same scope, check that every original call still appears, accounting for moved lines.
Inspect any missing call. If it now binds to a local function or another overload, qualify the intended call and check its sites again.
Run `diagnostic check --path PATH` on the affected files.

**Uses through an interface and its implementations:**

A call binds to the declaration its receiver type names. A call through `Store` binds to `Store.save`, and a call on a
`DiskStore` binds to `DiskStore.save`. `callers` of one declaration misses the other. Use `dispatch-sites` on either one:

```sh
kast recipe dispatch-sites --name save --file src/main/kotlin/demo/Store.kt --line 4 \
  --impl-production-only --impl-exclude '*.Fake*'
```

It lists the uses of three kinds of target. The `subject` is the selected declaration.
A `super` is a declaration it overrides or implements. An `override` is a declaration below it that overrides it.
Each site names its `file:line`, the target it binds to with that target's role, and its caller.
Select an implementation, such as `FooServiceImpl.process`, to find the uses through its interface.
A target without a qualified name, such as an override inside an `object :` expression, is a local declaration.
Its label names its kind, its name and its `file:line`, as in `local function save at src/test/kotlin/StoreTest.kt:12`.
A declaration that Kast sends without a signature is refused with `SIGNATURE_UNAVAILABLE`.
The subject must be a function or a property. A class, constructor, enum entry or type alias is refused with
`SUBJECT_NOT_OVERRIDABLE` before any relation read. For a type, select each member whose calls you need.
A use inside a local declaration, such as a `val` in a function body or a member of an `object` expression, names the
nearest declaration with a qualified name and then the local one, as in `from demo.Holder.run (local property held)`.
When Kast cannot prove which declaration owns a use, the site says so and gives the cause, as in
`from an owner Kast could not prove (ENCLOSING_DECLARATION_UNAVAILABLE)`.

- `--impl-in`, `--impl-source-set`, `--impl-production-only`, `--impl-tests-only` and `--impl-exclude-generated` scope
  the overriding declarations. `--impl-include GLOB` and `--impl-exclude GLOB` select them by qualified name. A local
  override has no qualified name, so `--impl-include` leaves it out and `--impl-exclude` keeps it.
  `Excluded overrides:` lists each one left out and why.
- `--site-in`, `--site-source-set`, `--site-production-only`, `--site-tests-only` and `--site-exclude-generated` scope
  the uses. Without site flags, uses come from production and test sources.
- To restrict uses to a package, pass `--site-package PACKAGE`, or `--impl-package PACKAGE` for overrides. Kast reads
  each file's package statement, so the filter covers every source root and includes nested packages. A package usually
  spans `src/main/java`, `src/main/kotlin` and `src/test/java`. `--site-in` takes one directory. Never pass it a
  package name, or the selected declaration's own directory, to stand for a package.
- A directory that meets no source root, or a source-set name the build does not define, is rejected with
  `SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS` or `SCOPE_SOURCE_SET_NOT_IN_MODEL`. Correct the scope and run again.
  Never report such a rejection as an empty answer.
- The answer is complete only when all three parts are complete.

Filters choose which declarations' direct uses to list. A use bound to an interface or abstract declaration can still
run an excluded implementation, such as a fake, at run time. Static resolution cannot narrow it.

**How many times is `A` used, and by how many functions:**

```sh
kast recipe verdict --ref "$A" --relation references --output occurrences
kast recipe verdict --request owners.json
```

Write `owners.json` with the ref of `A`:

```json
{"request":{"type":"RUN","source":{"type":"SYMBOL_REFS","symbolRefs":["REF_OF_A"]},
  "steps":[{"type":"EXPAND_RELATION","relation":"REFERENCES"},{"type":"DISTINCT_SYMBOLS"}],
  "retention":"RETAIN",
  "terminalStep":{"type":"EMIT","output":{"type":"SYMBOLS","fields":["NAME"]}}}}
```

The first verdict's row count counts use sites. The second counts the declarations that own them.
With `--request`, the document owns its retention and budget, so the recipe adds no flag.
A plain `references` query emits one symbol row for each use, so its row count counts uses.

For a verdict on a retained result, start both `cursor` and `evidence_cursor` at zero.
`VERDICT_REQUIRES_START` means an earlier row or piece of evidence was skipped. To read just
the remaining pages, use `kast query --request` with the returned cursors.

A `READ_RESULT` request can choose new fields for retained symbols. For example, you can add locations
after a names-only query. Request occurrences in the initial query if you need use sites.
The recipe keeps the requested presentation and symbol fields on
later pages, including an explicit empty field list. In the raw query response, `question.output`
describes the original query. A changed selection appears in `presentation_output`. On compact
graph pages, read the selection from `relation_graph.detail.request.output` instead.
If another presentation needs paging, `PAGE_OUTPUT_UNSUPPORTED` means to read it directly with
`kast query --request` using the returned cursors and the same output.

**Where does the workspace use a library declaration:**

```sh
kast recipe verdict --library kotlin.collections --name listOfNotNull --fields name,signature,location
kast recipe call-sites --ref "$ref"
```

`--library` takes the exact declaring package. Each overload and each imported library version has its own row.
Select every row that the question covers. One row proves nothing about another overload or version.
Destinations are workspace source. Operators and data class properties of a library stay qualified.
A search that meets a Java library declaration rejects, and so does `callees`.
A package that no dependency declares returns a complete, empty result. Confirm the package first.
A library ref expires when the read basis moves. Select it again.

**Several hops of one relation:** adapt the installed `WALK` example:

```sh
kast describe query --section examples --jq '[.content[].value | select(.request.steps[0].type == "WALK")] | .[0]'
kast recipe verdict --request walk.json
```

**Value flow from one invocation:** let Kast issue the seed. Never compute an offset or a range.

```sh
kast recipe impact --ref "$ref" --seed 1
```

The command takes the producer seed of the first Kotlin call to `$ref` from Kast's `callers` rows, unchanged, and runs `IMPACT`.
Choose another call with `--seed N`. Add `--flow KOTLIN_JAVA_FORWARD_V2` to follow supported Java static methods.
A complete run reports its path count and `Result:`.
A qualified run reports its `Result:` and each frontier where paths stopped, with a count. Report those frontiers as limits of the answer.
A call without a producer seed is refused with `PRODUCER_SEED_UNAVAILABLE`.

## Read source

```sh
kast source read --ref "$ref" --jq '{type, status: .document.status, text: .document.text.text}'
kast source read --ref "$ref" --region class-body
```

Start with the default anchor region. A body region can be absent.

## Host settings and memory

Each workspace runs one Host. It keeps the settings it started with until it stops.
`kast config explain KEY --workspace . --json` describes one setting: its meaning, accepted values, effective value and source, and the commands that change and apply it.
`kast config show --workspace . --json` lists every effective setting.

A `CONFIGURATION_CONFLICT` whose `conflict.type` is `HOST_SETTINGS` means this request asks for other values than the running Host uses.
`conflict.values` lists each public setting with its `prepared` and `requested` value. Run the `kast stop --workspace` command that `recovery` names, then retry once.

`KAST_HOST_MAX_HEAP_MIB` sets the Host heap in whole MiB from 1024 to 32768. When it is not set, the Host inherits its IDE heap, or 1536 MiB.
When the user or a failure reports that the Host ran out of memory, raise the heap and retry:

```sh
kast config explain KAST_HOST_MAX_HEAP_MIB --workspace . --json
kast config set KAST_HOST_MAX_HEAP_MIB 4096 --workspace . --json
kast stop --workspace .
```

Start from the effective value, or 1536 MiB when it is not set, and double it after each failure.
Stop at 32768 MiB or at half of the machine's memory, whichever is lower, and report that limit to the user.
Keep the first value that works. Do not lower it to search for a minimum.

## Failures

A rejected answer exits with a nonzero status. A recipe prints it without its preview rows; its cause and `nextQuery` stay under `.document.rejection.detail`.
A refusal by `kast recipe` or `kast find` prints `Refused:` and its reason instead.
Read `.document.rejection`, `.document.failure`, and `.document.next_action`, then use the [failure guide](public-cli.md#failures).
Never repeat an identical failed call. Change an input or a prerequisite first.
Exit `4` with `GRADLE_DISTRIBUTION_UNAVAILABLE` or `GRADLE_JVM_UNAVAILABLE` names a build setup problem for the user.
Exit `124` or a cancellation leaves native work uncertain. Do not retry automatically.
If Kast cannot answer, use ordinary source reads and state the limitation.

## Pitfalls

- An `--in` path that does not exist is rejected with `discovery-directory-absent`. A path that exists outside every
  imported source root is rejected with `discovery-directory-outside-source-roots`. Correct the path; neither
  rejection proves an absence. A `--relation-in` path that does not exist fails the relation with
  `SCOPE_DIRECTORY_ABSENT`.
- Source in a conventional source directory created after the workspace import, such as a new `src/main/java`, is
  not indexed. A query whose scope holds such source is rejected with `discovery-source-root-not-imported` and
  `next_action` `reimport_workspace`. Import the Gradle project again, then repeat the query. The rejection proves no
  absence.
- A member the compiler generates has no source declaration: `componentN`, `copy`, `equals`, `hashCode` and
  `toString` of a data class, and `values`, `valueOf` and `entries` of an enum class. An exact name with `--in FILE`
  that selects only such a member of a class declared in that file is rejected with
  `discovery-name-compiler-generated` and `next_action` `correct_request`; the recipe reports `COMPILER_GENERATED`.
  The member exists. Select the owning class with `--kind class`, or, for `componentN`, the constructor property it
  returns. Neither answer is proven to list destructuring sites. A name that no class generates still answers empty.
- A Gradle included build, such as `build-logic`, is outside the workspace that Kast imports. `find` lists a name
  declared there as a text match only. Read that source directly and state that Kast did not resolve it.
- `diagnostic check` covers Kotlin files. A Java file, or a directory that holds only Java files, is rejected with
  `scope-empty`. That rejection does not prove that the Java source compiles.
- `--in` takes a directory or one file. It limits discovery, not relation destinations.
- `--kind class` includes interfaces, objects, and enums. Read source before you state the declaration form.
- Each query can issue a new ref for the same declaration. Copy refs unchanged. Compare file and signature instead.
- Java primitives appear as Kotlin types. Java `relay(int)` has the single parameter `kotlin/Int`.
- A cursor on a call selects the enclosing declaration, not the callee.
- Discovery covers all imported source sets in scope by default. Pass each `--source-set` that the task requests.
- A lambda stored in a constructor or a non-inline parameter has a caller row only when Kast proves who runs it.
  A `CALLERS` stage can reject with `CALLBACK_GRAPH_UNPROVEN`. See [stored lambdas](public-cli.md#calls-inside-stored-lambdas).
- To count use sites, use `references`. `callers` omits calls in stored lambdas that Kast cannot attribute, such as most coroutine builder bodies.
- Operators, loops, destructuring, and delegates call functions without call syntax. `callers` and `callees` include them.
  Incoming reads of operator `next`, `hasNext`, `getValue`, `setValue`, or `set` stay qualified. Report "at least these".
- Kotlin property syntax calls Java methods: `bean.label` calls `getLabel()`, and `bean.label = x` calls `setLabel(x)`.
  `callees`, `callers`, and `references` include these uses. A compound assignment such as `bean.total += 1` calls
  both accessors; `plusAssign` calls the getter only. A property name that the compiler cannot resolve leaves the
  getter and setter qualified. Report "at least these".
- `--kind property` selects a Java field, as Kotlin reads it.
  `--kind enum-entry` selects an enum entry or Java enum constant; `--kind class` does not.
  `--all` includes Java classes, methods, and fields.
- `--kind constructor` lists Kotlin and Java constructors, with `--all` only. `--all` without `--kind` leaves them out.
  A fuzzy name selects Kotlin declarations only. When its scope holds Java source, the result is qualified with the
  discovery stop `java-declarations-unread` and proves no absence. Java source outside the scope does not qualify it.
- `--name` alone finds workspace source only. A library name, such as `listOfNotNull`, then returns a complete, empty result.
  That result says nothing about its uses. Add `--library PACKAGE` to select the library declaration.
- Static resolution excludes reflection, dependency injection, and runtime dispatch that the compiler cannot see.

See the guide for [operation choices](public-cli.md#choose-the-operation-first), [request documents](public-cli.md#request-documents), [optional MCP tools](public-cli.md#optional-mcp-tools), and [fresh sessions](public-cli.md#fresh-sessions).
