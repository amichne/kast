# declarations

Find an interface by its simple name and Kotlin package. Interfaces use the CLASS declaration family.

```json
{"request":{"type":"RUN","source":{"type":"SEARCH_DECLARATIONS","declaration_name":"OrderRepository","declaration_kinds":["CLASS"],"scope":{"type":"PACKAGE","package_name":"com.example.orders","include_subpackages":false,"source_set_names":["main"]}},"terminal_step":{"type":"EMIT","output":{"type":"SYMBOLS","fields":["NAME","LOCATION","SIGNATURE"]}},"execution_budget":{"max_results":20}}}
```

Accepted references: None.
Returned capabilities: Exact symbols.
Legal next actions: Select the exact owner, file, and signature. Read exact-selection.md.

Canonical choices and defaults:
- `SearchSource.type`: choices: `["SEARCH_DECLARATIONS"]`, default: `"SEARCH_DECLARATIONS"`.
- `SearchSource.name_match`: choices: `["EXACT","FUZZY",null]`.
- `SearchSource.local_declarations`: choices: `["EXCLUDE","INCLUDE",null]`.
- `SearchSource.declaration_kinds`: choices: `["CLASS","ENUM_ENTRY","FUNCTION","PROPERTY","TYPE_ALIAS"]`.
- `SymbolsOutput.type`: choices: `["SYMBOLS"]`, default: `"SYMBOLS"`.
- `SymbolsOutput.fields`: choices: `["NAME","LOCATION","SIGNATURE","SOURCE"]`.

COMMON outputs: `SYMBOLS`, `OCCURRENCES`. TRACE accepts `SYMBOLS` only.

Read `../query-schema.json` for complete shapes and constraints.
