---
type: Engineering Guide
title: "Unused code"
description: "Read before you look for code to remove, or change the command that finds it."
resource: "repo://config/unused"
tags: [kast, verification]
timestamp: "2027-01-01T18:30:00Z"
source_revision: 14dcbd00e4f795d8b7c0bc5d962f336382566504
code_sources:
  - path: config/unused/unused
---

# Unused code

`mise run unused` lists the Kotlin declarations that production code does not reach. It changes no file. Use `--in DIR` for one area.

The mark over class files is fast and sees dead cycles, but it does not see inline functions or constants. Kast resolves each use, but one question for each declaration of the workspace takes too long. So the class files select the candidates, and only a complete Kast answer decides.

## Read a row

| State | Meaning | Action |
| --- | --- | --- |
| `UNUSED` | Each use is in an unused declaration. A later wave is only used by earlier waves, or by itself in a cycle. | Remove the whole tree, then compile. |
| `TEST_ONLY` | Production code does not use it, and a test does. | Decide first: it is a test seam, or a dead feature with its tests. |
| `UNDECIDED` | Kast gave no complete answer. | Ask `kast uses` and read its gaps. |

`last-named` is the date of the last commit that added or removed the name. An old date is a reason to look first. It proves nothing.

## Before you remove

- The command skips properties. A serialized property has no reader in the source, and a data class compares properties that no code names. A property can also have a writer that passes it by position.
- The command does not judge test source. For private test helpers, read the `UnusedPrivate` and `UnusedVariable` rows in `config/detekt/baselines`. Detekt resolves only some types there, so a row can be false. A private name that occurs once in its file is unused.
- It does not read `build-logic`, `buildSrc`, Go or Python. Kast does not import an included build, so search the name of a task class there. `mise run frontend` finds unused Go code.
- Keep a variant that only a decoder makes, and a type that an outside contract names.
- Run the tests of each changed module after the compile. Some tests read class files and name a class or a library call as text. When such a test requires a call that only the removed code made, name the call that production makes now.
- Delete the baseline rows that name the removed code. The checks reject a stale row.
- Repeat the command after a removal. A private constant or an import can become unused.
- When you split one tested removal into several pull requests, compile each branch alone. A caller and its callee can land in different branches, and the combined tree hides the missing one.
