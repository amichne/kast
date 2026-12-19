# `workspaceReferenceWalk`

Illustrative one-hop walk with explicit workspace expansion independent of the selected symbol scope.

```json
{"request":{"type":"RUN","source":{"type":"SYMBOL_REFS","symbol_refs":["exact:v5:AAAAAAAAAAAAAAAAAAAAAQ"]},"steps":[{"type":"WALK","relation":"REFERENCES","maximum_depth":1,"expansion_scope":{"type":"WORKSPACE"}}],"terminal_step":{"type":"EMIT","output":{"type":"TRAVERSAL_RECORDS"}},"retention":"RETAIN"}}
```
