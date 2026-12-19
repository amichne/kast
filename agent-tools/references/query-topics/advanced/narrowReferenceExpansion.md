# `narrowReferenceExpansion`

Illustrative exact reference with native expansion restricted to one imported source set and directory. Replace the handle with an issued current-basis reference; the directory restricts destinations, not seed selection.

```json
{"request":{"type":"RUN","source":{"type":"SYMBOL_REFS","symbol_refs":["exact:v5:AAAAAAAAAAAAAAAAAAAAAQ"]},"steps":[{"type":"EXPAND_RELATION","relation":"REFERENCES","expansion_scope":{"type":"SOURCE_DOMAIN","source_sets":["main"],"directory":"logging/src/main/kotlin/representation/fixture","include_subdirectories":false,"source_policy":"PRODUCTION_ONLY","generated_sources":"EXCLUDE"}}],"terminal_step":{"type":"EMIT","output":{"type":"OCCURRENCES"}},"retention":"RETAIN"}}
```
