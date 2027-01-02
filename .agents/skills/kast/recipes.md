# Kast recipes
#surface/recipes #kast

Run commands from any directory of the workspace. Every path starts at the workspace root. Report a claim only when every result in the recipe is complete.
For `$ref`, `$A` or `$B`, use `kast find NAME --fields ref` and select by file and signature.

## Find options
#topic/declarations/find

Use `kast find NAME` for the [default lookup](SKILL.md#find-declarations-and-uses).
Put a Kotlin name that has spaces in single quotes: `kast find 'does a thing'`. You can copy it from source with its
backticks. Keep them when the name ends with a parenthesis, starts with a symbol or has an asterisk, because the text
can otherwise read as a signature or a pattern: ``kast find '`run(Int)`'``.
`find` does not take a name with a double quote or a vertical bar. Use ``kast query --name '`a "quoted" word`'``.

An answer is complete only when the declaration search and every use list are complete.
A name without a declaration is complete and empty only when the declaration search is exhaustive and the word occurs
nowhere in its scope. Then `completeness.state` is `complete` and the command exits 0.
A name with text matches and no declaration is partial with the gap `NOT_EXHAUSTIVE`, and the command exits 10.
A match can be a local, a parameter or a library symbol. `--locals` does not change this: it lists local functions,
properties and objects, not parameters. A `--relation-in` text search narrower than the declaration scope is partial
for the same reason.

While the first compiler query is pending, `kast find NAME --preview` can show up to three word matches per name on stderr.
Use the file and line numbers to start reading. A match can be a comment or string. Silence proves nothing about absence.
Once the compiler completes selection, the preview can show the first confirmed declaration while Kast resolves its uses.
Interactive text output enables previews automatically when stdout and stderr are terminals.
For pipes or `--json`, request it explicitly. Only `--relation-in DIR` narrows the text search.
The final answer on stdout keeps the same scope and completeness checks.

### Example — Read find output

`kast find deleteByPrefix` prints:

```text
deleteByPrefix: complete.
- demo.Store.deleteByPrefix at src/main/kotlin/demo/Store.kt lines 12-30, used 3 times.
  - src/main/kotlin/demo/Cleanup.kt: 1
  - src/test/kotlin/demo/StoreTest.kt: 2
Text matches that no declaration or use accounts for, 1:
  - src/main/kotlin/demo/Admin.kt: 1
```

### Details — Interpret declaration and use counts

- Name several symbols in one call, such as `kast find save load`. The searches run together.
  Answers print in name order, so you can read the first answer while later searches finish.
- The span after `at` is the declaration's file and lines. Read only those lines when that is all you need.
- Each file below a declaration counts its compiler-resolved uses there.
  The count leaves out imports, documentation links, callable references such as `::deleteByPrefix`, and labels such as `this@save`.
  A declaration with callable references says how many it has. `kast uses --ref REF` lists them by file and line.
- A use of a class includes each place where its name stands for its companion: `Verdict.error(x)`, and
  `Gateway(x)` through the companion's `invoke`. An import alias of the class counts in the same way.
  `error(x)` without the class name is a use of `error` only.

### Details — Account for text matches

- The text matches count, per file, the lines with a word match that no declaration or resolved use accounts for,
  such as comments, strings, and reflection. Each match needs its own resolved use: a line with one resolved use and
  one other match is listed.
  A declaration accounts for its name token even after a comment or annotation. A listed Java class also
  accounts for its constructors' names. If constructor selection is incomplete, keep the remaining text leads.
  When no declaration matches, the text is the answer, so the lines are listed.
- A rejected or incomplete search says `not complete` and names its reason, on the answer or on one declaration.

A comment and a resolved call can put the same file in both lists. A display limit can hide
the call. To check one consumer, show every matching line there and read the two lists separately.

```sh
kast find deleteByPrefix --in src/main/kotlin/demo/Store.kt --relation-in src/main/kotlin/demo/Cleanup.kt --fields lines --max-uses all
```

Only cite a line as a resolved use if it appears under the intended declaration.

### Details — Choose fields and output limits

- Each list shows its first 10 files or lines and says how many more it leaves out. The totals count every entry.
  Pass `--max-uses N` or `--max-uses all` for more.
- `--fields` adds data only when you ask for it. Pass a comma-separated list:
  - `lines`: each use and text match as `line: text`, grouped by file.
    A file under a Gradle test source set, such as `src/test/` or `src/integrationTest/`, keeps its count.
  - `tests`: the lines of test files too
  - `ref`: each declaration's exact ref, for `kast uses` and `kast recipe collect`
  - `completeness`: the full completeness summary of each use list, with its counts and proof model
  - `counts`: the documentation links, imports, callable references, and labels left out of the counts
- `--json` prints one JSON line per name for a script: `completeness`, `declarations` with `at`, `completeness`,
  `uses` and `uses_total`, then `text_only` and `text_only_total`. Each `completeness` is `{state, gaps}`;
  `--fields completeness` gives each declaration its full summary instead. A partial answer exits 10.

### Details — Scope declarations and uses

- `find` gives the same answer from each directory of the workspace.
  Each path of an agent command, such as `--in`, `--file` or `--relation-in`, starts at the workspace root, not at the current directory.
  An absent path is refused with `SCOPE_PATH_ABSENT`. An absolute path, or one with `..`, is refused with `SCOPE_PATH_NOT_RELATIVE`.
  An `--in` path outside each imported source root is refused with `SCOPE_PATH_OUTSIDE_SOURCE_ROOTS`.
  Each of these is an input error with exit status 2. Correct the path; it does not prove an absence.
- `--in DIR` and `--kind KIND` select among same-named declarations.
- Declarations inside function bodies are not searched unless you add `--locals`, which reads source and is slower.
  The answer says `Locals not searched.` when they were left out.
  More than 10 is refused with the total and the first 20 candidates by file. Select one, or raise `--max-declarations N`.
- `--relation-in DIR`, `--relation-source-set NAME`, `--relation-sources=production|test|all`, and
  `--relation-generated=exclude|include` scope the uses. `--relation-in DIR` also scopes the text search.

### Example — Check a helper through its public caller

Tests can exercise a helper without naming it. If the helper's uses lead to `Store.deleteByPrefix`,
look for calls to that method in `StoreTest`. Both scopes accept a file path.

```sh
kast find deleteByPrefix --in src/main/kotlin/demo/Store.kt --relation-in src/test/kotlin/demo/StoreTest.kt --fields lines,tests --max-uses 3
```

Read the assertions around the returned lines. Remove both path filters to look for callers elsewhere.
Report the scope and how much you inspected. For example, “Kast found 11 uses in `StoreTest.kt`.
I reviewed 3 of 11 uses.” Even a complete search can display a sample. Follow up on omitted uses
with `--max-uses all` before claiming coverage of this file.

Check ordinary behavior as well as the reported edge case. Run the existing tests and the new cases
on the final patch. Report their results separately. If you checked compilation alone, say that tests
did not run. If you edited the code again, say which checks you repeated.

## Choose the evidence for a claim
#topic/evidence

Choose the strongest capability that answers the task:

1. **Prove absence.** A complete, empty result proves that no match exists in the stated scope.
   Text search can show presence. It cannot prove absence.
2. **Combine exact sets.** Keep results with `--retain` and combine them by compiler identity.
   Use intersection, union, difference, semi joins, and anti joins. Overloads and same-named declarations stay distinct.
3. **Map an edit, then verify it.** `TRACE` lists the affected declarations and files before the edit.
   After the edit, `diagnostic check` compiles exactly those files without a Gradle build.
4. **Follow values.** `IMPACT` follows a produced value forward and records each boundary that it cannot resolve.
5. **Separate stored lambdas.** Each `callers` row tells why it is a caller: the call text, a lambda that runs in place, the member that runs a stored lambda, or a `by lazy` property.

## Decide when to query Kast
#topic/query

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
#topic/query/completeness

`kast recipe` runs Kast, reads every result page, and prints one answer as text. `--json` prints the JSON document.
It runs the `kast-recipe` script in this skill's directory, so `scripts/kast-recipe` takes the same arguments.

Pass ordinary `kast query` flags. The command adds `--retain`, `--jq`, and a large return budget, so do not pass them.
Read the completeness, its basis and the rows together.

A Kast rejection prints its document as an outline, with Kast's status. A refusal by the recipe prints `Refused:` and its reason.
Never repeat a query to recover output.

### Example — Query a class by name

```sh
kast recipe collect --name OrderService --in services/orders --source-set main --kind class \
  --fields name,signature,location
```

### Details — Read collected rows and caller evidence

- The `Completeness:` line says `complete` with the row count, or names what keeps the result from being complete:
  its status, a search that is not exhaustive, failures, omissions, and incomplete evidence.
  It also counts the stored-lambda calls that have no caller row.
- The proof model and each selected declared effect set show the basis of a caller answer. A selected set can have no applied rules.
  With `--json`, inspect `completeness.proof_model.id` and `completeness.proof_model.declared_effect_sets[].rules[]`.
- The `Weakest callback evidence:` line, `completeness.proof_model.weakest_callback_evidence` in JSON, names the weakest
  [class of evidence](public-cli.md#details--weigh-callback-evidence) in the answer. An `ASSERTED_CONTRACT` is a claim
  that Kotlin does not verify. The line is absent when the answer used no callback.

### Details — Follow results and caller connections

- The `Result:` line names the retained result. Pass it to `--from` or to a set stage.
- Each caller row gives its connections. With `--json`, inspect `items[].connections[].attribution` for symbols
  or `items[].relation.attribution` for occurrences. Check each connection for callers with several sites.

### Details — Check completeness before claiming absence

A result is **complete** only when its completeness line says `complete`. With `--json`, that means `completeness.state` is
`complete` and `completeness.gaps` is empty. Each gap names what is missing: `NOT_EXHAUSTIVE`, `FAILURES`, `OMISSIONS`,
`EVIDENCE_INCOMPLETE` or `PARTIAL_REPLY`, in this order.
Check text-only matches and unresolved dependencies before inferring absence from the imported model.
Match the strength of each claim to the completeness:

| Completeness | Claim |
| --- | --- |
| Complete with rows | "Exactly these, in this scope." |
| Complete and empty | "None found in this scope and imported model." |
| Partial or rejected | "At least these." Report the omissions and failures. Never claim absence. |

## Select exactly
#topic/declarations/select

Put each known constraint on the first call. Select one row by its file and signature, then copy its `ref` unchanged.

A name can match overloads and declarations in other packages. Never take the first row when several rows match.

### Example — Distinguish function overloads

When you know the parameter types, get the signatures and refs together.

```sh
kast query --name publish --kind function --fields name,signature,location --json
```

Match `location.file`, `signature.qualified_identity`, the receiver and `signature.value_parameters` on the same
`.document.items[]` row. For example, `[]` denotes no value parameters and `["kotlin/Int"]` denotes one `Int`.
Copy that row's `ref`. If several rows still match, inspect their source before proceeding.

### Example — Select overloads by their parameter list

When you know the parameter types, let the query compare them. A relation then starts only from the overloads with that list.

```sh
kast query --name publish --kind function --parameters '(kotlin.String, kotlin.Int?)' --relation callers --json
```

Use qualified names, `?` for a nullable type, and `()` for no parameters.
Declare type parameters first, as in `<T : kotlin.Number>(T)`. Each other name is a class. Java `Integer` is `kotlin.Int!`.
`--fields name,facts` returns the same text in `.document.items[].facts.types.parameters`.
Overloads can share a list and differ in `types.receiver`, `types.context` or `types.return`. Query the rows without
the relation first. If several rows remain, copy the `ref` of the one you want.

### Example — Select an exact class

```sh
kast recipe collect --name OrderService --in services/orders --source-set main --kind class \
  --fields name,signature,location
```

### Example — Name a declaration in a committed file

A `ref` expires. A key does not. Copy the `value` of the right row once, then use it in a script or a request document.

```sh
kast query --name publish --kind function --fields key --json --jq '[.document.items[].key]'
kast query --key 'v1:function:demo.publish:(kotlin.Int)' --relation callers --json
```

A renamed declaration, a renamed package or a new parameter type gives another key. Kast then rejects the old one with
`DECLARATION_KEY_REJECTED` and lists the declarations with the same name. Read `candidates`; do not guess a key.
Local and library declarations have no key.

### Details — Select by file or position

For `kast query`, narrow a name search with `--name NAME --in PATH`. Use the file or directory path.
`kast callers`, `callees`, `implementations`, `uses`, `walk` and `impact` select one declaration in the same way:
with `--ref REF`, `--name NAME --file PATH`, or `--file PATH --offset N`. The `collect` recipe also takes a name with a file.
With a name, add `--line LINE` to select the declaration containing that 1-based line.
If several declarations match, the recipe lists each location, signature and ref so you can select the intended row.

For a position in a file, use `--file PATH --offset N`. The offset counts UTF-16 code units.
Copy `N` from the `range` of a Kast result. Do not compute it from the file's bytes.

File paths in results are relative to the workspace root, which `live.root` names. Pass them to `--file` and `--in` unchanged.
An absolute path is a file outside the workspace, such as a library.

## Follow declaration relations
#topic/relations

For one hop, use the verb: `kast callers`, `callees`, `implementations` (`--supers` for `supers`) or `uses`.
`callers` keeps proven callers apart from source uses that have no proven caller when Kast cannot prove it complete.
It lists each callable reference that has no caller row under `Callable references with no caller row`, by file and
line with its reason. With `--json`, read `callable_reference_sites`.

Follow relations from an exact declaration. Each `--relation` adds one hop, in the order given.

Relations are `references`, `callers`, `callees`, `implementations`, `inheritors`, `overrides`, `supers`, and `type-uses`; `implementations` goes down through every level and includes abstract classes, sub-interfaces and abstract members; `supers` climbs from a callable or class to its transitive overridden declarations or base classes and interfaces.

A `callers` row names a calling declaration. Distinguish a `LEXICAL` call from a `CALLBACK_INVOKER`
or a `CALLBACK_IN_PLACE` connection. For a workspace rule, cite the set and rule and review the claim in source.
See [calls inside stored lambdas](public-cli.md#calls-inside-stored-lambdas) for the full query and recovery steps.
When Kast cannot establish who runs a stored lambda, report any proven callers and leave that edge open.
To list source uses, including calls inside stored lambdas, use `kast uses`.

### Example — Check a signature change

```sh
kast uses --ref "$ref"
```

The answer lists the uses, then the callable references such as `forEach(::upstreamLimit)` apart. A changed parameter
list breaks both. Follow import aliases and inspect the receiving function type for each `::function`.
For each use's owner as well, run `kast recipe collect --ref "$ref" --relation references --output occurrences`.
For a parameter reorder, check positional arguments and callback adapters even if diagnostics are clean.
Named arguments can already preserve the intended mapping. Test with distinct values for same-typed inputs.

For an interface member, [check dispatch sites](#find-uses-through-an-interface-and-its-implementations)
to include calls bound to the interface or an override. Chaining `--relation implementations --relation callers`
can miss calls bound to the interface itself.

### Example — Compare callers across implementations

```sh
kast recipe collect --ref "$ref" --relation callers
kast recipe collect --ref "$ref" --relation implementations --relation callers
```

## List call sites
#topic/relations/sites

Use `kast uses --ref "$ref"` for source uses.
`kast uses --dispatch` runs [dispatch sites](#find-uses-through-an-interface-and-its-implementations).

Each file lists the lines of its uses, with the context when it is not ordinary code. Kast supplies the line.
The command omits documentation links and imports, and counts them on its `Left out:` line.
A callable reference such as `::build` or `PartEvent::content` passes the function as a value and does not call it.
The first line counts listed callable references separately, even when there are zero other sites.
Their files and lines appear under `Callable references`. For an editor that takes one location at a time,
read the `file` and `line` of each entry in both `uses` and `callable_reference_sites` from `--json`.
A label such as `this@build` or `return@build` names the function's scope and does not call it. The command omits these and counts them as labels.
When renaming a function, inspect those labels in source and update any that rely on its old name. Compile the change and run the relevant tests.
The scope flags are `--relation-in`, `--relation-source-set`, `--relation-sources=production|test|all`, and
`--relation-generated=exclude|include`.

### Example — Scope call sites by directory

```sh
kast uses --ref "$ref" --relation-in core/src/main/kotlin
```

## Build a working set
#topic/retained/sets

Record the `Result:` reference of each collected result with its question.

Retained results hold every row and are immutable. Later stages reuse them without semantic work.

Start with `--from RESULT` or enumerate with `--all`.

Retained results and refs belong to the current Host and its read basis.
They expire after 10 minutes by default.
After a source edit or a Host transition, expect a basis or authority rejection. Select again on the new basis.

### Example — List public functions in a source set

```sh
kast recipe collect --all --kind function --in services/orders --source-set main --visibility public
```

### Details — Combine retained sets

Pipeline flags apply in the order that you write them:

| Flag | Stage | Keeps |
| --- | --- | --- |
| `--relation R` | one relation hop | the related declarations |
| `--visibility public,internal` | visibility filter | the declarations with these visibilities |
| `--modifier suspend,inline` | modifier filter | the declarations with one of these modifiers |
| `--modality open` | modality filter | the declarations with this modality after compiler plugins |
| `--annotation CLASS` | annotation filter | the declarations with this annotation |
| `--receiver-type CLASS`, `--parameter-type CLASS`, `--return-type CLASS` | type filter | the declarations with this class at that position |
| `--parameters '(TYPE, ...)'` | overload filter | the functions with exactly this parameter list |
| `--none PART` | absence filter | the declarations without any `annotation`, `modifier`, `receiver` or `context-parameter` |
| `--not-called-in DIR` | call filter | the functions that no source below `DIR` calls |
| `--intersect RESULT` | intersection | the declarations also in `RESULT` |
| `--union RESULT` | union | the declarations from either side |
| `--minus RESULT` | difference | the declarations not in `RESULT` |
| `--with RESULT` | semi join | the left rows with a match in `RESULT` |
| `--without RESULT` | anti join | the left rows with no match in `RESULT` |

`--minus` and `--without` need complete coverage of `RESULT`. A partial right side rejects the stage.
Confirm that each right side is complete before you use it.
A retention can fail with a capacity rejection. Narrow the scope, then run the query again.

### Details — Scope each relation hop

Each `--relation` hop searches the whole workspace by default.
Restrict its destinations with `--relation-in DIR` and `--relation-source-set NAME`.
Add `--relation-sources=production|test|all` or `--relation-generated=exclude|include` to narrow them further.
These flags apply to every `--relation` hop and to `--then=trace`.
Kast applies them before enumeration, so a restricted hop also costs less.
Without `--relation-source-set`, destinations include all imported source sets in scope.

## Recipes
#topic/query

Choose a recipe by the claim you need. Check the [completeness](#details--check-completeness-before-claiming-absence) before reporting it.

## Find shared callers of A and B
#topic/relations/callers

Keep the first callers result as `$callersA`. Query callers of B with `--intersect "$callersA"` to keep only the shared declarations.

### Example — Intersect two caller sets

```sh
# Save the Result: reference as callersA.
kast recipe collect --ref "$A" --relation callers
kast recipe collect --ref "$B" --relation callers --intersect "$callersA"
```

## Find declarations by annotation, modifier or type
#topic/declarations/filter

Write each class with its qualified name. The compiler evaluates each filter.
A list keeps a declaration with any of its values. Repeat a flag to require each of several values.
Lambdas and anonymous functions (`fun(id: String): Order { ... }`) are expressions, so no list contains them.

`--none modifier` means none of the modifiers that `--modifier` accepts, not another keyword such as `lateinit`, `tailrec`, `inner`, `enum`, `static` or a visibility.
`--parameters '()'` selects a function without parameters, and `<>(...)` one without type parameters.

`--modality` is the result after compiler plugins such as all-open. `--modifier open` is the keyword in the source.
`FACTS_INCOMPLETE` means that a filter had no proof for some declarations. Read their reasons in `failures`.
A directory with some of these is partial. Do not search it again by text. Repeat the query with `kast query`,
`--accepted-completeness=partial` and `--json`: `failures` names each undecided declaration.
An entry has a `location` with file and offset, or a `ref`. For a `ref`, run `kast source read --ref "$ref"`: it gives the file and the text.
`TYPE_UNRESOLVED` means that the source uses a name that the compiler cannot find. `kast check FILE` names it. When the build generates
that class, run the Gradle task that generates it and repeat the query. If the query is then rejected with
`DISCOVERY_SOURCE_ROOT_NOT_IMPORTED`, run its `recovery_command` first.
When `discovery_observations` shows the progress `EXHAUSTED`, each other declaration was decided. Read only the named ones in source, and
say that you decided those. `kast recipe collect` gives their number only.
`PREDICATE_CLASS_ABSENT` and `PREDICATE_CLASS_NOT_CANONICAL` reject a name. Correct it; the rejection does not prove an absence.
The second one names an alias: use the class, such as `kotlin.jvm.Throws` for `kotlin.Throws`.

### Example — List suspend functions that return a class

```sh
kast recipe collect --all --kind function --in services/orders --modifier suspend --return-type demo.Order
```

## Prove no app code uses legacy declarations
#topic/boundaries

Seed every declaration kind in `legacy/`. Do not add `--kind`.
`callers` on a class finds its constructions, so a function-only seed misses `LegacyClient()`.

Read occurrences, not symbols. A symbol row needs a declaration owner, so an import-only use has no symbol row.

Each row names the `legacy/` target, the `app/` file, and the context: `CODE`, `TYPE`, or `IMPORT`.
A complete, empty result proves that no `main` code in `app/` references a declaration from `legacy/`.
That claim covers calls, constructions, imports, property reads, and type uses.
`--all` includes Java classes, enums, records, methods, and fields. A Java annotation type or anonymous class in `legacy/` leaves its kinds unproven.
Keep `--all`: a fuzzy name selects Kotlin declarations only, so Java source in `legacy/` leaves that seed unproven.
For calls and constructions only, use `--relation callers`. Its symbol rows name the calling declarations.
The seed covers classes, enum entries, functions, properties, and type aliases. Constructors count through their class.
Reflection, dependency injection, and other uses outside static resolution stay outside the claim.

### Example — Check a module boundary

```sh
kast recipe collect --all --in legacy --source-set main --relation references \
  --relation-in app --relation-source-set main --output occurrences
```

## Find public functions without direct test calls
#topic/tests

Use `--not-called-in DIR` with the directory of the tests. It keeps the functions that no source below `DIR` calls.
Kast reads the references of each function, so a call in a lambda, a property initializer or a Java test counts too.
A callable reference such as `::name` is no call. A function that only a callable reference names stays in the list.

`toString()`, `hashCode()` and `equals(Any?)` can have calls that no reference shows, such as a string template.
When no reference shows a call of one, the query rejects with `COMPLETION_UNPROVEN`, and `predicate_reasons` names the
gap, such as `CALLS_OF_TO_STRING_UNPROVEN`. The installed example leaves these three names out.
Set the directory in both of its scopes. To include private functions, change its `VISIBILITY` values.

For each other gap, run `kast query` with `--accepted-completeness=partial --json`. `failures` and `omissions` name each
function that Kast did not decide. Look at each one with `kast uses --ref "$ref" --relation-in DIR`, or report the
answer as partial.
The visibility filter cannot read a Java declaration, so a Java method in `main` rejects the query with
`COMPLETION_UNPROVEN` and `VISIBILITY_INCOMPLETE`. To keep the proven Kotlin rows, set `"accepted_completeness": "PARTIAL"` in `request`, and report them as a partial answer.

This proves direct calls of functions only. Constructors, properties, indirect calls, reflection, and framework entry
points stay outside the claim.

### Example — Find the functions that no test calls

```sh
kast recipe collect --all --kind function --in services/orders --source-set main --visibility public \
  --not-called-in services/orders/src/test

# Without toString, equals and hashCode. Save the printed document as untested.json.
kast describe query --section examples \
  --jq '.content[] | select(.summary | contains("no test calls directly")) | .value'
kast recipe collect --request untested.json
```

## Trace affected files before editing
#topic/impact/trace

Select the declaration and pass `--then=trace` to `kast recipe collect`.

`TRACE` collects references, implementations or overrides, direct callers, and one more caller layer.

### Example — Trace a declaration

```sh
kast recipe collect --ref "$ref" --then=trace
```

## Review uses outside a diff
#topic/review

Run `kast affected --base REVISION`. Check every unedited use against the diff and report breaks at the use site.

Add `--accepted-completeness=partial` to keep the confirmed uses of a use list that Kast cannot prove complete. That
list has the completeness state `partial`, and the answer exits 10. The declaration listings, supers lists and
removed declarations stay complete-only, because each of them must prove that a declaration or a use is absent.

Require complete declarations, complete use lists, no untracked source and no submodule that Git cannot compare. The report names files with partial or rejected listings. A rejected listing keeps the reason
Kast gave, as in `DECLARATIONS_REJECTED:EXECUTION_REJECTED/DISCOVERY_SOURCE_SET_NOT_IN_MODEL:FILE`, or `unreported`
when Kast gave none. A partial listing keeps its proven declarations. It counts changed lines outside any declaration
and names their ranges. The text starts with a summary of the rows that need action, and each list that is not
proven names its cause.

### Example — Find changed functions without a direct test call

```sh
# Save the Result: reference of the report as changed.
kast affected --base main
kast recipe collect --all --kind function --in services/orders --source-set main \
  --intersect "$changed" --not-called-in services/orders/src/test
```

### Details — Query the changed declarations as one set

The report keeps the changed declarations as one result and prints its `Result:` reference. With `--json`, each
changed declaration also has its own `ref`. The result leaves out overridden members, which the diff does not change,
and removed declarations, which no query can select. When the listing of a changed file is not complete or a source
file is untracked, the report keeps no result and says why. Commit or `git add` the new files, then run it again.
The report maps the changes of each checked-out submodule too, from the commit that the base holds for it.
`CHANGED_SUBMODULES` names a submodule that Git cannot compare: it is new or gone since the base, it is not checked
out, or its clone lacks the base commit. Run `git submodule update --init --recursive`, or read its own diff.

### Details — Check removed declarations

A diff that removes or renames a declaration lists it under `Declarations this diff removes`. Each use listed there
no longer compiles. `Other uses may be left` names why more uses can remain, such as `REMOVED_STILL_DECLARED:NAME`
when another declaration of the name can take the call, or `REMOVED_TYPE_ALIASED:NAME:FILE` when a type alias carries
the name into files that need not spell it. A deleted file always gives `REMOVED_CENSUS_UNVERIFIED:FILE`,
because the compiler cannot list the declarations of a file that is gone. `REMOVED_CENSUS_UNREAD:FILE:LINE` names
base syntax that the text census does not read, so a removal of that file can be missing. `--relation-in` limits the check of each
removal to its directory. A source set or source policy flag gives `REMOVED_DOMAIN_UNAPPLIED:NAME`, because the check
cannot hold a file to it. `REMOVED_SUBMODULES_UNSEARCHED:NAME` says that the scope holds a Git submodule that the
check cannot search, such as one that is not checked out. Run `git submodule update --init --recursive`, then run it again.

### Details — Classify scripts outside source roots

A changed Kotlin script outside every source root, such as `build.gradle.kts`, is listed under
`Kotlin scripts outside every source root`. Kast compiles it apart from the sources, so no source file can use its
declarations, and it leaves the report complete. A script that Kast rejects for any other reason, such as one in a
source root that the scope leaves out, keeps its rejection.

### Example — Limit a diff to one service

```sh
kast affected --base main --relation-in services/orders
```

### Details — Map changed lines to declarations

The report maps each changed line to the smallest declaration that holds it, and to each constructor that holds it.
A new constructor property such as `val flagged: Boolean = false` therefore also lists the calls of its constructor,
which a positional Java call breaks. A Java call that the diff already breaks no longer resolves, so the constructor's
uses are not complete: check its Java callers. A Java field line maps to the field, not its class. An inserted blank line maps
to nothing.

### Details — Review unedited references

For each affected declaration, the report lists the uses outside the diff as `file:line`, each marked production or test, and counts the uses that the diff itself
edits, production and test apart. A callable reference such as `items.any(helper::isEligible)` is a listed use, because a changed signature
breaks it as it breaks a call. A changed override also lists the uses of each member it overrides, such as calls through
an interface, because a call bound to that member can run the change. Check every listed use against the diff, as the report's last line asks, and report each use that the diff
breaks at that use's own file and line. A review that did this found the omitted call in every measured case.
A review that only read the lists found it in three cases of four.

## Check diagnostics after editing
#topic/diagnostics

Record the affected files before the edit. An edit can invalidate refs from this result.
After the edit, run `kast diagnostic check --path PATH` for each affected file or its smallest shared directory.

Report the diagnostics and their coverage. An incomplete empty diagnostic result does not prove a clean scope.

### Example — Check the affected Kotlin directory

```sh
kast diagnostic check --path services/orders/src/main/kotlin --max-diagnostics 50 \
  --jq '{type, coverage: .document.coverage, diagnostics: .document.diagnostics}'
```

## Change a signature without rebinding callers
#topic/review/signature

Before editing, run `kast uses --name NAME --file PATH --line LINE` on the declaration and keep its complete list of uses.
Make the edit. Select the changed declaration again at its current name, file and line, and run `kast uses` on that fresh basis.
With complete results in the same scope, check that every original call still appears, accounting for moved lines.
Inspect any missing call. If it now binds to a local function or another overload, qualify the intended call and check its sites again.
Run `diagnostic check --path PATH` on the affected files.

## Find uses through an interface and its implementations
#topic/relations/dispatch

Use `kast uses --dispatch` on a function or property to cover the selected member, its supers and overrides.
Scope overrides with `--impl-package PACKAGE` and uses with `--site-package PACKAGE`. Both include nested packages.
All three parts must be complete. Static filters cannot rule out a different implementation at runtime.

### Example — Exclude fake overrides
#topic/relations/dispatch/overrides

A call binds to the declaration its receiver type names. A call through `Store` binds to `Store.save`, and a call on a
`DiskStore` binds to `DiskStore.save`. `callers` of one declaration misses the other. Use `kast uses --dispatch` on either one:

```sh
kast uses --dispatch --name save --file src/main/kotlin/demo/Store.kt --line 4 \
  --impl-sources=production --impl-exclude '*.Fake*'
```

### Details — Collect unique dispatch sites

For `kast uses --dispatch`, the final use set is a set. Copy only the recipe's site lines and keep each one's repository-relative `file:line`.
Remove exact duplicates. Keep no declaration or implementation rows unless the recipe itself reports them as use sites. Return each unique string once.

### Details — Identify dispatch targets

`kast uses --dispatch` lists the uses of three kinds of target. The `subject` is the selected declaration.
A `super` is a declaration it overrides or implements. An `override` is a declaration below it that overrides it.
Each site names its `file:line`, the target it binds to with that target's role, and its caller.
Select an implementation, such as `FooServiceImpl.process`, to find the uses through its interface.

### Details — Identify local declarations and unsupported subjects

A target without a qualified name, such as an override inside an `object :` expression, is a local declaration.
Its label names its kind, its name and its `file:line`, as in `local function save at src/test/kotlin/StoreTest.kt:12`.
A declaration that Kast sends without a signature is refused with `SIGNATURE_UNAVAILABLE`.
The subject must be a function or a property. A class, constructor, enum entry or type alias is refused with
`SUBJECT_NOT_OVERRIDABLE` and its `kind` before any relation read. For a type, select each member whose calls you need.
A use inside a local declaration, such as a `val` in a function body or a member of an `object` expression, names the
nearest declaration with a qualified name and then the local one, as in `from demo.Holder.run (local property held)`.
When Kast cannot prove which declaration owns a use, the site says so and gives the cause, as in
`from an owner Kast could not prove (ENCLOSING_DECLARATION_UNAVAILABLE)`.

### Details — Filter overrides and use sites

- `--impl-in`, `--impl-source-set`, `--impl-sources=production|test|all` and `--impl-generated=exclude|include` scope
  the overriding declarations. `--impl-include GLOB` and `--impl-exclude GLOB` select them by qualified name. A local
  override has no qualified name, so `--impl-include` leaves it out and `--impl-exclude` keeps it.
  `Excluded overrides:` lists each one left out and why.
- `--site-in`, `--site-source-set`, `--site-sources=production|test|all` and `--site-generated=exclude|include` scope
  the uses. Without site flags, uses come from production and test sources.

### Details — Distinguish packages from directories
#topic/relations/dispatch/packages

- To restrict uses to a package, pass `--site-package PACKAGE`, or `--impl-package PACKAGE` for overrides. Kast reads
  each file's package statement, so the filter covers every source root and includes nested packages. A package usually
  spans `src/main/java`, `src/main/kotlin` and `src/test/java`. `--site-in` takes one directory. Never pass it a
  package name, or the selected declaration's own directory, to stand for a package.
- A directory that meets no source root, or a source-set name the build does not define, is rejected with
  `SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS` or `SCOPE_SOURCE_SET_NOT_IN_MODEL`. Correct the scope and run again.
  Never report such a rejection as an empty answer.

Filters choose which declarations' direct uses to list. A use bound to an interface or abstract declaration can still
run an excluded implementation, such as a fake, at run time. Static resolution cannot narrow it.

## Count use sites and owning declarations
#topic/relations/counts

Count occurrences for use sites. Expand references and apply `DISTINCT_SYMBOLS` for distinct owners.

A plain `references` query emits one symbol row for each use, so its row count counts uses.

### Example — Compare site and owner counts

```sh
kast recipe collect --ref "$A" --relation references --output occurrences
kast recipe collect --request owners.json
```

Write `owners.json` with the ref of `A`:

```json
{"request":{"type":"RUN","source":{"type":"SYMBOL_REFS","symbol_refs":["REF_OF_A"]},
  "steps":[{"type":"EXPAND_RELATION","relation":"REFERENCES"},{"type":"DISTINCT_SYMBOLS"}],
  "retention":"RETAIN",
  "terminal_step":{"type":"EMIT","output":{"type":"SYMBOLS","fields":["NAME"]}}}}
```

The first result's row count counts use sites. The second counts the declarations that own them.
With `--request`, the document owns its retention and budget, so the recipe adds no flag.

## Resume a retained result
#topic/retained/cursors

To collect a retained result, start both `cursor` and `evidence_cursor` at zero. `COLLECT_REQUIRES_START` means an earlier row or piece of evidence was skipped.
To read just the remaining pages, use `kast query --request` with the returned cursors.

### Details — Choose fields on retained pages
#topic/retained/pages

A `READ_RESULT` request can choose new fields for retained symbols. For example, you can add locations
after a names-only query. Request occurrences in the initial query if you need use sites.
The recipe keeps the requested presentation and symbol fields on
later pages, including an explicit empty field list. In the raw query response, `question.output`
describes the original query. A changed selection appears in `presentation_output`. On compact
graph pages, read the selection from `relation_graph.detail.request.output` instead.
If another presentation needs paging, `PAGE_OUTPUT_UNSUPPORTED` means to read it directly with
`kast query --request` using the returned cursors and the same output.

## Find uses of a library declaration
#topic/declarations/library

`--library` takes the exact declaring package. Omit `--kind` when using `--library`.
Each overload and each imported library version has its own row.
Select every row that the question covers. One row proves nothing about another overload or version.
Destinations are workspace source. Operators and data class properties of a library stay partial.
A Java method is an operator only if it can take the arguments that the syntax passes. `Supplier.get()` takes no index,
so its list can be complete. `File.compareTo(File)` stays partial, because `a < b` calls it.
Java library methods work too, each overload apart. A search that meets a method that Kotlin knows under another name,
such as `ArrayList.size()`, is partial. The key of one overload, such as
`v1:library:java_method:java.util.ArrayList.remove:(java.lang.Object)`, avoids it: `kast query --key KEY --relation references`.
`callees` rejects each library declaration.
A package that no dependency declares returns a complete, empty result. Confirm the package first.
A library ref expires when the read basis moves. Select it again.

### Example — Select a library overload

```sh
kast recipe collect --library kotlin.collections --name listOfNotNull --fields name,signature,location
kast uses --ref "$ref"
```

## Walk several hops of one relation
#topic/relations/walk

`kast walk` runs one `WALK` and reads every record and evidence page. Name the relation and the depth:
`--relation` is `callers`, `callees`, `references`, `overrides` or `supers`, and `--depth N` takes N from 1 to 1000.
Select the declaration as `kast callers` does. The relation scope flags
restrict the declarations that each hop reaches. Without them, each hop searches the workspace, as `kast callers` does.

Each record line names its depth, its `file:line`, the declaration, and the edge that reached it, such as
`calls demo.target at src/Steps.kt:12`. Lines are in depth order. `--depth N` bounds the answer: a complete
answer covers every declaration within N hops and reads none beyond them. `Walk coverage` names the last
coverage that Kast recorded for the walk and the deepest hop it reached.

Kast rejects a walk that it cannot prove complete, such as one that ends on a relation limitation, and keeps its
records. `kast walk` then reads those records, names Kast's cause, lists each relation limitation as an `Omission`,
and exits 10. Report the records as an incomplete answer. Any other rejection passes through unchanged.
Each `Omission` lists the file and UTF-16 range of each location that the provider kept for it.
`--json` prints the walk document: `walk`, `completeness`, `unproven`, `records`, `evidence` and `result`.

### Example — Walk callers two hops

```sh
kast walk --ref "$ref" --relation callers --depth 2 --relation-sources=production
```

```text
Walk callers of demo.target through depth 2: complete; 2 records.
--depth 2 bounds this answer: it covers declarations within 2 hops and reads none beyond them.
Proof model: COMPILER_RESOLVED_STATIC_V1
Walk coverage of demo.target: complete, deepest hop 2.
- depth 1, src/Steps.kt:1, demo.Steps.run(): calls demo.target at src/Steps.kt:2, lexical (compiler evidence), ref exact:v5:run
- depth 2, src/Steps.kt:19, demo.outer(): calls demo.Steps.run at src/Steps.kt:21, lexical (compiler evidence), ref exact:v5:outer
Result: result:v1:7a1c0e52-3b9d-4f6a-8c2e-5d4b3a2f1e0d
```

### Details — Walk callers through interfaces

A `callers` walk follows only calls that bind to each node.
A call through an interface binds to the interface member, so a walk from an implementation stops there and can still be complete.
Add `--through-supers` to also read the supers of each node.
Each supers step is its own `supers` record, printed as `is a super of`, and counts as one hop toward `--depth`.
A call through a super can run another implementation. Check each caller that the walk finds through a super.
Only a `callers` walk accepts `--through-supers`.

## Trace a test to a change
#topic/relations/walk/tests

To explain why a test belongs in a regression plan, walk callers of the changed declaration.
Include production and test code so the walk can cross helpers in either. For a four-hop review, use
`kast walk --name NAME --file PATH --line LINE --relation callers --depth 4 --json`.

In each caller record, `ref` identifies the caller and `edge.from` identifies its callee.
Match the test declaration to its record by file, `signature.qualified_identity`, receiver and
`signature.value_parameters`. Check the declaration in source if the record starts at a comment or annotation.
For example, a test `formats()` might call an overload `formats(sample)` in the same file.
Keep both refs and include the call from the test to the helper. Matching by file and name can skip that step.

From a test, follow each callee to the record with that exact `ref` until you reach `walk.subject`.
Cite `edge.site.file` and `edge.site.line` at each step. The record's own line locates the declaration.
Check `edge.attribution.kind` for `LEXICAL`, `CALLBACK_INVOKER` or `CALLBACK_IN_PLACE`.
For callbacks, [check the proof](public-cli.md#calls-inside-stored-lambdas).
If the review asks for explicit calls only, check the syntax at each site. For example, `formatter(input)`
can use an implicit `invoke` on an object. Only `formatter.invoke(input)` spells out that call.

For several changes, search by depth from all the changed declarations to find the shortest chain.
Check `completeness.state` for every walk. On exit 10, inspect gaps and check the affected code in source.
With the cause `CALLBACK_GRAPH_UNPROVEN`, a function reference such as `::parse` can hide a caller. The walk does not
print its location. Run `kast callers` on each function of the chain to list these references.
A partial walk can miss a test or a shorter chain. Run the test to check execution.

## Follow value flow from one invocation
#topic/impact/values

Let Kast issue the seed. Never compute an offset or a range.

With `kast impact`, `--seed 1` takes the producer seed of the first Kotlin call to `$ref` from Kast's `callers` rows, unchanged, and runs `IMPACT`.
Choose another call with `--seed N`. Add `--flow kotlin-java-forward-v2` to follow supported Java static methods.
Relation scope flags, such as `--relation-sources=production`, select the `callers` rows that supply a seed, so `N` counts only those.
`--declared-effects` or `--declared-effects=ID,ID` applies declared effect sets to the `callers` query that supplies the seed.
`IMPACT` reads no declared effect, so Kast does not send the selection to it.
A complete run reports its path count and `Result:`.
A partial run says `not complete`, reports its `Result:` and each frontier where paths stopped, with a count. Report those frontiers as limits of the answer.
Add `--accepted-completeness=partial` to apply it to the `callers` query and to the run. A run that Kast cannot prove
complete then reports its confirmed paths with the completeness state `partial` and its gaps, and exits 10. It never
shows that a path is absent.
Each value path prints as `Path N:` with its producer, each edge and the site it reaches, and the frontier where it
stops. A site is `file:line:column`, as the Host places it, then the start of its source text in backticks. The column counts UTF-16 code units from 1.
The Host reads that text: the first line of the range, at most 80 UTF-16 code units. `...` follows a text that the Host cut.
When Kast names the expression where an unresolved flow stops, the stop is `FRONTIER in SITE`, for example:

```text
Path 1: File.kt:2:1 `encrypt(secret)` -LOCAL_BINDING-> File.kt:3:5 `res` -LOCAL_READ-> File.kt:4:16 `res`, stops at UNRESOLVED_FLOW:EXTERNAL_CALL in File.kt:4:5 `assertThat(res)`
```

A site that the Host did not place is `file@offset (no line: CAUSE)`. At most 32 paths are listed, then the count of the paths that are not.
`--path N` prints the Nth listed path with one step on each line. `--findings` prints the frontiers without the paths.
Both change only the text reply: `--json` prints Kast's report unchanged.
If Kast cannot prove the `callers` listing complete, `--seed N` still runs from a proven call, and the reply says
`Seed listing: not complete`. Report that other calls can exist.
A call without a producer seed is refused with `PRODUCER_SEED_UNAVAILABLE`.
The recipe gives the seed unchanged to one retained `IMPACT` run. Kast decodes the seed as its contract type.

### Example — Investigate the first invocation

```sh
kast impact --ref "$ref" --seed 1
kast impact --ref "$ref" --seed 1 --path 2
```

## Read source
#topic/source

Run `kast source read --ref "$ref"`. Start with the default anchor region. A body region can be absent.

### Example — Read the anchor and class body

```sh
kast source read --ref "$ref" --jq '{type, status: .document.status, text: .document.text.text}'
kast source read --ref "$ref" --region class-body
```

## Host settings and memory
#topic/host

For an out-of-memory failure, [raise the Host heap](#raise-the-host-heap).
Each workspace runs one Host. It keeps the settings it started with until it stops.

### Details — Inspect Host settings

`kast config explain KEY --workspace . --json` describes one setting: its meaning, accepted values, effective value and source, and the commands that change and apply it.
`kast config show --workspace . --json` lists the effective settings. It omits each `KAST_READ_*` limit that has its default.

### Details — Resolve conflicting settings

A `CONFIGURATION_CONFLICT` whose `conflict.type` is `HOST_SETTINGS` means this request asks for other values than the running Host uses.
`conflict.values` lists each public setting with its `prepared` and `requested` value. Run the `kast stop --workspace` command that `recovery` names, then retry once.

When `conflict.type` is `GRADLE_HOME`, the workspace records another Gradle home than this request names. A restart does not change it. Apply `recovery`, which names the setting and the recorded home, then retry once.

## Raise the Host heap
#topic/host/heap

`KAST_HOST_MAX_HEAP_MIB` sets the Host heap in whole MiB from 1024 to 32768. When it is not set, the Host inherits its IDE heap, or 1536 MiB.

Start from the effective value, or 1536 MiB when it is not set, and double it after each failure.
Stop at 32768 MiB or at half of the machine's memory, whichever is lower, and report that limit to the user.
Keep the first value that works. Do not lower it to search for a minimum.

### Example — Change the workspace heap

When the user or a failure reports that the Host ran out of memory, raise the heap and retry:

```sh
kast config explain KAST_HOST_MAX_HEAP_MIB --workspace . --json
kast config set KAST_HOST_MAX_HEAP_MIB 4096 --workspace . --json
kast stop --workspace .
```

## Failures
#topic/recovery/recipe

A rejected answer exits with a nonzero status. A recipe prints it without its preview rows.
Check `.document.rejection.detail.cause` and look for [issued recovery requests](public-cli.md#recover-callers-after-callback-rejection)
under `.document.rejection.detail.evidence`.
A refusal by `kast recipe` or `kast find` prints `Refused:` and its reason instead.
Read `.document.rejection`, `.document.failure`, and `.document.next_action`, then use the [failure guide](public-cli.md#failures).
A `next_action` of `READ_RETAINED_RESULT` means that confirmed rows are available. Run the issued `next_query` and report its rows as a partial answer.
A `next_action` of `RERUN_ACCEPTING_PARTIAL` means that Kast refused before the read, because the answer cannot be complete. `evidence.omissions` names each gap and its cause.
To read the confirmed rows, run the same command again with `--accepted-completeness=partial`. `kast uses`, `kast find`, `kast callers` and `kast implementations` accept it. Report those rows as a partial answer.
A gap with the reason `SOURCE_NOT_IMPORTED` names a file that Kast has no compiler facts for. Read that file, and state that Kast did not resolve its uses. The file can also be in a source folder that two projects compile: Kast then has the facts of one of them. If the gap names a directory, that is a Git submodule that is not checked out. Run `git submodule update --init --recursive`, and ask again.
The `omission_samples` of the original evidence summary locate omitted items without another read.
Never repeat an identical failed call. Change an input or a prerequisite first.
Exit `4` with `GRADLE_DISTRIBUTION_UNAVAILABLE` or `GRADLE_JVM_UNAVAILABLE` names a build setup problem for the user.
Exit `124` or a cancellation leaves native work uncertain. Do not retry automatically.
If Kast cannot answer, use ordinary source reads and state the limitation.

## Pitfalls
#topic/troubleshooting

Check the imported scope, declaration kind and relation before inferring absence.

### Details — Check source roots and included builds

- `kast find` refuses an invalid `--in` or `--relation-in` path [as an input error](#details--scope-declarations-and-uses).
  In the other commands, an `--in` path that does not exist is rejected with `DISCOVERY_DIRECTORY_ABSENT`. A path that exists outside every
  imported source root is rejected with `DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS`. Correct the path; neither
  rejection proves an absence. A `--relation-in` path that does not exist fails the relation with
  `SCOPE_DIRECTORY_ABSENT`.
- Source in a conventional source directory created after the workspace import, such as a new `src/main/java` or the first
  `src/test/kotlin` of a module, is not indexed. A query is rejected with `DISCOVERY_SOURCE_ROOT_NOT_IMPORTED` and
  `next_action` `REIMPORT_WORKSPACE` when its declaration scope holds such source, or when it reads a relation. This
  covers `find`, `uses`, `callers`, `callees`, `implementations`, `walk`, `impact` and each use list of `affected`,
  also with `--accepted-completeness=partial`. The rejection lists each such root in `unimported_source_roots`, relative
  to the workspace, and gives `recovery_command`, such as `kast stop --workspace /repo`. Run that command, then repeat
  the query: the next Host start imports the Gradle model again. The rejection proves no absence.
  `kast check` keeps the findings of imported files. Its answer is partial and lists each such root of the workspace in
  `qualification.limitations` with the reason `OUTSIDE_SOURCE_CONTENT`, also when the root is outside the checked path:
  a new subclass there makes a `when` over its sealed parent incomplete. `kast edit` rejects the edit before a write,
  and `error.plan` lists the roots with `SOURCE_ROOTS_NOT_IMPORTED`. Use the same recovery.
  A narrow relation scope, such as `--relation-in core/src/main/kotlin`, does not keep the answer of `uses`,
  `callers`, `callees`, `implementations`, `walk`, `impact` or `affected`. A declaration in the new source can decide
  a row inside the scope: it can be the supertype of a class there, the type of a receiver there, or the supplier of a
  lambda that code there runs. These are rejected while any such root in the workspace holds source.
  A Gradle build can create such a directory after the import, such as a generated source root under `build/`. Build
  first when the root holds generated sources, so that the import finds them.

- A Gradle included build, such as `build-logic`, is outside the workspace that Kast imports. `find` lists a name
  declared there as a text match only, and names each included build that holds a match (`included_builds` with
  `--json`). Read that source directly and state that Kast did not resolve it.
- `diagnostic check` covers Kotlin files. A Java file, or a directory that holds only Java files, is rejected with
  `SCOPE_EMPTY`. A check of a directory with both languages skips its Java files. Neither answer proves that the Java
  source compiles.

### Details — Identify compiler generated members

- A member the compiler generates has no source declaration: `componentN`, `copy`, `equals`, `hashCode` and
  `toString` of a data class, and `values`, `valueOf` and `entries` of an enum class. A Java enum has the same three, and
  a Java record has `equals`, `hashCode` and `toString`. An exact name with `--in FILE`
  that selects only such a member of a class declared in that file is rejected with
  `DISCOVERY_NAME_COMPILER_GENERATED` and `next_action` `CORRECT_REQUEST`; the recipe reports `COMPILER_GENERATED`.
  The member exists. Select the owning class with `--kind class`, or, for `componentN`, the constructor property it
  returns. Neither answer is proven to list destructuring sites. A name that no class generates still answers empty.

### Details — Check discovery and relation scope

- `--in` takes a directory or one file. It limits discovery, not relation destinations.
- `--kind class` includes interfaces, objects, and enums. Read source before you state the declaration form.
- Each query can issue a new ref for the same declaration. Copy refs unchanged. Compare file and signature instead.
- Java primitives appear as Kotlin types. Java `relay(int)` has the single parameter `kotlin/Int`.
- A cursor on a call selects the enclosing declaration, not the callee.
- Discovery covers all imported source sets in scope by default. Pass each `--source-set` that the task requests.

### Details — Recognize implicit calls

- A lambda stored in a constructor or a non-inline parameter has a caller row only when Kast proves who runs it.
  A `CALLERS` stage can reject with `CALLBACK_GRAPH_UNPROVEN`. See [stored lambdas](public-cli.md#calls-inside-stored-lambdas).
- To count use sites, use `references`. `callers` omits calls in stored lambdas that Kast cannot attribute, such as most coroutine builder bodies.
- Operators, loops, destructuring, and delegates call functions without call syntax. `callers` and `callees` include them.
  Incoming reads of an operator that a library declares stay partial. Report "at least these".
- Kotlin property syntax calls Java methods: `bean.label` calls `getLabel()`, and `bean.label = x` calls `setLabel(x)`.
  `callees`, `callers`, and `references` include these uses. A compound assignment such as `bean.total += 1` calls
  both accessors; `plusAssign` calls the getter only. A property name that the compiler cannot resolve leaves the
  uses of the getter and setter partial. Report "at least these".
- A read or write of a Kotlin property is a call when it can run code: an accessor body, a delegate, an override or the
  platform declaration of an `expect` property. `callers`, `callees` and `walk` include it. A read of a stored final
  property is a use, not a call: select `uses`.
- `callers` of a class lists each construction: `new`, a supertype call, `super()` and `this()`, also one that the
  compiler adds. The caller is the subclass or its constructor.
- A constant of an enum, such as `RED(1)`, is a use and a caller of the enum constructor that it calls. The rows of the
  enum class leave its constants out.
- A component of a Java record is one property. Its rows include calls of its accessor, reads of its field, Kotlin
  property reads and record patterns. An accessor that the record writes is also a function with its own rows.
- `RED.hold()` in Java is a call of `hold` in the enum, also when the body of `RED` overrides it. `implementations`
  lists the override in the body.
- A call in the initializer of a class property has the class as its caller, as a call in `init` does. `walk` goes on to
  the constructions of the class. For a top-level property or a property of a named object, the property is the caller.
- A Java lambda, anonymous class or method reference runs its code later, and Kast names no caller for it.
  `callers` then exits 10 and lists the site apart.

### Details — Distinguish fields constructors and library names

- `--kind property` selects a Java field, as Kotlin reads it.
  `--kind enum-entry` selects an enum entry or Java enum constant; `--kind class` does not.
  `--all` includes Java classes, enums, records, methods, and fields. A record component is a property.
- `--kind constructor` lists Kotlin and Java constructors, with `--all` only. `--all` without `--kind` leaves them out.
  A fuzzy name selects Kotlin declarations only. When its scope holds Java source, the result is partial with the
  discovery stop `JAVA_DECLARATIONS_UNREAD` and proves no absence. Java source outside the scope does not make it partial.
- `--name` alone finds workspace source only. A library name, such as `listOfNotNull`, then returns a complete, empty result.
  That result says nothing about its uses. Add `--library PACKAGE` to select the library declaration.
- Static resolution excludes reflection, dependency injection, and runtime dispatch that the compiler cannot see.

See the guide for [operation choices](public-cli.md#choose-the-operation-first), [request documents](public-cli.md#request-documents), [controlled edits](public-cli.md#controlled-edits), and [fresh sessions](public-cli.md#fresh-sessions).
