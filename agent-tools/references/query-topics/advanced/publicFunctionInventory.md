# `publicFunctionInventory`

List public functions with a known name prefix in one module directory; strict execution proves the full answer before returning a bounded presentation.

```json
{"request":{"type":"RUN","source":{"type":"ALL_DECLARATIONS","declaration_kinds":["FUNCTION"],"scope":{"type":"DIRECTORY","relative_directory_path":"services/orders","source_set_names":["main"]}},"steps":[{"type":"WHERE","predicate":{"type":"VISIBILITY","values":["PUBLIC"]}},{"type":"WHERE","predicate":{"type":"PRIMITIVE","field":"NAME","operator":"STARTS_WITH","value":"create"}}],"terminal_step":{"type":"EMIT","output":{"type":"SYMBOLS","fields":["NAME","LOCATION","SIGNATURE"]}},"execution_budget":{"max_results":50}}}
```
