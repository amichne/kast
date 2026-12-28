# `functionsWithoutTestCalls`

List the public functions that no test calls directly, in one document. The sub-query collects what the tests call and runs first.

```json
{"request":{"type":"RUN","source":{"type":"ALL_DECLARATIONS","declaration_kinds":["FUNCTION"],"scope":{"type":"DIRECTORY","relative_directory_path":"services/orders","source_set_names":["main"]}},"steps":[{"type":"WHERE","predicate":{"type":"VISIBILITY","values":["PUBLIC"]}},{"type":"JOIN","mode":{"type":"ANTI"},"right":{"type":"QUERY","source":{"type":"ALL_DECLARATIONS","declaration_kinds":["FUNCTION"],"scope":{"type":"DIRECTORY","relative_directory_path":"services/orders","source_set_names":["test"]}},"steps":[{"type":"EXPAND_RELATION","relation":"CALLEES"}]}}],"retention":"RETAIN","terminal_step":{"type":"EMIT","output":{"type":"SYMBOLS","fields":["NAME","LOCATION","SIGNATURE"]}}}}
```
