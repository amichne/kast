---
name: kast
description: Find Kotlin and Java callers, overrides, implementations and edit impact in Gradle projects. For a known declaration, run `kast uses --name NAME --file PATH --line LINE`. Add `--relation-in DIR` to scope uses. Check calls and callable references. For a name alone, run `kast find NAME`. Read the skill for relations, functions by return type, calls of library functions, untested functions, call rules, absence proofs, declared effects or a rejected call.
---

# Kast
#surface/skill #kast

A complete answer covers the requested relation and scope in the imported model.
If source suggests a missing use, check diagnostics for unresolved dependencies before claiming absence.
An incomplete answer means "at least these". With `--json`, read `completeness.state` and `completeness.gaps`; a partial answer, including one from `kast find`, exits 10.
Inspect text-only matches in source before attributing a use.

## Find declarations and uses
#topic/declarations

If you know the declaration's file and line, go straight to `kast uses --name NAME --file PATH --line LINE`.
Add `--relation-in DIR` to limit the search for uses. Reuse a complete result, including zero sites, while the source and scope stay the same.
For an exact declaration, leave `--dispatch` off. A call through an interface may resolve to a different declaration.
Check implicit calls such as `items[key]` for `get`. A repeated line number can mean two calls to edit on that line.
When reviewing a migration, compare full `path:line` pairs. Add missing callers from `uses` and remove unrelated callers using their paths in the plan.
For renames, check the separate callable references even when the site count is zero. With `--json`, read both `uses` and `callable_reference_sites`.
When choosing tests, [trace each test to the change](recipes.md#trace-a-test-to-a-change) through helpers, property initializers and fixture constructors.
Static uses alone cannot establish which tests execute a call. Run the tests to confirm.

If you only need declarations and uses within one module, run `kast find NAME --in DIR --relation-in DIR --fields lines,tests --max-uses 6` from the workspace root.
Use the module directory for both flags. `--in` selects declarations. `--relation-in` limits uses and text matches.
To check for an ignored input, run `kast find FIELD --in API --relation-in CONSUMER` with the directories that declare and read the field.
In a complete result, check each declaration with no uses against the expected behavior. Following a shared helper only shows paths that already call it.
For a workspace-wide search, including callers in other modules, run `kast find NAME...` from the workspace root.
Add `--preview` for early matches on stderr. Wait for the final answer before claiming a use or absence.
Each declaration has a file and line span, such as `src/A.kt lines 12-40`. Kast counts resolved uses and other text matches separately.
If a library type yields only text matches, keep that result partial. Open a matching file and look up a project declaration that uses the type.
For example, `kast find EventAdapter` follows uses of the adapter itself.
Add `--fields lines` to see use lines. Include `tests` to see lines in test files too.
Kast counts callable references such as `::name` separately from calls. Run `kast uses` to list them.
The default shows 10 files per list. Totals include omitted entries.
[Find options](recipes.md#find-options) cover `--max-uses`, the other fields, and scope flags.

## Inspect callers, implementations and edit impact
#topic/relations/callers

For callers, implementations, or the files that an edit affects, get a ref with `kast find NAME --fields ref`.
For overloaded functions, [select by signature](recipes.md#select-exactly) before copying a ref.
Every agent command prints text; add `--json` when a script reads it. Run `kast --help` for the list.

Choose the verb by the question:

| Question | Command |
| --- | --- |
| Which declarations call it? | `kast callers --ref "$ref"` |
| Which lines break if its signature changes? | `kast uses --ref "$ref"` |
| Which calls can run it or an override of it? | `kast uses --ref "$ref" --dispatch` |
| What implements or overrides it? | `kast implementations --ref "$ref"` |
| What does it override or implement? | `kast implementations --ref "$ref" --supers` |
| What does it call? | `kast callees --ref "$ref"` |
| What does it reach within N hops? | [`kast walk --ref "$ref" --relation callers --depth N`](recipes.md#walk-several-hops-of-one-relation) |

`uses` lists calls, type uses and other uses in production and test sources by `file:line`, then each callable
reference such as `::name` apart. A signature change breaks a callable reference as it breaks a call.
In `callers`, a callable reference that an inline call runs, such as `xs.forEach(::name)`, makes the enclosing
function a caller. `callers` lists each other callable reference by `file:line` with the reason it has no caller row.
A constructor reference such as `::Name` counts for the class and for the constructor that the compiler selects.
For a class, `uses` also lists each construction through a typealias and each `this()` or `super()` call.
`implementations` is transitive. It includes abstract classes, sub-interfaces, anonymous objects, and members of local declarations as `local function`.
For an `expect` declaration it includes each `actual` declaration. A use of an `expect` declaration in common code is a use of each `actual` one.
Each `implementations` and `callees` row names its declaration at `file:line`.

`callers` reads every page. If Kast cannot prove the answer complete, it keeps the proven callers, lists each source
use in the same scope that has no proven caller, and exits 10. `uses --dispatch` adds calls bound to an interface or
an override. Each verb accepts the relation scope flags; `callers` also accepts `--declared-effects`.
If Kast knows before the read that `uses` or `callers` cannot be complete, it refuses at once and names each gap.
Add `--accepted-completeness=partial` to read the confirmed rows. Report them as a partial answer: they never show that
a use is absent. `implementations`, `affected` and `impact` also accept the flag. Every partial answer exits 10.
`not_imported` names each file that can hold more rows and that Kast has no compiler facts for, such as Groovy or Scala
source. Read those files yourself. A directory in that list is a Git submodule that is not checked out: run
`git submodule update --init --recursive`, and ask again. `unreadable_libraries` names a library that Kast cannot read and its module. Any
file of that module can use it, so repair the dependency, run `kast stop` and ask again before you say that a library
function has no use.
A `callers` answer that is not complete, such as `CALLBACK_GRAPH_UNPROVEN`, can still come with a complete `uses` list.
When the question is which lines to change, answer it from `uses`.
Do not compose `kast query` calls when a verb answers the question. A verb applies the paging, recovery and
completeness checks for you.

### Details — Choose a command for a whole set

Text does not show an inferred type, the overload of a call, or the class that owns a member. When the question asks for each match,
start with the command, and read its section first:

| Question | Command |
| --- | --- |
| Which functions return a type, or have an annotation or a modifier? | [`kast recipe collect --all --kind function --in DIR --return-type CLASS`](recipes.md#find-declarations-by-annotation-modifier-or-type) |
| Where does the project call a JDK or library function? | [`kast recipe collect --library PACKAGE --name NAME`](recipes.md#find-uses-of-a-library-declaration), then `kast uses --ref "$ref"` |
| Which functions does no test call? | [One query with `--not-called-in DIR`](recipes.md#find-public-functions-without-direct-test-calls) |
| Do the calls agree with a rule and its baseline? | [`kast rule check RULE_FILE --baseline BASELINE_FILE`](public-cli.md#example--check-a-committed-rule) |
| Which calls can one replacement change, and which stay? | [`kast edit plan-call-replacement --request FILE`](public-cli.md#details--preview-a-call-replacement) |
| What does the inspection profile of the team report? | [`kast inspection run --path DIR --profile FILE`](public-cli.md#details--run-an-inspection-profile). On a partial answer, do each `next_action` in `gaps` |

### Example — Check diagnostics after an edit

```sh
kast check src/main/kotlin --max-diagnostics 50
```

## Check callback evidence
#topic/callbacks

`kast callers` recovers proven callers and source uses for you, and names each declared effect it applied.
For `CALLBACK_GRAPH_UNPROVEN`, read [declared effect sets](public-cli.md#declared-effect-sets), run
`kast declared-effects check`, and compare `kast callers --ref "$ref"` with `kast callers --ref "$ref" --declared-effects=ID`.
When asked to write a declared effect set, [trace the callback and define a rule](public-cli.md#define-a-rule-when-asked).

## Review a diff
#topic/review

To review a change, run `kast affected --base REVISION`. It lists the uses that the diff does not edit, for
each declaration that the diff changes. Check every listed use against the diff, and report each use that the diff
breaks at that use's file and line.

## Recover from a rejected call
#topic/recovery

Read [the recipes](recipes.md) for anything else, and [failures](recipes.md#failures) when a call is rejected.
Never repeat an identical failed call. If Kast cannot answer, read the source and state the limitation.
