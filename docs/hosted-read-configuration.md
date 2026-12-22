# Configure semantic reads and diagnose limits

Public query `RUN` defaults to `RUNNER_CONTROLLED`: no implicit semantic time or work limit.
Caller cancellation stops execution. An explicit `execution_budget.max_elapsed_ms` timeout includes hosted model capture and semantic execution.
The explicit `BOUNDED` mode retains configured defaults of 15,000 milliseconds and 2,000,000 work units.
Responses keep the defaults of 128 results per page and 49,152 bytes.
The elapsed allowance is a ceiling. It does not impose a wait. More work does not force a larger response.

The existing-IDE read path admits an immutable policy when its project service starts.
The CLI and provider admit their policies when their processes start.
[ReadLimits.kt](../kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/ReadLimits.kt) owns the defaults, ranges, and relationships between limits.
The installed `share/kast/configuration-schema.json` exposes the generated catalog.

Client exchange time must exceed host connection time. Both provider deadlines must exceed client exchange time.
Semantic and host query limits can be equal because hosted admission reserves completion time before it selects the semantic grant.

## Apply a setting

Every row below has an environment key `KAST_READ_<NAME>` and an IDE JVM property `kast.read.<name with lowercase words separated by dots>`. For example, the per-module source-root capacity can be set with `KAST_READ_MODEL_SOURCE_ROOTS_PER_MODULE=512` in the IDE launch environment, or this line in the IDE's custom VM options:

```text
-Dkast.read.model.source.roots.per.module=512
```

Restart the IDE to activate changed JVM settings. Explicit plugin reactivation also creates fresh project services; the native regression check uses this route. Editing settings during a query cannot change that query's admitted policy or its epoch authority. IDEA module counts include source-set modules and can exceed Gradle project counts. Module counts have no artificial capacity limit. Remove the obsolete `KAST_READ_MODEL_MODULES` setting and `kast.read.model.modules` JVM property; unknown reserved settings reject configuration.

CLI and provider settings accept environment values or literal assignments in the installation's selected `config/environment` file.
Preserve other assignments in that file.
To inspect the installed declaration for one setting, use:

```sh
jq '.parameters[] | select(.key == "KAST_READ_SEMANTIC_WORK")' \
  /absolute/installation/share/kast/configuration-schema.json
```

The catalog describes defaults and accepted sources. It does not establish the policy of a loaded service.
The public CLI does not expose a `config` command.
The developer task `:cli:generateConfigurationCatalogue` regenerates the catalog from its typed owners.

The IDE does not read the CLI installation file. Apply the corresponding IDE JVM properties or launch environment values.
The provider keeps its settings until the broker restarts. New CLI processes read the selected saved configuration.
The existing-IDE route admits configuration before it opens the socket.

JVM properties take precedence over the IDE environment. CLI precedence is command-line settings, process environment, saved workspace settings where supported, saved installation settings, then defaults. Shadowed supplied values are still validated. Unknown reserved keys, nondecimal numbers, zero, overflow and inconsistent paired limits reject configuration; they never silently fall back. Rejections expose parameter identities and finite conditions, without echoing raw values.

To select `BOUNDED` execution defaults explicitly, use these IDE JVM properties:

```text
-Dkast.read.semantic.millis=15000
-Dkast.read.semantic.work=2000000
```

The default transport deadlines already accommodate these values. The corresponding saved settings are:

```text
KAST_READ_SEMANTIC_MILLIS=15000
KAST_READ_SEMANTIC_WORK=2000000
```

If the host deadline is less than 15,000 milliseconds, also set a semantic deadline that fits it.
For example, `KAST_READ_HOST_QUERY_MILLIS=4000` needs `KAST_READ_SEMANTIC_MILLIS=4000` or less.
An inconsistent configuration rejects before semantic execution.

The Host needs its own JVM properties or launch environment. A CLI setting alone does not change the loaded IDE policy.
After a service restart, examine the admitted grant in a fresh response.

Use `KAST_READ_EXECUTION_MAX_MILLIS` and `KAST_READ_EXECUTION_MAX_WORK` to cap default and requested grants.
These operator ceilings do not set defaults. Each defaults to 2,147,483,646.
Keep `SEMANTIC_RESULTS` and `SEMANTIC_RETURNED_BYTES` unchanged when only execution capacity needs adjustment.

## Default values

All values are positive decimal integers, up to 2,147,483,646. Transport and process byte capacities have a minimum of 256 bytes. Counts, identities and protocol grammar remain distinct: these parameters tune operational capacities; they do not change compiler identity rules, canonical token formats, or OS socket-path constraints.

| Name (append to `KAST_READ_`) | Default | Unit |
|---|---:|---|
| `MODEL_CACHED_GRADLE_MODELS` | 8 | count |
| `MODEL_SOURCE_ROOTS_PER_MODULE` | 256 | count |
| `MODEL_CLASSPATH_ENTRIES_PER_MODULE` | 2,048 | count |
| `MODEL_IDENTITY_CHARACTERS` | 512 | characters |
| `MODEL_PATH_CHARACTERS` | 4,096 | characters |
| `MODEL_CLASSPATH_URL_CHARACTERS` | 8,192 | characters |
| `EPOCH_CACHED_GRADLE_MODELS` | 16 | count |
| `EPOCH_VFS_EVENTS` | 4,096 | count |
| `EPOCH_PATH_CHARACTERS` | 4,096 | characters |
| `EPOCH_PATH_BYTES` | 8,192 | bytes |
| `HOST_QUERY_MILLIS` | 30,000 | milliseconds |
| `SEMANTIC_MILLIS` | 15,000 | milliseconds |
| `SEMANTIC_WORK` | 2,000,000 | count |
| `SEMANTIC_RESULTS` | 128 | count |
| `SEMANTIC_RETURNED_BYTES` | 49,152 | bytes |
| `EXECUTION_MAX_MILLIS` | 2,147,483,646 | milliseconds |
| `EXECUTION_MAX_WORK` | 2,147,483,646 | count |
| `EXECUTION_MAX_RESULTS` | 2,147,483,646 | count |
| `EXECUTION_MAX_RETURNED_BYTES` | 2,147,483,646 | bytes |
| `QUERY_CHECKPOINT_BYTES` | 33,554,432 | bytes |
| `QUERY_CONTINUATION_ENTRIES` | 64 | count |
| `QUERY_CONTINUATION_BYTES` | 134,217,728 | bytes |
| `QUERY_CONTINUATION_TTL_MILLIS` | 600,000 | milliseconds |
| `DISCOVERY_NAMES` | 10,000 | count |
| `DISCOVERY_CANDIDATES` | 10,000 | count |
| `RELATION_CANDIDATES` | 10,000 | count |
| `SOURCE_ENTITY_WORK` | 10,000 | count |
| `SOURCE_CONTINUATIONS` | 1,024 | count |
| `SOURCE_ENTITIES` | 128 | count |
| `SOURCE_RETURNED_BYTES` | 49,152 | bytes |
| `TRAVERSAL_DEPTH` | 16 | count |
| `TRAVERSAL_FRONTIER` | 128 | count |
| `HOST_REQUEST_BYTES` | 2,147,483,646 | bytes |
| `HOST_RESPONSE_BYTES` | 2,147,483,646 | bytes |
| `HOST_DESCRIPTOR_BYTES` | 16,384 | bytes |
| `HOST_ACCEPT_BACKLOG` | 64 | count |
| `HOST_CONNECTIONS` | 16 | count |
| `HOST_CONNECTION_MILLIS` | 31,000 | milliseconds |
| `CLIENT_EXCHANGE_MILLIS` | 32,000 | milliseconds |
| `HOST_FILE_CHARACTERS` | 262,144 | characters |
| `HOST_CLASS_CANDIDATES` | 32 | count |
| `DIAGNOSTIC_SCOPE_FILES` | 256 | count |
| `DIAGNOSTIC_SCOPE_WORK` | 20,000 | count |
| `DIAGNOSTIC_SCOPE_MILLIS` | 2,000 | milliseconds |
| `DIAGNOSTIC_COUNT` | 1,000,000,000 | count |
| `DIAGNOSTIC_FAILURES` | 16 | count |
| `DIAGNOSTIC_FRAMES` | 8 | count |
| `DIAGNOSTIC_TEXT_CHARACTERS` | 256 | characters |
| `PROVIDER_OUTPUT_BYTES` | 2,147,483,646 | bytes |
| `PROVIDER_INVOCATION_MILLIS` | 1,080,000 | milliseconds |
| `PROVIDER_GRAPH_INVOCATION_MILLIS` | 1,260,000 | milliseconds |
| `PROCESS_INPUT_BYTES` | 2,147,483,646 | bytes |
| `PROCESS_OUTPUT_BYTES` | 2,147,483,646 | bytes |
| `PROCESS_TIMEOUT_MILLIS` | 1,260,000 | milliseconds |

## Read the evidence

The IDE's `idea.log` receives a `kast_semantic_read` JSON record by default after each admitted request drains, including rejected requests. No diagnostic enable switch is required. Each record includes the host/epoch correlation when available, stage durations, remaining outer deadline at semantic entry, bounded counters, exact native termination reasons, the final hosted outcome, and effective limit values with their sources. Early endpoint/transport failures emit `kast_hosted` records with a stage and closed failure code.

### Reader capacity

A read that holds its reader for 10 seconds emits a `kast_reader_hold` record. The
read reports again each time the hold doubles, and stops when it ends. The record
gives the `readId`, the `stage`, the `heldMillis` and the number of `waitingReads`.

A rejected reply with the reason `READER_WAIT_EXPIRED` names the reads that held
the readers under `detail.holders`. Search the log for a `kast_reader_hold` record
with the same `readId` to find the read that caused the wait.

### Callback storage

Callback proof retention records up to six bounded gauges in `kast_semantic_read`.
`CALLBACK_PROOF_BYTE_ALLOWANCE`, `CALLBACK_PROOF_RETAINED_BYTES` and
`CALLBACK_PROOF_REQUIRED_BYTES` describe the latest actual retention attempt:
the admitted allowance, admitted storage after the decision, and storage required
by that attempted addition. A rejected addition leaves admitted storage unchanged.
Required accounting saturates at `Long.MAX_VALUE` if addition would overflow.
The three `CALLBACK_PROOF_BYTE_REJECTION_*` gauges (`ALLOWANCE`, `RETAINED_BYTES`,
`REQUIRED_BYTES`) preserve one coherent latest byte-rejected attempt even if a
later attempt succeeds with a smaller allowance. They describe that rejecting
ledger, not the ledger making the latest successful attempt.

`CALLBACK_PROOF_RETENTION_ADMITTED`, `CALLBACK_PROOF_RETENTION_RESULT_REJECTED`
and `CALLBACK_PROOF_RETENTION_BYTE_REJECTED` count the actual admission decisions.
Result capacity is checked first; a result rejection does not also count as a byte
rejection. Independent ledgers are not summed. These bytes are conservative
accounting for detached callback evidence, not measured heap use or encoded
response bytes. The final response has its own encoded-byte guard. Public query
results retain the finite callback cause, scan state and obligations; these numeric
receipts belong to the diagnostic log, not the public semantic result.

### Freshness and discovery

When retained results or continuations become unavailable, inspect
`kast_project_read_epoch` records with the same `host`. A `MOVED` outcome names
the changed signals: `PSI`, `VFS`, `WORKSPACE_MODEL`, `ROOT_MODEL`, `INDEXING`,
`PROJECT_ROOT`, `GRADLE_ROOT`, or `IMPORT_STATE`. These are differences between
successful native samples, not a count of admitted query epochs. `REJECTED`
preserves the finite observation failure; `RECOVERED` means observation resumed
with the last proven signals unchanged. Repeated unchanged samples and identical
rejections are silent. Records contain no paths, source text or raw counters.
After epoch movement, rerun the original query to acquire current handles.

A write can interrupt a freshness check before it observes the project. Kast repeats
that check and counts it under `EPOCH_READ_PREEMPTIONS`. An interrupted check is not
a moved epoch. After a check observes a real change, the whole read is rejected with
that reason.

Declaration inventory records `DISCOVERY_PARTITIONS_OBSERVED` and
`DISCOVERY_PARTITIONS_ACCEPTED`. Its termination labels distinguish an absent,
invalid, noncanonical or wrong-kind partition, exhausted partition capacity,
and unavailable source. These explain a public `partition-unavailable` or
`provider-failure` without weakening its incomplete coverage.

### Failures and completion

Unexpected native exceptions retain only the exception class and bounded Kast adapter class/method/line frames. Exception messages, causes, source payloads, file paths and opaque references are excluded. Counter and exception collection capacities are configurable too. A hosted `completed` outcome means execution returned; inspect the canonical response and termination reasons for semantic completeness. For example, `NAME_CAP` and `CANDIDATE_CAP` can both produce public `work-limit-reached`, while the log preserves the actual cause.

`CONFIGURATION_REJECTED` precedes semantic execution. `TIME_LIMIT`, `WORK_LIMIT`, `RESULT_LIMIT` and `BYTE_LIMIT` identify different exhausted resources in bounded execution. `LIBRARY_POLICY_EXCLUSION` records an intentionally excluded library target; unresolved project targets still qualify coverage.

The [semantic reproduction review](reviews/hosted-semantic-reproduction.md) retains baseline findings and subsequent fixes separately.

## Deadline admission and search ordering

In `BOUNDED` mode, the host deadline covers admission, model capture, semantic evaluation, freshness
revalidation and detachment. Its default is 30,000 ms. Semantic work has a
15,000 ms default. Caller allowances can raise that default within the operator and
host limits. At semantic entry, the host subtracts elapsed request time.
It reserves the smaller of 250 ms or one eighth of the host limit for completion.
The reserve is at least 1 ms. Semantic and diagnostic-scope allowances are each capped by the
remaining time after that reserve. A nonpositive allowance rejects before the
evaluator runs. Configured equal limits remain supported through this runtime
refinement.

The hard timer still cancels and drains work that overruns.
Cooperative compiler work does not promise a response within the completion reserve.

Schema-4 `kast_semantic_read` receipts retain configured limits and an explicit
`semanticBudget`: `not-admitted`, `admitted` with remaining host time, reserve and
effective allowances, or `exhausted`. Semantic qualification and host rejection
remain distinct outcomes.

Project-only fuzzy declaration reads and `ALL` select scoped Kotlin files before
PSI enumeration. Declaration-kind constraints select eligible indexes or PSI
families before candidate capacity; exact names retain direct short-name indexes.
Mixed-family queries use one symbol pass. Package checks run after file-index
callbacks and before collecting declarations; excluded containers are still
traversed for eligible members. Library-inclusive fuzzy and filename reads retain
their contributor path. Returned byte/work/time qualifications remain explicit.

## Compact references and encoded response limits

Hosted exact and candidate references normally return `exact:v4:<digest>` and
`candidate:v4:<digest>` handles (73 and 77 ASCII characters). Pass them back
unchanged. The project host looks up the full token and performs the existing
authority and freshness checks. Source snapshot and continuation tokens retain
their existing formats.

The table is limited by `KAST_READ_HOST_REFERENCE_ENTRIES` (16,384) and
`KAST_READ_HOST_REFERENCE_BYTES` (33,554,432 UTF-8 bytes). Entries survive repeated
reads of the same epoch; an admitted epoch change or project disposal clears
them. Unknown handles fail as stale. Capacity keeps a valid inline token and
records `REFERENCE_INLINE_CAPACITY`, without evicting current-epoch handles.
Bounded counters also record handle issuance, restoration and rejection; logs
never contain the reference text.

The final query response guard measures actual encoded bytes. Oversized positive
results retain a partial prefix, the original proven minimum, every item
failure, and existing limitations plus `BYTE_LIMIT_REACHED`. If the mandatory
evidence cannot fit, the response stays rejected.

Query continuations retain detached pipeline state and encoded-output suffixes in bounded project-owned stores. Each store applies the continuation entry, byte, and TTL limits. A checkpoint must fit `QUERY_CHECKPOINT_BYTES`, which cannot exceed `QUERY_CONTINUATION_BYTES`. Epoch movement and project disposal clear retained state; expired or evicted handles return `continuation-unavailable`. Returned-byte authority covers final items and failures, independently of bounded child-read bytes.

## Per-call execution budgets

Public `query_symbols` accepts an optional `execution_budget` object inside `request`.
Its fields are `max_elapsed_ms`, `max_work_units`, `max_results`, and `max_returned_bytes`.
Default `RUNNER_CONTROLLED` queries accept an optional exact `max_elapsed_ms` timeout and output grants, but reject `max_work_units`.
They bypass configured semantic work, host query time, traversal depth and frontier limits; cancellation and proof obligations remain enforced.
Output pages, retention, configuration admission and workspace preparation retain their separate constraints.
The `READ_SOURCE` action uses the source profile and its separate work and entity defaults.

```json
{
  "execution_mode": "BOUNDED",
  "execution_budget": {
    "max_elapsed_ms": 15000,
    "max_work_units": 2000000
  }
}
```

### Grant admission

This fragment explicitly selects query execution defaults. Response defaults remain unchanged.
Supplied numbers must be positive integers. In `BOUNDED` mode, omitted controls select configured
defaults. Intent tools also normalize null controls to defaults. The IDE admits each dimension against the corresponding
`KAST_READ_EXECUTION_MAX_*` operator ceiling and applicable transport capacity.

These ceilings and transport byte capacities default to 2,147,483,646, leaving
one unit of headroom for signed JVM count APIs and overflow probes. A caller's
512 KiB or 1.5 MiB byte grant therefore requires no transport overrides. The
49,152-byte semantic/source defaults still apply when the caller omits a grant.

Explicitly lowered transport capacities still clamp grants and reject oversized
frames. The broker also uses the representation ceiling for semantic messages,
process I/O and client messages; tool payloads reserve 4,096 bytes within it for
the existing RPC envelope. This ceiling is not a promise that a near-ceiling
payload fits available memory. Result paging, retention quotas, schema admission,
concurrency and bounded hosted deadlines still apply. In `BOUNDED` mode, raising a caller allowance cannot extend the configured host or client
deadline. The admitted time excludes already elapsed model work and reserves
publication headroom.

A supplied byte allowance must hold at least the serialized canonical schema and
operation identity. The host rejects smaller allowances before semantic dispatch.
This necessary bound is derived by the wire owner; passing it does not promise that
the response body, report, or continuation will fit. Final encoding still measures
the complete envelope and returns its existing finite outcome when publication cannot fit.

### Result units and output recovery

Read result metadata reports the selected default or caller value, operator
ceiling, effective value, and finite clamping reasons. Relation work units are examined
semantic relation items; cheap exclusions and replay verification are bounded by
the provider's candidate and elapsed limits. Result units are occurrence facts,
so two distinct call sites remain two results. A page-result allowance does not
change relationship or scope semantics. Byte fitting measures the complete
canonical response, including this metadata and any cursor.


Public query RUN requires complete execution. Public RESUME accepts only issued
`query-output:v1` tokens and presents already-produced output; an optional page
budget changes its presentation allowance, never the original semantic grant.
Internal pipeline checkpoints are not admitted public RESUME tokens. READ_RESULT
uses one immutable retained result with independent row and evidence cursors,
without running semantic providers. Storage capacity and expiry retain their
operator limits.

Query result units are emitted symbol, occurrence, or traversal
record rows; work units include candidate refinement and child relation or walk
reads. Output replay preserves the original query identity and evidence and does
not renew retention expiry. A lost output suffix or unavailable checkpoint remains
an explicit delivery blocker; a tokenless partial prefix is not a complete answer.

### Source continuation lifetime

Source entity continuations remain owned by the original project. `SOURCE_CONTINUATIONS` bounds entries, `SOURCE_CONTINUATION_BYTES` bounds charged retention (default 32 MiB), and `SOURCE_CONTINUATION_TTL_MILLIS` bounds original token age (default ten minutes). The byte charge conservatively includes detached identity text, scope constraints, and object/container overhead; it is not a heap measurement.

The store retains no source text or PSI. Replay and deduplication preserve the original creation time. Each output page also requires every referenced dependency to remain within its original age bound, so a younger page cannot extend an older cursor's validity.

An active claim preserves physical storage until release. It does not permit fresh admission or publication after expiry. Expired or evicted tokens are rejected; reacquire a source selection and start a fresh read. A checkpoint that cannot fit is rejected before issuance.

Source result units are structural entities. Native source work units are visited PSI elements, checked before another unit starts; setup time and final-unit overruns remain charged. The query walk consumes relation records and attenuates each one-hop read under its aggregate work and time grant. Its semantic depth and strategy remain fixed across internal semantic checkpoints. The source output cap and query's final encoded-byte guard measure their respective responses.
