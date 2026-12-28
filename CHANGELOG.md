# Kast changelog

## Unreleased

- A rule can start in a repository that already breaks it. `kast rule baseline FILE` prints a baseline: the declaration key of each function that calls the target, and its number of calls. `kast rule check FILE --baseline BASELINE` then fails when a declaration has more calls than its entry, or fewer, so the number of accepted calls can only fall. One call can replace another in the same entry. An entry stays valid when its declaration moves to another file. [Forbid a direct call](docs/public/forbid-calls.mdx#accept-the-calls-that-exist-today) shows the file.
- A baseline can hold waivers. A waiver accepts an exact number of calls in one function until a date, and it names an owner and a reason. The report lists each waived call. After the date, `kast rule check` exits 12 and names the owner. [Accept a call until a date](docs/public/forbid-calls.mdx#accept-a-call-until-a-date) shows the fields.
- `kast rule check FILE --format sarif` prints SARIF 2.1.0 for GitHub code scanning and other viewers. A rule that is not proven has an error of its own, so a viewer cannot show it as a pass. [Show the result in code scanning](docs/public/forbid-calls.mdx#show-the-result-in-code-scanning) states how each result appears.
- `kast find`, `kast uses --name` and `kast query --name` take a Kotlin name with its backticks, as source writes it: ``kast find '`run(Int)`'``. Before, Kast refused each name in backticks. It also refused a test name that starts like a call, such as `parse(x) is stable`, and a name that starts with a symbol, such as `(edge) is empty`, so no spelling could find these tests.
- A repository can forbid direct calls of one function. `kast rule check FILE` reads a committed rule file that names one overload by its declaration key, and the scope that must not call it. The result is `VIOLATED` with the file and line of each call (exit `12`), `PROVEN_ABSENT` (exit `0`) or `NOT_PROVEN` (exit `10`). A partial read or a callable reference such as `::refund` never proves absence, and one confirmed call violates the rule also on a partial read. A constructor, `toString()`, `equals(Any?)` and `hashCode()` cannot be the target. [Forbid a direct call](docs/public/forbid-calls.mdx) shows the file.
- `kast result resume` is gone. No call of it could succeed, because Kast never gave a token that the command accepts. Read the rest of a long answer with `kast result read --ref RESULT` and its cursors. The [stability policy](docs/public/stability.mdx#how-a-break-is-announced) names this exception.
- `kast callers` proves its answer for a call in `forEach { }` on an `Iterable` or an `IntArray` with every version of the Kotlin standard library. Before, the answer was partial unless the project used Kotlin 2.4.10.
- `kast uses` and `--relation references` or `callers` find each declaration that a use names when a type inherits one member from two supertypes, also through a class that delegates with `by`. With `interface Joined : Left, Right`, a call of `joined.shared()` was a use of `Left.shared` only, and the answer for `Right.shared` was complete without it. This applies to calls in Kotlin and in Java, and to the calls of `iterator()` and `close()` that a Java `for` loop and a `try` with resources make.
- Each row of `--relation references --output occurrences` states what the occurrence does with its target, in `usage`: `CALL`, `FUNCTION_VALUE`, `DOCUMENTATION` or `MENTION`. Before, a call and a KDoc link both had the `context` `CODE` only. [Compare the four values](docs/public/callers.mdx#follow-outgoing-calls-or-inspect-uses).
- A committed script can name a declaration. `kast query --fields key` returns a declaration key, such as `v1:function:shop.orders.refund:(shop.orders.Order)`, and `kast query --key KEY` starts from that declaration. The key stays the same across Host restarts, moves within the package and checkouts of the repository. A key that no declaration or more than one declaration has is rejected with the candidates. Local, library and generated declarations say that they have no key.
- A committed query file can leave a declaration key, a directory or a package open. The file has the type `QUERY_FILE` and declares its parameters, and `kast query --request FILE --bind NAME=VALUE` gives each one its value. `kast recipe collect` takes the same flags. Kast rejects a query file that holds a ref, a retained result, an impact seed or a file offset. [Direct test calls](docs/public/test-calls.mdx) shows one such file.
- One request file can hold a whole question. The `right` input of `INTERSECT`, `UNION`, `DIFFERENCE` and `JOIN` takes a query, and Kast runs it in the same invocation, so the file needs no retained result that can expire. When the right query does not prove its answer, Kast rejects the whole request with `RIGHT_INPUT_INCOMPLETE`. [Direct test calls](docs/public/test-calls.mdx) shows one such file.
- `kast query` and `kast recipe collect` [filter declarations](docs/public/queries.mdx#filter-declarations) by compiler facts: `--annotation`, `--modifier`, `--modality`, `--receiver-type`, `--parameter-type`, `--return-type` and `--parameters`. `--parameters '(kotlin.String)'` compares the whole parameter list, with type arguments, null marks and the bounds of type parameters, so a relation after it follows only the overloads with that list. `--fields facts` returns the same facts for each declaration.
- `--none annotation`, `--none modifier`, `--none receiver` and `--none context-parameter` keep the declarations that have no such part. `--parameters '<>(kotlin.String)'` keeps only the functions without type parameters.
- `kast edit plan-call-replacement --request FILE` shows what one rule, such as "replace `legacyFetch(id, null)` with `fetch(FetchKey(id))`", does to each use of a function. It writes no file. The compiler reads each changed file in memory. The answer divides all uses into changed calls with their new text and [uses that stay with a reason](docs/public/edits.mdx#see-what-a-call-replacement-does-before-you-edit), such as `412 selected = 397 changed + 15 residue`. If Kast cannot prove that it found each use, it gives no plan.
- `kast uses` and `kast callers` for a function with overloads name each Java call that fits no overload, such as a call with too many arguments, and the answer is partial. Before, the answer left the call out and said that it was complete. A call on a class that Kast cannot read, such as a generated class that the IDE does not index, is still left out.
- `--modality` gives the modality after compiler plugins such as all-open. When a fact has no proof, the answer is partial with `FACTS_INCOMPLETE` and names each declaration and its reason.
- A caller, callee or walk answer states the weakest evidence that it has for who runs a lambda, in `proof_model.weakest_callback_evidence`, and each callback row states its own in `evidence_class`. So a `callsInPlace` contract that Kotlin does not verify (`ASSERTED_CONTRACT`) no longer looks like a body that Kast read (`SCANNED_BODY`). An answer that reads or combines retained results is as weak as its weakest input. [Compare the five classes](docs/public/lambda-callers.mdx#how-strong-is-the-evidence).
- An answer now also names each declared effect rule that it used for a lambda kept in a read-only value. It left such a rule out before.
- Kast no longer names a caller for a lambda in a `vararg` parameter of an inline function. Kotlin passes these lambdas in an array, and the function can store it. The answer is now partial and gives the reason.
- A search for a Kotlin name with spaces, such as a test name in backticks, opens only the files that hold each word of the name. Before, it read every Kotlin file in the scope and could stop at the work limit. A name with `$`, with a letter outside ASCII or with a word of more than 100 characters still reads every file.

## [1.0.2](https://github.com/amichne/kast/releases/tag/v1.0.2)

- macOS no longer blocks `Kast.app` with the message that it is damaged and can't be opened. A Mac on which 1.0.1 is blocked needs `kast reset --yes` and a new installation. The [release notes](docs/releases/1.0.2.md#if-macos-blocked-kastapp) give the steps.
- `kast upgrade` starts the Java of the new build before it leaves the installed build. If that Java cannot start, the upgrade ends with `JAVA_REJECTED` and the installed build stays.
- The Host no longer downloads a compatibility list and a plugin list from JetBrains.
- `KAST-NOTICE.txt` also names JetBrains' Open-Source Build Terms.
- `kast affected` keeps the declarations that a diff changes as one result and prints its `Result:` reference. A later query can take it, as in `kast recipe collect --all --kind function --source-set main --intersect "$changed" --without "$tested"`, which lists the changed functions that no test calls directly. When a changed declaration can be missing, the report keeps no result and says why. JSON gives it in `changed_set`.
- Each `changed` entry of `kast affected --json` has the exact reference of its declaration in `ref`.
- `kast affected` counts the production uses and the test uses inside the diff apart, in `production_in_diff` and `tests_in_diff`. `uses_in_diff` stays their sum.

## [1.0.1](https://github.com/amichne/kast/releases/tag/v1.0.1)

- Kast answers for a class that a function declares, its constructors and its members. `kast uses`, `callers`, `callees`, `implementations` and `walk` refused each of them before. A relation that reaches such a declaration now names it, so an answer that was partial for that reason only is now complete.
- `kast uses` and `callers` for a member of a class or an anonymous object in a function include uses in the rest of the file, where a private function returns the class.
- `--name NAME --file PATH` also selects a declaration inside a function. Kast searches these declarations only when no other declaration matches the name and the line, so a selection that worked before does not change.
- The signature of a class inside a function has the new type `LOCAL_CLASS`, and its `address` has the kind `CLASS`. The address of its constructor has the kind `CONSTRUCTOR`. A script that reads `signature` must accept these values, which appear only for declarations that Kast refused before.
- The Host runs on JetBrains' open-source build of IntelliJ IDEA 2026.3.1, under the Apache License 2.0. After an upgrade, Kast imports and indexes each workspace once more.
- Each download contains the license terms of its bundled libraries, and says where to get the source of the GPL and LGPL parts.
- After an abandoned idle stop, a Host accepts requests again. In 1.0.0 it could refuse each request until its process ended.

## 1.0.0

Kast 1.x freezes [public contract 24](docs/public/stability.mdx) and declared effect file format 2. [Migrate from 0.55.2](docs/public/migration.mdx) before switching a script or an agent.

### Agent commands

- Run `kast find`, `callers`, `callees`, `uses`, `implementations`, `walk`, `affected`, `impact` and `check` directly. Each answer reports `completeness.state` and `completeness.gaps`. A partial answer exits `10`. An exhaustive search can establish that a name is absent.
- Kast reads Android applications and libraries, and the Android source sets of Kotlin Multiplatform modules. It imports [one build variant](docs/public/workspace-settings.mdx#android-projects) of each module, with its unit tests and device tests. Earlier versions left these modules out and still said that an answer was complete.
- An answer no longer looks complete when a source directory in its scope was created after the workspace import. The query is rejected with `DISCOVERY_SOURCE_ROOT_NOT_IMPORTED`, the directories and a recovery command. A relation, such as `kast uses`, `callers`, `callees`, `implementations` or `walk`, checks every source directory of the workspace, also with `--relation-in`. `kast check` reports a partial answer.
- `kast callers`, `kast callees` and `kast walk` over either relation no longer report a complete answer when a lambda makes the call and no row names it: a default value used by an omitted argument, a lambda that a factory returns, a lambda inside a lambda that a function or an object method returns or keeps, a `lazy` value outside a property delegate, or, for callees, a lambda passed to a function that Kast cannot prove runs it in place. The answer is partial with `CALLBACK_GRAPH_UNPROVEN` and exits `10`.
- `kast callees` lists a call in a lambda, with the attribution `CALLBACK_IN_PLACE`, when the receiving function runs the lambda before it returns. `kast callers` and `kast callees` now read who runs each outer lambda before they name a call in a nested lambda. With `--relation-in`, `kast callers` is partial when unknown code can run a lambda that a function outside the directory supplies.
- A read or write of a Kotlin property that can run code, such as a getter body, a delegate or an override, is a call. `kast callers`, `kast callees` and `kast walk` include it.
- `kast callers` names no caller for a call in a Java lambda, a Java anonymous class or a Java method reference. The answer is partial and lists the site. A receiver label such as `this@name(...)` is not a call of `name`.
- `kast callers` and `kast uses` include calls that the source does not name: a Java `for` loop calls `iterator`, a Java `try` with resources calls `close`, and a `when` comparison calls `equals`. `kast callers` and `kast uses` for a class include `super()`, `this()`, the `super()` that the compiler adds, Java anonymous subclasses, and constructor calls through a typealias. `kast callers` does not include Java code that only names the class, as in `Name.method()` or `new Box<Name>()`.
- The caller of a call in a property initializer of a class is the class, as for an `init` block. `kast walk` therefore continues to the code that constructs the class.
- `kast implementations` includes abstract classes, sub-interfaces and abstract members at each level.
- Kast answers for Java enums and records, and for their constants, components and members. Earlier versions refused each of them. A Java annotation type is still refused.
- `kast uses` and `callers` for a package-private Java declaration include Kotlin files that declare its package in another directory. Earlier versions left them out and said that the answer was complete.
- `kast uses` and `callers` for a constructor include Kotlin calls through an import alias, and for a Java constructor with parameters the superclass call of a Kotlin class, as in `class Sub : Base(1)`. Earlier versions left these out and said that the answer was complete.
- In a Kotlin Multiplatform project, a call in common code to an `expect` declaration is a use of each `actual` declaration, also through an `actual typealias`. `kast implementations` for an `expect` declaration lists each `actual` one.
- `kast uses`, `callers` and `implementations` connect Java and Kotlin code through a getter that Lombok generates.
- `kast find NAME` and `--name NAME` accept a Kotlin name that source writes in backticks, such as `kast find 'does a thing'`. Earlier versions refused it, and `kast find` read each word as one name.
- An answer is not complete when a file that Kast has no compiler facts for, such as Groovy or Scala source or the source of a Multiplatform target that the build leaves out, contains the name of the declaration. The answer names the file in `not_imported`. `--accepted-completeness=partial` gives the proven rows, also for `kast implementations`. `kast find` counts the text matches in these files and in `buildSrc`.
- `kast uses` and `callers` for an operator, such as `plus` or `get`, check only the calls that the types allow.
- A list of supers or callees names the library declarations that it leaves out.
- A workspace is ready only when Kast can match each module with its Gradle project. If not, the preparation fails with `SOURCE_MODEL_REJECTED` and names the module. Kast reads a project with `buildSrc` on Gradle 7.
- Make controlled changes with `kast edit add-declaration` and `kast edit replace-body`. Keep the receipt and inspect interrupted changes before retrying. A rejected edit reports its cause, the compiler errors and the next action in `error.explanation`.
- `kast edit add-declaration` rejects a declaration that existing code would call in place of its earlier target, and restores the file. A verified receipt names the compared scope in `application.binding_comparison`.
- Kast rejects an edit, and `kast check` is partial, while a source directory of the workspace is not imported.
- Declare how a library invokes callbacks in a workspace file and verify the rules with `kast declared-effects check`. A rule that Kast does not need is `ALREADY_ANSWERED`, and `proof` names the evidence.
- A workspace starts after its Host was killed, also during the first run there and when another process now has the process number of that Host.

### Changes for scripts

- Use snake_case fields and uppercase enumerated values in public requests and answers. Read `failure` on query and agent refusals. Inspect the installed schemas with `kast describe`.
- Use `kast recipe collect` to read every page. Use `kast uses` for source locations and `kast uses --dispatch` for dispatch targets. Update relation filters, result limits and trace options using the [command table](docs/public/migration.mdx#change-commands-and-options).
- Choose `--accepted-completeness=partial` where supported to keep proven rows when Kast cannot establish the full answer. A partial result cannot establish absence.
- Name searches skip local declarations by default. Use `--locals` when you need them. Select enum entries with `--kind enum-entry`.
- The Host stops after 30 idle minutes by default. Set `KAST_HOST_IDLE_SHUTDOWN` to `off` to keep the earlier behavior.
- Read [exit status](docs/public/reference.mdx#exit-status) `10` only as an answer that Kast did not prove complete. A malformed or stale reference, a missing path, or an unknown result now exits `2`. A managed workspace rejection exits `4`. `kast check` on a missing path reports `SCOPE_PATH_ABSENT`.

### Removed

- The `execution_mode` field of a query request, and `max_work_units` in the budget of a `RUN`. A run has no implicit work or time limit. Set `max_elapsed_ms` for a timeout.
- The MCP server and its tools, the Codex launcher and the persistent Codex App Server integration. Use the Kast plugin or export the skill for a CLI-capable agent.
- The preview commands `kast query sites`, `kast query callers`, `kast query affected` and `kast query impact`. Use `kast uses`, `kast callers`, `kast affected` and `kast impact`.
- The `--catalog` option. Every command accepts the complete query grammar.
- TOON output and six obsolete [configuration keys](docs/public/migration.mdx#clean-up-settings). Use `--json` in scripts.

[Earlier releases](https://github.com/amichne/kast/releases)
