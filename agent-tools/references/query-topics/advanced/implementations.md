# `implementations`

Find distinct implementations of an exact declaration. Replace the illustrative exact-ref placeholder with an issued ref.

```json
{"request":{"type":"RUN","source":{"type":"SYMBOL_REFS","symbol_refs":["<exact-ref-returned-by-Kast>"]},"steps":[{"type":"EXPAND_RELATION","relation":"IMPLEMENTATIONS"},{"type":"DISTINCT_SYMBOLS"}],"terminal_step":{"type":"EMIT","output":{"type":"SYMBOLS","fields":["NAME","LOCATION","SIGNATURE"]}},"execution_budget":{"max_results":50}}}
```
