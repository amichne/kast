# `resumeQuery`

Deliver already-produced output without semantic execution. No public action issues a query-output:v1 token today. Use READ_RESULT to read the remaining output.

```json
{"request":{"type":"RESUME","continuation":"query-output:v1:00000000-0000-0000-0000-000000000000","execution_budget":{"max_results":50}}}
```
