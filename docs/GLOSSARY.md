# Kast glossary

Generated from `docs/glossary.json`. Edit the JSON source.

Kast repository documentation and agent instructions.
These terms are canonical for repository prose. Independent reader review remains absent. Runtime contracts, identifiers, and attributed quotations keep their exact spelling.

The JSON source also records each term's scope, reason, and source meaning.

## Terms

### dependency sharing

A creation-time workspace policy that selects private or shared Gradle state. SHARED also requests index seeding for a new workspace container.

Example: KAST_WORKSPACE_DEPENDENCY_SHARING=SHARED selects the Kast-owned shared Gradle home when GRADLE_USER_HOME is absent.
Keep distinct: Dependency sharing does not share live IDE index storage or convert existing containers. PRIVATE can still select an external Gradle home without requesting index seeding.

Source evidence:

- [`Revision 9, Phase 1 implementation decisions: dependency sharing`](https://ampcode.com/artifacts/design-opt-in-index-seeding-with-a-shared-gradle-home-c64caf61-e5ae-40e0-922f-4b4092cc4c49), checked 2026-11-14.
- `kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/configuration/WorkspaceDependencySharing.kt`: `WorkspaceDependencySharing`.
- `kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/ContainerStore.kt`: `ContainerStore`.

### index seeding

A step that copies compatible IDE index storage into a new workspace container or a rebuilt generation. The storage comes from a stopped Host or a saved snapshot. The Host still validates its project before semantic readiness.

Example: A SHARED workspace creation records SEEDED with its donor container ID after a copy-on-write clone completes. While every Host runs, it records SNAPSHOT_SEEDED with the container that saved the snapshot. A generation rebuilt after an upgrade records its own container ID.
Keep distinct: An index seed is copied initial state, not shared live storage, a search seed declaration, or proof of freshness. A snapshot can be older than its donor's current storage.

Source evidence:

- [`Revision 9, Phase 1 implementation decisions: donor admission and clone outcomes`](https://ampcode.com/artifacts/design-opt-in-index-seeding-with-a-shared-gradle-home-c64caf61-e5ae-40e0-922f-4b4092cc4c49), checked 2026-11-14.
- `kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/WorkspaceSeeding.kt`: `seedWorkspace`.
- `kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/WorkspaceSeeding.kt`: `seedGeneration`.
- `kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/WorkspaceSeedSnapshot.kt`: `WorkspaceSeedSnapshots`.
- `kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/WorkspaceSeedClone.kt`: `cloneWorkspaceSystem`.
- `kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/WorkspaceSeedCopy.kt`: `copyWorkspaceSystem`.

### idle shutdown

A managed Host stop after a configured period, 30 minutes by default, without admitted requests or observed native work. It uses the existing settlement and normal exit path.

Example: KAST_HOST_IDLE_SHUTDOWN=60 selects idle shutdown after 60 minutes; off disables it.
Keep distinct: Idle shutdown ends a Host lifetime, not a client session, trust grant, or installation. An explicit stop does not depend on the idle clock.

Source evidence:

- [`HostIdleShutdown`](https://github.com/amichne/kast/blob/ba7bddc2eb89752d04e532e9aea8eef36ec9b515/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/configuration/HostIdleShutdown.kt), checked 2026-11-14.
- `kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/configuration/HostIdleShutdown.kt`: `HostIdleShutdown`.
- `kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/HostIdleShutdownMonitor.kt`: `HostIdleShutdownMonitor`.

### Host exit record

A private host-exit.json record that identifies a managed Host's settled stop and requested exit. It preserves the reason, index state, Host lifetime, and schema version.

Example: An idle stop writes reason IDLE; an explicit settled stop writes SETTLED. Control deletes the record before the next launch.
Keep distinct: The record does not prove completed process exit or flushed indexes. It is retracted when admission resumes and is not an index snapshot.

Source evidence:

- [`HostExitRecord`](https://github.com/amichne/kast/blob/ba7bddc2eb89752d04e532e9aea8eef36ec9b515/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/HostExitRecord.kt), checked 2026-11-14.
- `kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/HostExitRecord.kt`: `HostExitRecord`.
- `kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/lifecycle/HostExitRecords.kt`: `HostExitRecords`.

### workspace container

An internal workspace record with an exact-root trust grant and private Host profile. New containers share the Kast-owned Gradle home by default. Records can share verified runtime bytes.

Example: The first explicit semantic request creates the record for its exact workspace root; no public container command is required.
Keep distinct: This is process and profile separation, not an OS sandbox or a Kotlin declaration container.

Source evidence:

- [`AdmittedContainer`](https://github.com/amichne/kast/blob/7d23a60dcba1afb5f8556fae0f7c0be8d6715d63/distribution/cli/src/main/kotlin/io/github/amichne/kast/distribution/cli/ContainerModel.kt), checked 2026-11-11.
- `kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/ContainerModel.kt`: `AdmittedContainer`.
- `kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/ContainerStore.kt`: `ContainerStore`.

### declaration

A named Kotlin code element, such as a class, function, property, or type alias.

Example: `submitOrder` names a function declaration.
Keep distinct: A reference points to a declaration. It is not another declaration.

Source evidence:

- [`CompilerSymbolKind`](https://github.com/amichne/kast/blob/52b5599de559d9b82f990bbd16b882762dbdf402/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/exact/SymbolSelector.kt), checked 2026-10-15.
- `kotlin/engine/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/exact/SymbolSelector.kt`: `CompilerSymbolKind`.

### diagnostic

A compiler finding. It gives a severity, message, source location, and the identity of the admitted read.

Example: A diagnostic can report an unresolved Kotlin reference.
Keep distinct: A diagnostic describes a source issue. It does not establish that a project build passed.

Source evidence:

- [`DiagnosticFact`](https://github.com/amichne/kast/blob/52b5599de559d9b82f990bbd16b882762dbdf402/diagnostic/contract/src/main/kotlin/io/github/amichne/kast/diagnostic/contract/DiagnosticFact.kt), checked 2026-10-15.
- `kotlin/engine/diagnostic/contract/src/main/kotlin/io/github/amichne/kast/diagnostic/contract/DiagnosticFact.kt`: `DiagnosticFact`.

### Control

The part of Kast that provides the native command, coordinator, and agent adapters.

Example: `kast upgrade --channel preview` selects a complete product containing exact Control and Host components.
Keep distinct: Host supplies the IDEA plugin and semantic runtime. A product record selects both components; users do not mix them independently.

Source evidence:

- [`Recorded release pair and compatibility`](https://github.com/amichne/kast/blob/52b5599de559d9b82f990bbd16b882762dbdf402/docs/public/reference/compatibility.mdx), checked 2026-10-15.
- `control-go/cmd/kast/main.go`: `main`.

### Host

The part of Kast that provides the IntelliJ IDEA plugin and semantic runtime.

Example: The first explicit semantic request prepares a private Host for the exact workspace.
Keep distinct: Control supplies the command and agent adapters. Host runs inside IDEA.

Source evidence:

- [`HostedEndpointService`](https://github.com/amichne/kast/blob/52b5599de559d9b82f990bbd16b882762dbdf402/runtime/hosted/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEndpointService.kt), checked 2026-10-15.
- `kotlin/host/intellij/src/main/kotlin/io/github/amichne/kast/runtime/hosted/HostedEndpointService.kt`: `HostedEndpointService`.

### reference step

The clock-independent unit of Host work. A scale gives each counted native operation a fixed price in steps, and the work of a command is the sum of count times price.

Example: mise run host-work measure reports the reference steps of kast affected for a fixed edit.
Keep distinct: A reference step is a measurement unit for contributors. It is not a unit of the SEMANTIC_WORK budget, which limits one read, and it is not clock time.

Source evidence:

- [`Read the evidence`](https://github.com/amichne/kast/blob/67f5df8a9477eed6c75bc8d2ed023ed13843a82b/docs/hosted-read-configuration.md), checked 2026-12-28.
- `experiments/host-work/scale.py`: `read_work`.
- `experiments/host-work/scale.json`: `prices`.

### workspace root

The canonical root of the exact repository or worktree that Kast admits for a call.

Example: A query belongs to one repository or worktree root.
Keep distinct: A second worktree has a different root, even when both contain the same commit.

Source evidence:

- [`SemanticReadAuthority`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/SemanticReadAuthority.kt), checked 2026-10-13.
- `kotlin/engine/workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/SemanticReadAuthority.kt`: `SemanticReadAuthority`.

### exact reference

An opaque handle that Kast issues for one exact declaration. Reuse needs a check of the current identity.

Example: A discovered function supplies a `ref` for a later `SYMBOL_REFS` query.
Keep distinct: A retained result reference identifies a stored result rather than one declaration.

Source evidence:

- [`SymbolSelector`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/exact/SymbolSelector.kt), checked 2026-10-13.
- `kotlin/engine/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/exact/SymbolSelector.kt`: `SymbolSelector`.

### canonical identity

The identity that Kast has proved for a declaration. Display names or opaque reference strings alone cannot prove that two symbols are the same.

Example: Two joined rows can identify the same declaration through different opaque references.
Keep distinct: Two functions with the same display name can have different owners and identities.

Source evidence:

- [`SymbolSelector`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/exact/SymbolSelector.kt), checked 2026-10-13.
- `kotlin/engine/symbol/contract/src/main/kotlin/io/github/amichne/kast/symbol/contract/exact/SymbolSelector.kt`: `SymbolSelector`.

### semantic basis

Where a call's evidence came from: published workspace state or live IDEA read state. This record grants no right to run a call.

Example: Live evidence records the IDEA host, epoch, and content view for a read.
Keep distinct: A provenance record does not itself grant permission to run a query.

Source evidence:

- [`EvidenceEnvelope`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/kernel/src/main/kotlin/io/github/amichne/kast/kernel/EvidenceEnvelope.kt), checked 2026-10-13.
- `kotlin/engine/evidence/read/src/main/kotlin/io/github/amichne/kast/kernel/EvidenceEnvelope.kt`: `EvidenceEnvelope`.

### read epoch

An opaque version of an IDEA project's admitted read state. Equal values do not replace current source or compiler checks.

Example: A retained query result uses the state admitted for its original read.
Keep distinct: The same epoch does not replace a source-content or compiler identity examination.

Source evidence:

- [`ProjectReadEpoch`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/ProjectReadEpoch.kt), checked 2026-10-13.
- `kotlin/engine/workspace/contract/src/main/kotlin/io/github/amichne/kast/workspace/contract/epoch/ProjectReadEpoch.kt`: `ProjectReadEpoch`.

### discovery scope

The source filters used to find seed declarations. They do not restrict later relationship destinations.

Example: A declaration lookup searches `main` sources beneath `query/contract`.
Keep distinct: A workspace relationship search can reach declarations outside that seed scope.

Source evidence:

- [`PublicToolDiscoveryDocuments`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/app-server/src/main/kotlin/io/github/amichne/kast/appserver/query/PublicToolDiscoveryDocuments.kt), checked 2026-10-13.
- `kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/query/PublicToolDiscoveryDocuments.kt`: `PublicToolDiscoveryDocuments`.

### expansion scope

The domain that Kast searches for native relationships. Kast selects it before the scan. A later row filter cannot reduce that search work.

Example: `SOURCE_DOMAIN` restricts native relation destinations before enumeration.
Keep distinct: A later `WHERE` removes rows after native enumeration.

Source evidence:

- [`PublicToolExpansionScopeMapping`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/app-server/src/main/kotlin/io/github/amichne/kast/appserver/query/PublicToolExpansionScopeMapping.kt), checked 2026-10-13.
- `kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator/query/PublicToolExpansionScopeMapping.kt`: `PublicToolExpansionScopeMapping`.

Rejected forms:

- `relation-production-only`: Replacement. The flag name contradicted its value, or two flags selected one choice. Public contract 24 names each flag by the axis it selects, with no alias for the old name.
- `relation-exclude-generated`: Replacement. The flag name contradicted its value, or two flags selected one choice. Public contract 24 names each flag by the axis it selects, with no alias for the old name.
- `impl-production-only`: Replacement. The flag name contradicted its value, or two flags selected one choice. Public contract 24 names each flag by the axis it selects, with no alias for the old name.
- `impl-tests-only`: Replacement. The flag name contradicted its value, or two flags selected one choice. Public contract 24 names each flag by the axis it selects, with no alias for the old name.
- `site-production-only`: Replacement. The flag name contradicted its value, or two flags selected one choice. Public contract 24 names each flag by the axis it selects, with no alias for the old name.
- `site-tests-only`: Replacement. The flag name contradicted its value, or two flags selected one choice. Public contract 24 names each flag by the axis it selects, with no alias for the old name.

### complete coverage

A finished scan of the declared supported scope and requested traversal extent. This fact alone does not prove semantic completion.

Example: An exhaustive caller read covers the declared source domain.
Keep distinct: A complete enumeration does not alone discharge callback activation obligations.

Source evidence:

- [`QueryExecution`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/query/contract/src/main/kotlin/io/github/amichne/kast/query/contract/QueryExecution.kt), checked 2026-10-13.
- `kotlin/engine/query/contract/src/main/kotlin/io/github/amichne/kast/query/contract/QueryExecution.kt`: `QueryExecution`.

### partial coverage

Evidence of a proved minimum, with stated limits or work still to do. An empty result with this status does not prove absence.

Example: A stopped search reports its known rows and the unfinished work.
Keep distinct: An empty completed search can establish absence in its declared scope.

Source evidence:

- [`QueryExecution`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/query/contract/src/main/kotlin/io/github/amichne/kast/query/contract/QueryExecution.kt), checked 2026-10-13.
- `kotlin/engine/query/contract/src/main/kotlin/io/github/amichne/kast/query/contract/QueryExecution.kt`: `QueryExecution`.

Rejected forms:

- `qualified coverage`: Replacement. The next release renames the public outcome qualified to partial in CLI, wire and document values, with no alias for the old name.
- `time-limit-reached`: Replacement. One concept had several spellings. Public contract 24 spells each limit and readiness value once, in SCREAMING_SNAKE.
- `work-limit-reached`: Replacement. One concept had several spellings. Public contract 24 spells each limit and readiness value once, in SCREAMING_SNAKE.
- `workspace-not-ready`: Replacement. One concept had several spellings. Public contract 24 spells each limit and readiness value once, in SCREAMING_SNAKE.
- `retention-capacity-exceeded`: Replacement. One concept had several spellings. Public contract 24 spells each limit and readiness value once, in SCREAMING_SNAKE.

### known minimum

The proved count of logical final output. It includes rows already sent. It does not count pages left or provider candidates before filters.

Example: A preview of two rows can belong to a result with five established final rows.
Keep distinct: An unfiltered discovery candidate count is a different measure.

Source evidence:

- [`responses`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/docs/public/reference/responses.mdx), checked 2026-10-13.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryRunQualification.kt`: `QueryKnownMinimum`.

### completeness

The summary that `kast recipe collect` and the answers built on it print beside the rows they read: a state, the gaps that keep the answer from proving every row, its failure and omission counts and its row total. The state is complete only when there is no gap: the reply is complete, the search was exhaustive, no failure or omission occurred, and every evidence page was read.

Example: `Completeness: complete, 12 rows.` lets an agent report that no other row exists in the requested scope.
Keep distinct: Complete coverage and partial coverage describe one reply. Completeness summarizes every page of one collected answer, including its deferred evidence.

Source evidence:

- [`SitesVerdict`](https://github.com/amichne/kast/blob/e7f915248cb5823f020cba5fb9dffa30ab331ab3/kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PublicSitesDocuments.kt), checked 2026-12-17.
- `kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PublicSitesDocuments.kt`: `SitesCompleteness`.

Rejected forms:

- `verdict`: Replacement. The word named a judgment, not which judgment, and it also named rule check outcomes. The next release renames the summary, its field and its command, with no alias for the old name.

### proof model

The model that an admitted question is answered under, with the declared effect sets that the answer applied and its weakest callback evidence. Every admitted question is answered under the complete-only policy, so the proof model does not repeat that policy.

Example: `"proof_model":{"id":"COMPILER_RESOLVED_STATIC_V1"}` tells an agent that the answer applied no declared effect set and rests on no callback evidence.
Keep distinct: The proof model says what an answer is complete under. Completeness says whether the collected answer is complete. The semantic header keeps its own completion summary of one reply.

Source evidence:

- [`QueryCompletionDocument`](https://github.com/amichne/kast/blob/e7f915248cb5823f020cba5fb9dffa30ab331ab3/kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt), checked 2026-12-17.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt`: `QueryProofModelDocument`.

### compiler-static model

The fixed `COMPILER_RESOLVED_STATIC_V1` model of source relationships resolved by the compiler. It does not prove that code ran or that a path can run.

Example: A call site supports a compiler-resolved source relationship.
Keep distinct: A source relationship does not prove that a runtime path executed. A run that applies a declared effect set uses the declared-effects model instead.

Source evidence:

- [`QueryCompletionDocument`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt), checked 2026-10-13.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt`: `QueryProofModelDocument`.

### declared-effects model

The `COMPILER_RESOLVED_DECLARED_EFFECTS_V1` model of a query that applied at least one declared effect set. Its completion names each applied declared effect set and rule.

Example: A CALLERS answer that a declared effect closed reports `COMPILER_RESOLVED_DECLARED_EFFECTS_V1` and the rule id.
Keep distinct: The compiler-static model uses compiler evidence alone. The declared-effects model adds rules the workspace declared, which the compiler did not prove.

Source evidence:

- [`QueryStaticModelDocument`](https://github.com/amichne/kast/blob/83c5074c8387b63e9cc3f0fe23788454483f9218/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt), checked 2026-12-11.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt`: `QueryStaticModelDocument`.

### declared effect set

A workspace JSON file, declared by `kast-declared-effects.json`, whose rules state how a named Kotlin function or compiled Java method uses one parameter that takes a lambda. A query applies declared effect sets only under `--declared-effects`; each rule must bind to exactly one function on the current read.

Example: A rule says `Steps.step` stores its lambda and only `Steps.run` invokes it, so CALLERS can name `run` as the invoker under `--declared-effects`.
Keep distinct: A declared effect supplies only missing effect proof. Compiler evidence that contradicts the rule refutes it, and a binary `callsInPlace` contract outranks it. `kast declared-effects check` lists every set and rule binding without running a query.

Source evidence:

- [`CallbackEffectPackDocument`](https://github.com/amichne/kast/blob/83c5074c8387b63e9cc3f0fe23788454483f9218/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/CallbackEffectPackDocuments.kt), checked 2026-12-11.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/DeclaredEffectSetDocuments.kt`: `DeclaredEffectSetDocument`.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/DeclaredEffectSetIngress.kt`: `DeclaredEffectSetIngress`.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/DeclaredEffectsCheckDocuments.kt`: `DeclaredEffectsCheckResult`.

Rejected forms:

- `callback effect pack`: Replacement. The next release renames the workspace file and its CLI, wire and file names to declared effect set, with no alias for the old name.
- `pack rule`: Replacement. One rule of a declared effect set is a declared effect.
- `LIMIT_REACHED`: Replacement. One value named both the work limit and the time limit. Public contract 24 gives each limit its own value.

### callback evidence class

How Kast knows which declaration runs a lambda: `INLINE_PARAMETER`, `SCANNED_BODY`, `REVIEWED_STANDARD_LIBRARY_CONTRACT`, `ASSERTED_CONTRACT` or `DECLARED_RULE`, from the strongest to the weakest. A callback row states its class in `evidence_class`. An answer states the weakest class that it used in `weakest_callback_evidence`.

Example: A complete answer with `ASSERTED_CONTRACT` relies on a `callsInPlace` contract that Kotlin does not verify.
Keep distinct: A proof kind names the mechanism that proved one step. The class ranks that mechanism, separates a verified proof from a claim, and covers each lambda around the call. It says which declaration runs the lambda, not how often.

Source evidence:

- [`CallbackDependencyContractProvenance`](https://github.com/amichne/kast/blob/24af03e41672f0f108771fa6446679e3b8b4d2f8/kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CallbackDependencyContract.kt), checked 2026-12-28.
- `kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CallbackEvidence.kt`: `CallbackEvidenceClass`.

### caller attribution

The typed reason that the source of a `CALLERS` or `CALLEES` row is a caller of its target: `LEXICAL`, `CALLBACK_IN_PLACE`, `CALLBACK_INVOKER`, or `CALLBACK_DEFERRED`. A `CALLEES` row has only `LEXICAL` or `CALLBACK_IN_PLACE`.

Example: A bound `INVOKED_BY` rule gives a `CALLBACK_INVOKER` row that names the rule.
Keep distinct: An attribution other than `LEXICAL` needs the callback observation that proves it. A call that has no proof has no row and stays in `excluded_callback_calls`.

Source evidence:

- [`RelationCallerAttribution`](https://github.com/amichne/kast/blob/f5a08205891e88a9d0a0198759744db324b6a927/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/RelationCallerAttribution.kt), checked 2026-12-11.
- `kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/RelationCallerAttribution.kt`: `RelationCallerAttribution`.
- `kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/CallbackRow.kt`: `callbackRow`.

Rejected forms:

- `callback-in-place`: Replacement. Public contract 24 spells every enumerated value in SCREAMING_SNAKE and each in-place proof kind once, with no alias for the old spelling.
- `callback-invoker`: Replacement. Public contract 24 spells every enumerated value in SCREAMING_SNAKE and each in-place proof kind once, with no alias for the old spelling.
- `callback-deferred`: Replacement. Public contract 24 spells every enumerated value in SCREAMING_SNAKE and each in-place proof kind once, with no alias for the old spelling.
- `compiler-scan`: Replacement. Public contract 24 spells every enumerated value in SCREAMING_SNAKE and each in-place proof kind once, with no alias for the old spelling.
- `binary-contract`: Replacement. Public contract 24 spells every enumerated value in SCREAMING_SNAKE and each in-place proof kind once, with no alias for the old spelling.
- `KOTLIN_INLINE_PARAMETER`: Replacement. Public contract 24 spells every enumerated value in SCREAMING_SNAKE and each in-place proof kind once, with no alias for the old spelling.
- `KOTLIN_BINARY_CONTRACT`: Replacement. Public contract 24 spells every enumerated value in SCREAMING_SNAKE and each in-place proof kind once, with no alias for the old spelling.

### semantic completion

Execution has exhausted its work under the compiler-static model. No item has failed, and no evidence is omitted. Callback graphs and original investigation ledgers also meet their proof rules.

Example: A completed run exhausts execution and discharges its original proof obligations.
Keep distinct: A final output page establishes presentation progress rather than stronger semantic proof.

Source evidence:

- [`QueryCompletionDocument`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt), checked 2026-10-13.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryCompletionDocument.kt`: `QueryProofModelDocument`.

### retained result

Immutable query rows and evidence kept under the read authority that produced them. They keep each row's kind, stated limits, and producer progress.

Example: `READ_RESULT` presents rows from the result that a prior query kept.
Keep distinct: A new `RUN` establishes a separate semantic answer.

Source evidence:

- [`QueryRetainedResult`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/query/contract/src/main/kotlin/io/github/amichne/kast/query/contract/QueryRetainedResult.kt), checked 2026-10-13.
- `kotlin/engine/query/contract/src/main/kotlin/io/github/amichne/kast/query/contract/QueryRetainedResult.kt`: `QueryRetainedResult`.

Rejected forms:

- `saved result`: Replacement. This phrase names the same stored query rows in the public query documentation.
- `saved query result`: Replacement. This phrase names the same stored query rows in the public query documentation.

### retained result reference

A handle that Kast issues for one retained result. It differs from an exact reference and an output continuation.

Example: `result:v1:...` identifies one stored query result.
Keep distinct: An exact declaration reference belongs to a different token family.

Source evidence:

- [`QueryResultReferences`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryResultReferences.kt), checked 2026-10-13.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryResultReferences.kt`: `QueryResultReferences`.

Rejected forms:

- `saved-result reference`: Replacement. The response guide uses this phrase for the issued handle that selects one retained result.

### row id

An issued ID for one row in one retained result. The owning result must match when Kast restores it.

Example: A result row identifier selects a row from its owning result.
Keep distinct: A result cursor gives a presentation position rather than row identity.

Source evidence:

- [`QueryResultReferences`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryResultReferences.kt), checked 2026-10-13.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryResultReferences.kt`: `QueryResultReferences`.

### output continuation

An issued token that lets `RESUME` present the produced output that is left. It grants no right to run semantic work or extend expiry.

Example: `RESUME` presents a produced suffix through its issued token.
Keep distinct: A historical execution checkpoint does not authorize public semantic continuation.

Source evidence:

- [`QueryExecutionContinuation`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryExecutionContinuation.kt), checked 2026-10-13.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryExecutionContinuation.kt`: `QueryExecutionContinuation`.

### result cursor

A position in the saved rows of a result identified on its own. It grants no right to run semantic work.

Example: `READ_RESULT.cursor` selects a position in stored rows.
Keep distinct: The evidence cursor selects a separate position in saved observations.

Source evidence:

- [`QueryResultReferences`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryResultReferences.kt), checked 2026-10-13.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryResultReferences.kt`: `QueryResultReferences`.

### evidence cursor

A position in saved failures, omissions, and observations. It moves on its own, apart from the result cursor.

Example: `evidence_window.end` identifies the next evidence position.
Keep distinct: An evidence-only page can advance without a new row.

Source evidence:

- [`CanonicalQueryOperationModels`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/CanonicalQueryOperationModels.kt), checked 2026-10-13.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/CanonicalQueryOperationModels.kt`: `CanonicalQueryOperationModels`.

### result preview

A view of produced rows with a fixed size limit. It describes the output shown. It does not describe search completeness.

Example: A `PREFIX` preview presents an ordered portion of accumulated rows.
Keep distinct: Preview truncation does not change the producing query's coverage.

Source evidence:

- [`responses`](https://github.com/amichne/kast/blob/e62692cc5e0be164941a6c551c00d35ad6739ded/docs/public/reference/responses.mdx), checked 2026-10-13.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/QueryInvocationDocument.kt`: `QueryPreviewDocument`.

### query pipeline

A request that selects a source, applies ordered steps, and runs one terminal operation.

Example: A RUN request selects OrderService and emits its exact declaration.
Keep distinct: A query pipeline can select declarations, traverse relations, trace affected uses, or investigate value impact. These choices have different evidence obligations.

Source evidence:

- [`RunAction`](https://github.com/amichne/kast/blob/24f4ea89a50f176a88d38b40e6a91e875607e961/app-server/src/main/resources/io/github/amichne/kast/appserver/query/tools.schema.json), checked 2026-11-10.
- `kotlin/apps/coordinator/src/main/resources/io/github/amichne/kast/coordinator/query/tools.schema.json`: `RunAction`.

### declaration traversal

Repeated expansion of one compiler-confirmed declaration relationship to an explicit maximum depth.

Example: WALK follows CALLERS for two hops and emits TRAVERSAL_RECORDS.
Keep distinct: A single relation expansion follows one hop. A traversal repeats that relation. It does not establish value flow or runtime behavior.

Source evidence:

- [`Walk`](https://github.com/amichne/kast/blob/24f4ea89a50f176a88d38b40e6a91e875607e961/app-server/src/main/resources/io/github/amichne/kast/appserver/query/tools.schema.json), checked 2026-11-10.
- `kotlin/apps/coordinator/src/main/resources/io/github/amichne/kast/coordinator/query/tools.schema.json`: `Walk`.

### affected-use trace

A fixed recipe that collects references, implementations or overrides, direct callers, and one further caller layer for exact declarations.

Example: TRACE collects the standard affected-use evidence for one exact function.
Keep distinct: TRACE returns grouped symbols with proven connections and occurrences. It has no arbitrary depth control and does not investigate value flow.

Source evidence:

- [`Trace`](https://github.com/amichne/kast/blob/24f4ea89a50f176a88d38b40e6a91e875607e961/app-server/src/main/resources/io/github/amichne/kast/appserver/query/tools.schema.json), checked 2026-11-10.
- `kotlin/apps/coordinator/src/main/resources/io/github/amichne/kast/coordinator/query/tools.schema.json`: `Trace`.

Rejected forms:

- `call-sites`: Replacement. Public contract 24 names a place that uses a symbol a use: kast uses replaces call-sites, kast uses --dispatch replaces dispatch-sites, and JSON uses and uses_total replace sites and sites_total.
- `dispatch-sites`: Replacement. Public contract 24 names a place that uses a symbol a use: kast uses replaces call-sites, kast uses --dispatch replaces dispatch-sites, and JSON uses and uses_total replace sites and sites_total.
- `max-sites`: Replacement. Public contract 24 names a place that uses a symbol a use: kast uses replaces call-sites, kast uses --dispatch replaces dispatch-sites, and JSON uses and uses_total replace sites and sites_total.
- `sites_total`: Replacement. Public contract 24 names a place that uses a symbol a use: kast uses replaces call-sites, kast uses --dispatch replaces dispatch-sites, and JSON uses and uses_total replace sites and sites_total.

### value impact investigation

A forward Kotlin value-flow investigation from an exact producer invocation.

Example: IMPACT starts from normalize(id) with exact enclosing and callable references and the whole invocation range.
Keep distinct: IMPACT preserves compiler evidence, model provenance, and unresolved boundary qualifications. It is separate from declaration traversal and affected-use trace.

Source evidence:

- [`ImpactSource`](https://github.com/amichne/kast/blob/24f4ea89a50f176a88d38b40e6a91e875607e961/app-server/src/main/resources/io/github/amichne/kast/appserver/query/tools.schema.json), checked 2026-11-10.
- `kotlin/apps/coordinator/src/main/resources/io/github/amichne/kast/coordinator/query/tools.schema.json`: `ImpactSource`.

### rule file

A committed JSON file of type `RULE_FILE` that holds one rule: an id and one constraint on source code. `kast rule check` decides it as `VIOLATED`, `PROVEN_ABSENT` or `NOT_PROVEN`.

Example: A rule file with the constraint `NO_DIRECT_CALLS` names one overload by its declaration key and the scope that must not call it.
Keep distinct: A rule file states what source must not do. A rule of a declared effect set states how a function uses its lambda, and Kast uses it as evidence.

Source evidence:

- [`Done when`](https://github.com/amichne/kast/issues/1870), checked 2026-12-28.
- `kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PublicRuleFile.kt`: `RuleFileDocument`.
- `kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PublicRuleDocuments.kt`: `RuleResult`.

### baseline

A committed JSON file of type `RULE_BASELINE` that accepts the calls that a rule file already finds. Each entry holds the declaration key of a caller and its exact number of calls.

Example: `kast rule check rules/no-direct-refund.json --baseline rules/no-direct-refund.baseline.json` fails when a declaration has more or fewer calls than its entry.
Keep distinct: A rule file states what source must not do. A baseline lists the places that did it before the rule existed.

Source evidence:

- [`Design`](https://github.com/amichne/kast/issues/1871), checked 2026-12-28.
- `kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PublicRuleBaseline.kt`: `RuleBaselineDocument`.

### waiver

A part of a baseline that accepts an exact number of calls in one declaration until a date. It names an owner and a reason.

Example: A waiver with `expires` `2027-03-31` accepts its calls on that day in UTC. From the next day, each of its calls is a violation.
Keep distinct: An entry of a baseline accepts calls that are older than the rule and has no end. A waiver accepts calls for a limited time.

Source evidence:

- [`Design`](https://github.com/amichne/kast/issues/1871), checked 2026-12-28.
- `kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/PublicRuleWaiver.kt`: `RuleWaiverDocument`.

### call replacement recipe

A JSON document that states how a call of one function becomes a call of another. It names the declarations by key, the conditions on a call, and the value of each new argument.

Example: One recipe replaces `legacyFetch(id, null)` with `fetch(FetchKey(id))`.
Keep distinct: A call replacement recipe describes a change of source. `kast recipe` runs combined queries and changes nothing. Do not shorten the term to "recipe" before the full term is stated.

Source evidence:

- [`The lifted change as a dry run`](https://github.com/amichne/kast/issues/1877), checked 2026-12-28.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/CallReplacementPlanDocuments.kt`: `CallReplacementRecipeDocument`.

### residue

The uses of a function that a call replacement plan does not change. Each one has a reason, and the changed calls plus the residue are all selected uses.

Example: `412 selected = 397 changed + 15 residue` leaves 15 uses for other work.
Keep distinct: Residue is part of a complete answer: Kast found the use and decided that it stays. A gap is a place that Kast could not read, and it prevents a plan.

Source evidence:

- [`The lifted change as a dry run`](https://github.com/amichne/kast/issues/1877), checked 2026-12-28.
- `kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/CallReplacementPlanDocuments.kt`: `CallReplacementPlanResult`.
