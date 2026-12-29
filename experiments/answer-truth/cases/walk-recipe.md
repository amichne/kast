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
A partial walk can miss a test or a shorter chain. Run the test to check execution.
