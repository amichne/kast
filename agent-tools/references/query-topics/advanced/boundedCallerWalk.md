# `boundedCallerWalk`

Trace callers for two hops with depth-bearing records. Replace the illustrative exact-ref placeholder with an issued ref.

```json
{"request":{"type":"RUN","source":{"type":"SYMBOL_REFS","symbol_refs":["<exact-ref-returned-by-Kast>"]},"steps":[{"type":"WALK","relation":"CALLERS","maximum_depth":2}],"terminal_step":{"type":"EMIT","output":{"type":"TRAVERSAL_RECORDS"}},"execution_budget":{"max_results":50}}}
```
