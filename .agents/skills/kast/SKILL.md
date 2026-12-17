---
name: kast
description: Find Kotlin and Java callers, implementations, absence proofs, and edit impact in a Gradle workspace. Check or author declared effect sets. For symbol lookup alone, use `kast find NAME` without reading this skill. Read it for relations or after a rejected call.
---

# Kast
#surface/skill #kast

A complete answer covers the requested relation and scope in the imported model.
If source suggests a missing use, check diagnostics for unresolved dependencies before claiming absence.
An incomplete answer means "at least these". Check `complete` even when `kast find NAME --json` exits 0.
Inspect text-only matches in source before attributing a use.

## Find declarations and uses
#topic/declarations

Run `kast find NAME...` from the workspace root in place of `grep` or `rg` for a class, function, or property name.
Add `--preview` to see text matches and then the first confirmed declaration on stderr. Wait for the final answer before claiming a use or absence.
Its answer names each declaration with its line span, such as `src/A.kt lines 12-40`, so you can read just those lines.
Below it, each file counts the compiler-resolved uses there. The text matches that Kast did not resolve follow, counted per file.
Add `--fields lines` for the use lines as `line: text`. Test files stay counts unless you add `tests`.
Each list shows 10 files and says how many it leaves out; the totals count every entry.
[Find options](recipes.md#find-options) cover `--max-sites`, the other fields, and scope flags.

## Inspect callers, implementations and edit impact
#topic/relations/callers

For callers, implementations, or the files that an edit affects, get a ref with `kast find NAME --fields ref`.
For overloaded functions, [select by signature](recipes.md#select-exactly) before copying a ref.
Every agent command prints text; add `--json` when a script reads it. Run `kast --help` for the list.

Before changing a signature, [check callable references](recipes.md#follow-declaration-relations).
A complete list of direct calls can omit `::function` uses that still compile after a parameter swap.

### Example — Inspect a selected declaration

```sh
kast callers --ref "$ref"
kast uses --ref "$ref"
kast callees --ref "$ref"
kast implementations --ref "$ref"
kast implementations --ref "$ref" --up
kast check src/main/kotlin --max-diagnostics 50
```

`callers` reads every page. If Kast cannot prove the answer complete, it keeps the proven callers, lists each source
use in the same scope that has no proven caller, and exits 10. `uses --dispatch` adds calls bound to an interface or
an override. Each verb accepts the relation scope flags; `callers` also accepts `--declared-effects`.
Do not compose `kast query` calls when a verb answers the question. A verb applies the paging, recovery and
completeness checks for you.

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
