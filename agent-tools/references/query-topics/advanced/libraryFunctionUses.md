# `libraryFunctionUses`

Find workspace uses of every overload of one dependency function; select one overload first to separate them.

```json
{"request":{"type":"RUN","source":{"type":"SEARCH_LIBRARY","declaration_name":"listOfNotNull","package_name":"kotlin.collections"},"steps":[{"type":"EXPAND_RELATION","relation":"REFERENCES"}],"terminal_step":{"type":"EMIT","output":{"type":"OCCURRENCES"}}}}
```
