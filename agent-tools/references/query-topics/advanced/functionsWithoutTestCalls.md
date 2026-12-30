# `functionsWithoutTestCalls`

List the public functions that no test calls directly, in one document. The names of functions that Kotlin also calls without a source call stay out.

```json
{"request":{"type":"RUN","source":{"type":"ALL_DECLARATIONS","declaration_kinds":["FUNCTION"],"scope":{"type":"DIRECTORY","relative_directory_path":"services/orders","source_set_names":["main"]}},"steps":[{"type":"WHERE","predicate":{"type":"VISIBILITY","values":["PUBLIC"]}},{"type":"WHERE","predicate":{"type":"PRIMITIVE","field":"NAME","operator":"NOT_EQUALS","value":"toString"}},{"type":"WHERE","predicate":{"type":"PRIMITIVE","field":"NAME","operator":"NOT_EQUALS","value":"equals"}},{"type":"WHERE","predicate":{"type":"PRIMITIVE","field":"NAME","operator":"NOT_EQUALS","value":"hashCode"}},{"type":"WHERE","predicate":{"type":"NOT_CALLED_IN","expansion_scope":{"type":"SOURCE_DOMAIN","directory":"services/orders","source_sets":["test"],"source_policy":"PRODUCTION_AND_TEST","generated_sources":"INCLUDE"}}}],"retention":"RETAIN","terminal_step":{"type":"EMIT","output":{"type":"SYMBOLS","fields":["NAME","LOCATION","SIGNATURE"]}}}}
```
