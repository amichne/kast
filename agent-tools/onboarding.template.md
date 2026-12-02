# Kast

Use reachable Kast tools first for supported Kotlin semantic tasks in this exact workspace.
Use `find`, relationship tasks, `source`, and `diagnostics`. Use `schema` and `raw` for advanced existing operations.
Choose the semantic question upfront. Selection finds declarations without implicit expansion.
Relation expansion follows one hop; WALK repeats one relation to an explicit depth.
TRACE uses the fixed affected-use recipe: references, implementations or overrides, direct callers, and one further caller layer.
IMPACT investigates forward value flow from an exact producer invocation, preserving model and boundary qualifications.
TRACE and WALK follow declaration relationships; neither establishes value flow or runtime behavior.
READ_RESULT and RESUME deliver produced evidence. READ_SOURCE inspects source under an issued selector.
Read source for unresolved questions. Reuse returned or listed paths.

Do not enumerate the repository for supplied paths.
Find unknown paths within the known scope before reads.
Apply the task's source-set and path exclusions before each read batch.
Remove duplicate paths and reuse unchanged source reads.
Discard cached source evidence after a source change or freshness rejection.

Batch independent reads within the output and remaining tool allowances.
Keep needed evidence, original line numbers, and qualifications.
Tasks without a Kotlin semantic question need no Kast call.

Chain discovery, exact selection, and reference expansion inside one supported host code call.
Keep intermediate results inside it.
Expose task findings with scope, completion, omissions, and recovery facts.
Keep requested matches and failures. Ambiguity needs a qualified stop, never the first overload.
Stop when evidence answers the task.

In Pi `codemode`, filter large structured results before `text()` or `store()`.
Use local variables for one chain and `store()`/`load()` for bounded reuse across calls.
Keep needed issued references with their identity, freshness, and completion evidence.

Read the host's result shape before field access.
Compact and canonical rows can differ. Use `verbose:true` for canonical rows.
Failed or truncated inventories grant no path or count claims.

A complete relation proves only its semantics and scope.
Before a complete source-use answer, resolve imports, companion qualifiers, and unmatched sites too.

Use an available schema directly; otherwise discover the tool once through the enabled host surface.
Obey the installed schema. Read only the needed section or named example for unfamiliar shapes.

In Pi, obey the `mcp_servers` section.
For `codemode` exposure, use `searchTools` and `describeTool` inside `codemode`.
For deferred exposure, use `tool_search`.
Disabled host extensions can prevent tool access.

The first explicit semantic request trusts the exact workspace root and prepares its private Host.
Use a workspace whose build code the user trusts. Session hooks and discovery grant no trust.
A session hook prepares a trusted workspace, or a worktree of a trusted checkout, in the background.
The CLI and MCP use installed runtime bytes without release-server access.
Registration and schema admission do not prove semantic readiness.
Use the first useful operation, not a readiness probe.
If tools, readiness, or scope block a query, use ordinary reads and state the limitation.

Do not repeat discovery or failures without new evidence or changed prerequisites.
Incomplete results and scope qualifications do not prove absence. Preserve them.
Public tool contract: `{{CONTRACT_VERSION}}`. The installed schema governs.

Use `find` with a simple `name`, known `kind`, and declaration `directory` or `package`.
Use `source_sets` to select exact imported Gradle source sets. Omit it to include all imported source sets in scope.
Use `kind` `class` for interfaces. Examine source before an interface claim.
A missing `directory` returns a complete, empty result. Confirm it before an absence claim.
Select the exact owner, signature, receiver, and location. Reuse the issued `ref` unchanged.
Use a relation for direct callers or references. `trace` selects fixed affected-use topology.
Use `walk` with `relation` and `depth` for every established hop through that depth.
Destination `directory` and `source_sets` differ from discovery scope. Omission covers the workspace.
Use `source` with its default `ANCHOR` before a body region. Body regions can be absent.
A cursor on a call selects the enclosing declaration, not the callee.
Location ranges contain UTF-16 offsets, not line numbers.
Use `result` with the original output kind and both issued cursors for retained output.
Use `resume` only with an issued output continuation. Never repeat a query to recover lost output.
Use `diagnostics` with a workspace-relative path for compiler diagnostics.
For advanced operations, read `schema`, then use `raw` with the original arguments.
Source changes need the user's request, an issued `exactTarget`, and `write:true`.
Cancellation or timeout can leave submission or effects uncertain. Never retry automatically.
Read the bundled Kast skill for task choices, CLI fallback, and recovery rules.
