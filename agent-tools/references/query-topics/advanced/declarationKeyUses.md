# `declarationKeyUses`

Find uses of one declaration by its key. A committed document can hold a key, because it has no location and never expires.

```json
{"request":{"type":"RUN","source":{"type":"DECLARATION_KEY","declaration_key":"v1:function:com.example.Orders.find:(kotlin/String)"},"steps":[{"type":"EXPAND_RELATION","relation":"REFERENCES"}],"terminal_step":{"type":"EMIT","output":{"type":"OCCURRENCES"}}}}
```
