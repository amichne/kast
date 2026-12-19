# `scopedExactDeclaration`

Find a class by exact simple name in one package and source set, including its committed source context.

```json
{"request":{"type":"RUN","source":{"type":"SEARCH_DECLARATIONS","declaration_name":"OrderService","declaration_kinds":["CLASS"],"scope":{"type":"PACKAGE","package_name":"com.example.orders","include_subpackages":false,"source_set_names":["main"]}},"terminal_step":{"type":"EMIT","output":{"type":"SYMBOLS","fields":["NAME","LOCATION","SIGNATURE","SOURCE"]}},"execution_budget":{"max_results":20}}}
```
