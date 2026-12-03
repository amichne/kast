---
name: kast
description: Kotlin and Java call sites, callers, implementations, absence proofs, and edit impact from the compiler in a Gradle workspace. A plain symbol lookup needs only `kast find NAME`, in place of grep or rg.
---

# Kast

Kast answers from the compiler model of this Gradle workspace.
Text search matches every same-named declaration, misses implicit calls, and cannot prove that something is absent.
The first query prepares a private Host, which can take minutes. Later calls reuse it.
Use Kast only in a workspace whose build code the user trusts.

## Find a symbol

Run `kast find` in place of `grep` or `rg` whenever you search for a class, function, or property name.
Run it from the workspace root.

```sh
kast find deleteByPrefix
```

The default answer is short:

```json
{"name":"deleteByPrefix","complete":true,
 "declarations":[{"declaration":"demo.Store.deleteByPrefix","at":"src/main/kotlin/demo/Store.kt:12",
   "complete":true,"sites_total":2,
   "sites":{"src/main/kotlin/demo/Cleanup.kt":["40: store.deleteByPrefix(prefix)"],
            "src/test/kotlin/demo/StoreTest.kt":["18: store.deleteByPrefix(\"a\")"]}}],
 "text_only_total":1,"text_only":{"src/main/kotlin/demo/Admin.kt":["7: // deleteByPrefix runs nightly"]}}
```

- Name several symbols in one call, such as `kast find save load`. Each name prints its own JSON line.
- `sites` lists the compiler-resolved uses of each same-named declaration, grouped by file as `line: text`.
  It leaves out imports, documentation links, and callable references such as `::deleteByPrefix`.
- `text_only` lists the word matches that no declaration or resolved use accounts for,
  such as comments, strings, reflection, and Java fields.
- Each list shows its first 10 entries. `sites_total` and `text_only_total` count all of them.
  Pass `--max-sites N` or `--max-sites all` for more.
- `--fields` adds data only when you ask for it. Pass a comma-separated list:
  - `ref`: each declaration's exact ref, for the commands under [Go further](#go-further)
  - `verdict`: the full verdict of each use list
  - `counts`: the documentation links, imports, and callable references left out of `sites`
- `--in DIR` and `--kind KIND` select among same-named declarations.
  More than 10 is refused with every candidate and its ref. Select one, or raise `--max-declarations N`.
- `--relation-in DIR`, `--relation-source-set NAME`, `--relation-production-only`, and `--relation-exclude-generated`
  scope the uses and the text search.

`complete` is `true` only when the declaration search and every use list are complete.
A name with text matches and no declaration is never complete. It can be a Java field, a local, or a library symbol.

## Claim only what the answer proves

| Answer | Claim |
| --- | --- |
| Complete with rows | "Exactly these, in this scope." |
| Complete and empty | "None exist in this scope, under static compiler resolution." |
| Incomplete or rejected | "At least these." Report the gap. Never claim absence. |

## Go further

Get a declaration's ref with `kast find NAME --fields ref`, then run the command that answers the question:

```sh
kast recipe call-sites --ref "$ref"
kast recipe verdict --ref "$ref" --relation callers
kast recipe verdict --ref "$ref" --relation implementations
kast recipe verdict --ref "$ref" --terminal trace
kast diagnostic check --path src/main/kotlin --max-diagnostics 50
```

`call-sites` lists each use with its context. `callers` names calling declarations, not call sites.
`--terminal trace` lists the declarations and files that an edit of `$ref` affects.
After the edit, `diagnostic check` compiles those files without a Gradle build.

Read [the recipes](recipes.md) for anything else:

- [uses through an interface and its implementations](recipes.md#recipes) with `dispatch-sites`
- [exact selection by file and line](recipes.md#select-exactly), and the relations Kast follows
- [proofs of absence and set operations](recipes.md#build-a-working-set) over retained results
- [value flow](recipes.md#recipes) with `impact`, and [library declarations](recipes.md#recipes)
- [Host settings and memory](recipes.md#host-settings-and-memory) and [pitfalls](recipes.md#pitfalls)

## Failures

A Kast rejection prints its document and exits with a nonzero status.
Read `.document.rejection` and `.document.next_action`. A refusal by the recipe prints `recipe_rejected` and its reason.
Never repeat an identical failed call: change an input first. The [failure guide](recipes.md#failures) covers each case.
If Kast cannot answer, read the source and state the limitation.
