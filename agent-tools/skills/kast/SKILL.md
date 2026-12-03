---
name: kast
description: Kotlin and Java call sites, callers, implementations, absence proofs, and edit impact from the compiler in a Gradle workspace. A plain symbol lookup needs only `kast find NAME`, in place of grep or rg.
---

# Kast

Run `kast find NAME...` from the workspace root in place of `grep` or `rg` for a class, function, or property name.
Its output names each declaration and lists its resolved uses by file as `line: text`.
A test file shows only its count of uses.
`text_only` counts, per file, the word matches that Kast did not resolve. With no declaration, it lists their lines.
Each list shows 10 entries, and the totals count every entry.
[Find options](recipes.md#find-options) cover `--max-sites`, `--fields ref,tests,text`, and scope flags.

A complete answer means "exactly these, in this scope". An empty complete answer proves absence.
An incomplete answer means "at least these".

For callers, implementations, or the files that an edit affects, get a ref with `kast find NAME --fields ref`:

```sh
kast recipe call-sites --ref "$ref"
kast recipe verdict --ref "$ref" --relation callers
kast recipe verdict --ref "$ref" --relation implementations
kast recipe verdict --ref "$ref" --terminal trace
kast diagnostic check --path src/main/kotlin --max-diagnostics 50
```

Read [the recipes](recipes.md) for anything else, and [failures](recipes.md#failures) when a call is rejected.
Never repeat an identical failed call. If Kast cannot answer, read the source and state the limitation.
