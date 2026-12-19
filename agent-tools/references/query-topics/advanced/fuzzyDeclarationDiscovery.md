# `fuzzyDeclarationDiscovery`

Opt into fuzzy simple-name discovery under a known directory, then select the returned exact declaration.

```json
{"request":{"type":"RUN","source":{"type":"SEARCH_DECLARATIONS","declaration_name":"OrderServ","name_match":"FUZZY","declaration_kinds":["CLASS","FUNCTION"],"scope":{"type":"DIRECTORY","relative_directory_path":"services/orders","source_set_names":["main"]}},"terminal_step":{"type":"EMIT","output":{"type":"SYMBOLS","fields":["NAME","LOCATION","SIGNATURE"]}},"execution_budget":{"max_results":20}}}
```
