# `scopedTextWord`

Find functions containing the indexed word launchd under app-server; inspect or traverse each exact returned ref.

```json
{"request":{"type":"RUN","source":{"type":"SEARCH_TEXT","word":"launchd","scope":{"type":"DIRECTORY","relative_directory_path":"app-server","source_set_names":["main"]},"declaration_kinds":["FUNCTION"]},"terminal_step":{"type":"EMIT","output":{"type":"SYMBOLS","fields":["NAME","LOCATION"]}},"execution_budget":{"max_results":10}}}
```
