# relations

Copy an issued exact reference instead of the non-issued example token. Return individual compiler-confirmed references.

```json
{"request":{"type":"RUN","source":{"type":"SYMBOL_REFS","symbol_refs":["exact:v5:NON_ISSUED_EXAMPLE_ONLY"]},"steps":[{"type":"EXPAND_RELATION","relation":"REFERENCES"}],"terminal_step":{"type":"EMIT","output":{"type":"OCCURRENCES"}},"execution_budget":{"max_results":50}}}
```

Accepted references: Issued exact symbols in SYMBOL_REFS.
Returned capabilities: Occurrences and source selectors.
Legal next actions: Read selected source. Keep the result with `retention=RETAIN`.

Canonical choices and defaults:
- `ExpandRelation.type`: choices: `["EXPAND_RELATION"]`, default: `"EXPAND_RELATION"`.
- `ExpandRelation.relation`: choices: `["REFERENCES","CALLERS","CALLEES","IMPLEMENTATIONS","INHERITORS","OVERRIDES","SUPERS","TYPE_USES"]`.
- `OccurrencesOutput.type`: choices: `["OCCURRENCES"]`, default: `"OCCURRENCES"`.

COMMON outputs: `SYMBOLS`, `OCCURRENCES`. TRACE accepts `SYMBOLS` only.

Read `../query-schema.json` for complete shapes and constraints.
