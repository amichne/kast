package io.github.amichne.kast.cli

import io.github.amichne.kast.cli.bootstrap.HostedRejectionSchemas
import io.github.amichne.kast.cli.rpc.QueryCostPlanReply
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeCompilerErrorDocument
import io.github.amichne.kast.protocol.contract.SourceReadLimitationDocument
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalDeclaredEffectsCheckCliDocuments
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal data class ServerSchemaProperty(
    val name: String,
    val schema: JsonObject,
    val required: Boolean = true,
)

private val installedOperationOutputSchemas = ConcurrentHashMap<CanonicalOperation, JsonObject>()
private val installedOperationSemanticSchemas = ConcurrentHashMap<CanonicalOperation, JsonObject>()
private val installedToolSemanticSchemas = ConcurrentHashMap<PublicToolIdentity, JsonObject>()
private val installedToolOutputSchemas = ConcurrentHashMap<PublicToolIdentity, JsonObject>()

// Keys are closed protocol enums; schema construction consumes only immutable canonical contracts.
internal fun installedServerOutputSchema(operation: CanonicalOperation): JsonObject =
    installedOperationOutputSchemas.computeIfAbsent(operation) { buildInstalledServerOutputSchema(it) }

private fun buildInstalledServerOutputSchema(operation: CanonicalOperation): JsonObject =
    unionSchema(
            objectSchema(
                ServerSchemaProperty("status", constantSchema("completed", "Process outcome.")),
                ServerSchemaProperty("document", operationProcessDocumentSchema(operation)),
            ),
            objectSchema(
                ServerSchemaProperty("status", constantSchema("rejected", "Process outcome.")),
                ServerSchemaProperty("diagnostic", operationProcessDiagnosticSchema(operation)),
            ),
        )
        .withLocalOutputDefinitions()

/** The operation owns its semantic document across hosted and RPC projections. */
internal fun installedSemanticResultSchema(operation: CanonicalOperation): JsonObject =
    installedOperationSemanticSchemas.computeIfAbsent(operation) {
        operationProcessDocumentSchema(it).withLocalOutputDefinitions()
    }

/** A facade may route distinct closed actions to their existing canonical result owners. */
internal fun installedPublicToolSemanticResultSchema(identity: PublicToolIdentity): JsonObject =
    installedToolSemanticSchemas.computeIfAbsent(identity) {
        publicToolProcessDocumentSchema(it).withLocalOutputDefinitions()
    }

internal fun installedPublicToolOutputSchema(identity: PublicToolIdentity): JsonObject =
    installedToolOutputSchemas.computeIfAbsent(identity) { buildInstalledPublicToolOutputSchema(it) }

/** Planning returns canonical requests whose recursive output definitions must remain locally resolvable. */
internal fun queryPlanOutputSchema(): JsonObject =
    generatedOutputSchema(QueryCostPlanReply.serializer()).withLocalOutputDefinitions()

private fun buildInstalledPublicToolOutputSchema(identity: PublicToolIdentity): JsonObject =
    unionSchema(
            objectSchema(
                ServerSchemaProperty("status", constantSchema("completed", "Process outcome.")),
                ServerSchemaProperty("document", publicToolProcessDocumentSchema(identity)),
            ),
            objectSchema(
                ServerSchemaProperty("status", constantSchema("rejected", "Process outcome.")),
                ServerSchemaProperty("diagnostic", operationProcessDiagnosticSchema(identity.operation)),
            ),
        )
        .withLocalOutputDefinitions()

private fun publicToolProcessDocumentSchema(identity: PublicToolIdentity): JsonObject =
    when (identity) {
        PublicToolIdentity.QUERY_SYMBOLS ->
            unionSchema(
                canonicalActionResultSchema(CanonicalOperation.QUERY_RUN),
                canonicalActionResultSchema(CanonicalOperation.SOURCE_READ),
            )
        else -> operationProcessDocumentSchema(identity.operation)
    }

/** Schema annotations preserve the canonical owner at the facade action union. */
private fun canonicalActionResultSchema(operation: CanonicalOperation): JsonObject =
    kotlinx.serialization.json.Json.encodeToJsonElement(
            operationProcessDocumentSchema(operation) + ("title" to JsonPrimitive(operation.id.value))
        )
        .jsonObject

/** Exact schema reuse keeps each advertised schema standalone and within the provider byte budget. */
private fun JsonObject.withLocalOutputDefinitions(): JsonObject {
    val names = reusableServerOutputSchemas.entries.associate { (name, schema) -> schema to name }
    val used = linkedSetOf<String>()
    val pending = ArrayDeque<String>()
    fun rewrite(value: JsonElement, allowReference: Boolean = true): JsonElement =
        when (value) {
            is JsonArray -> JsonArray(value.map { rewrite(it) })
            is JsonObject -> {
                val reference = value["\$ref"]?.jsonPrimitive?.content
                if (reference != null) {
                    require(reference.startsWith("#/\$defs/")) {
                        "Expected a local output schema reference: $reference"
                    }
                    val referencedName = reference.removePrefix("#/\$defs/")
                    require(referencedName in reusableServerOutputSchemas) {
                        "Missing output schema definition: $reference"
                    }
                    if (used.add(referencedName)) pending.addLast(referencedName)
                }
                val name = if (allowReference) names[value] else null
                if (name == null) {
                    JsonObject(value.mapValues { (_, child) -> rewrite(child) })
                } else {
                    if (used.add(name)) pending.addLast(name)
                    buildJsonObject { put("\$ref", "#/\$defs/$name") }
                }
            }
            else -> value
        }
    val root = rewrite(this, allowReference = false).jsonObject
    val definitions = linkedMapOf<String, JsonElement>()
    while (pending.isNotEmpty()) {
        val name = pending.removeFirst()
        val definition = presentedServerOutputSchemas[name] ?: reusableServerOutputSchemas.getValue(name)
        definitions[name] = rewrite(definition, allowReference = false)
    }
    return if (definitions.isEmpty()) root else JsonObject(root + ("\$defs" to JsonObject(definitions)))
}

/**
 * Definitions that a presentation widens after reuse matched the generated shape. A query document states its live
 * basis once as `live`, so a site basis equal to it is presented as its `LIVE` type alone.
 */
private val presentedServerOutputSchemas: Map<String, JsonObject> by lazy {
    val generated =
        generatedOutputSchema(io.github.amichne.kast.protocol.contract.ImpactSemanticBasisDocument.serializer())
    val stated = objectSchema(ServerSchemaProperty("type", constantSchema("LIVE", STATED_LIVE_BASIS_DESCRIPTION)))
    // Two variants share the LIVE tag, so the definition keeps no discriminator mapping.
    mapOf("impactSemanticBasis" to unionSchema(generated.getValue("anyOf").jsonArray.map { it.jsonObject } + stated))
}

internal const val STATED_LIVE_BASIS_DESCRIPTION = "The live basis that this document states once as live."

// Names are stable schema addresses; every referenced definition retains the exact existing shape.
private val reusableServerOutputSchemas: Map<String, JsonObject> by lazy {
    linkedMapOf(
            "sourceReadOperation" to
                constantSchema(CanonicalOperation.SOURCE_READ.id.value, "Canonical operation identity."),
            "queryRunOperation" to
                constantSchema(CanonicalOperation.QUERY_RUN.id.value, "Canonical operation identity."),
            "finiteFailureEvidence" to textSchema("Finite failure evidence."),
            "compilerQualifiedIdentity" to textSchema("Compiler qualified identity."),
            "compilerIdentity" to compilerIdentitySchema(),
            "ideHostRuntimeIdentity" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity.serializer()),
            "ideLifecycleFailure" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.IdeLifecycleFailure.serializer()),
            "ideLifecycleExchangeFailure" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.IdeLifecycleExchangeFailure.serializer()
                ),
            "ideProjectTarget" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.IdeProjectTarget.serializer()),
            "workspaceInspectionObstruction" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.WorkspaceInspectionObstruction.serializer()
                ),
            "workspaceInspectionRefreshAttempt" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.WorkspaceInspectionRefreshAttempt.serializer()
                ),
            "readRecoveryAction" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.ReadRecoveryAction.serializer()),
            "executionBudget" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.ExecutionBudgetReport.serializer()),
            "executionLimit" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.ExecutionLimitDocument.serializer()),
            "impactSemanticBasis" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactSemanticBasisDocument.serializer()
                ),
            "impactSourceRange" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.ImpactSourceRangeDocument.serializer()),
            "impactDeclaredCallbackTarget" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactDeclaredCallbackTargetDocument.serializer()
                ),
            "impactDeclarationReference" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactDeclarationReferenceDocument.serializer()
                ),
            "impactInvocationReference" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactInvocationReferenceDocument.serializer()
                ),
            "impactExecutionOwner" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactExecutionOwnerDocument.serializer()
                ),
            "impactCapturedBody" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.ImpactCapturedBodyDocument.serializer()),
            "impactCaptureInvocation" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactCaptureInvocationDocument.serializer()
                ),
            "impactCallFrame" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.ImpactCallFrameDocument.serializer()),
            "impactCallTarget" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.ImpactCallTargetDocument.serializer()),
            "impactValueConditionOrigin" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactValueConditionOriginDocument.serializer()
                ),
            "impactValueRole" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.ImpactValueRoleDocument.serializer()),
            "callbackGraphCause" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument.serializer()
                ),
            "impactValueSiteReference" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactValueSiteReferenceDocument.serializer()
                ),
            "impactCompilerTransfer" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactCompilerTransferDocument.serializer()
                ),
            "impactDeclaredCallbackValueBinding" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactDeclaredCallbackValueBindingDocument.serializer()
                ),
            "impactFlowDomain" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.ImpactFlowDomainDocument.serializer()),
            "impactCallbackInputFailure" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactCallbackInputFailureDocument.serializer()
                ),
            "impactImplementationDispatch" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.ImpactImplementationDispatchDocument.serializer()
                ),
            "liveReadEvidence" to liveReadEvidenceSchema(),
            "hostedEndpointRejection" to HostedRejectionSchemas.endpoint,
            "hostedReadRejection" to HostedRejectionSchemas.read,
            "callbackObservation" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
                        .callbackObservationSerializer
                ),
            "callableObservation" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
                        .callableObservationSerializer
                ),
            "queryQuestion" to
                generatedOutputSchema(io.github.amichne.kast.protocol.contract.QueryQuestionDocument.serializer()),
            "queryOriginalEvidenceSummary" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.QueryOriginalEvidenceSummaryDocument.serializer()
                ),
            "queryEntryDetailSelector" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.contract.QueryEntryDetailSelectorDocument.serializer()
                ),
            "queryResultItem" to queryResultItemSchema(),
            "localDeclarationAddress" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.wire.presentation.LocalDeclarationAddressCliDocument.serializer()
                ),
            "queryItemFailure" to queryItemFailureSchema(),
            "ExactSymbolRef" to queryTypedPropertySchema("EXACT_SYMBOL", "ref"),
            "CandidateRef" to queryOutputReferenceSchema("declaration-candidate"),
            "ContinuationRef" to queryContinuationSchema(),
            "queryRejection" to queryRejectionSchema(),
            "sourceReadRejection" to canonicalReadRejectionSchema(CanonicalOperation.SOURCE_READ),
            "compilerFunctionSignature" to functionCompilerSignatureSchema(),
            "compilerReceiver" to compilerReceiverSchema(),
            "sourceRange" to sourceRangeSchema(),
            "sourceRangeCli" to
                generatedOutputSchema(
                    io.github.amichne.kast.protocol.wire.presentation.SourceRangeCliDocument.serializer()
                ),
            "symbol" to symbolSchema(),
            "symbolDiscovery" to symbolDiscoverySchema(),
            "relationFact" to relationFactSchema(),
            "queryQualification" to queryQualificationSchema(),
            "queryTerminalReason" to queryTerminalReasonSchema(),
            "publishedSourceSnapshot" to sourceSnapshotSchema(ServerReadEvidenceShape.PUBLISHED),
            "liveSourceSnapshot" to sourceSnapshotSchema(ServerReadEvidenceShape.LIVE),
            "sourceSelection" to sourceSelectionSchema(),
            "sourceRegion" to sourceRegionSchema(),
            "sourceEntity" to sourceEntitySchema(),
            "sourceTextProjection" to sourceTextProjectionSchema(),
            "sourceQualification" to sourceReadQualificationSchema(),
            "diagnostic" to diagnosticSchema(),
            "gradleJvmObservation" to gradleJvmSelectionObservationSchema(),
            "gradleJvmReport" to gradleJvmSelectionReportSchema(),
            "gradleJvmCandidate" to gradleJvmCandidateSchema(),
            "gradleJvmOutcome" to gradleJvmSelectionOutcomeSchema(),
        )
        .apply {
            for ((name, serializer) in
                io.github.amichne.kast.protocol.wire.presentation.CanonicalCallbackSchemaDocuments.serializers +
                    CanonicalReviewedSchemaDocuments.serializers +
                    io.github.amichne.kast.cli.CanonicalNativeFailureSchemaDocuments.serializers) {
                check(name !in this) { "Duplicate canonical schema address: $name" }
                this[name] = generatedOutputSchema(serializer)
            }
            for ((name, definition) in
                HostedRejectionSchemas.readDefinitions.entries + HostedRejectionSchemas.endpointDefinitions.entries) {
                check(name !in this || this[name] == definition) {
                    "Conflicting hosted output schema definition: $name"
                }
                put(name, definition.jsonObject)
            }
        }
}

private fun operationProcessDiagnosticSchema(operation: CanonicalOperation): JsonObject =
    if (operation == CanonicalOperation.WORKSPACE_LIFECYCLE)
        unionSchema(
            processDiagnosticSchema(),
            generatedOutputSchema(io.github.amichne.kast.protocol.contract.IdeLifecycleRejection.serializer()),
        )
    else processDiagnosticSchema()

private fun operationProcessDocumentSchema(operation: CanonicalOperation): JsonObject =
    if (operation.supportsLiveEvidence()) {
        unionSchema(
            operationDocumentSchema(operation),
            HostedRejectionSchemas.forOperation(operation),
            HostedRejectionSchemas.read,
        )
    } else {
        operationDocumentSchema(operation)
    }

private fun operationDocumentSchema(operation: CanonicalOperation): JsonObject =
    when (operation) {
        CanonicalOperation.CHANGE ->
            generatedOutputSchema(io.github.amichne.kast.protocol.contract.ChangeRunDocument.serializer())
        CanonicalOperation.WORKSPACE_LIFECYCLE ->
            generatedOutputSchema(io.github.amichne.kast.protocol.contract.IdeLifecycleResult.serializer())
        CanonicalOperation.SOURCE_READ -> sourceReadOutputSchema(operation)
        CanonicalOperation.QUERY_RUN -> queryRunDocumentSchema
        CanonicalOperation.DIAGNOSTIC_CHECK ->
            proofQualifiedOutcomeSchema(
                operation,
                diagnosticQualificationSchema(),
                ServerSchemaProperty("diagnostics", arraySchema(diagnosticSchema())),
                ServerSchemaProperty(
                    "analysis_kind",
                    generatedOutputSchema(
                        io.github.amichne.kast.protocol.wire.presentation.DiagnosticAnalysisKindCliDocument.serializer()
                    ),
                ),
                ServerSchemaProperty(
                    "coverage",
                    generatedOutputSchema(
                        io.github.amichne.kast.protocol.wire.presentation.DiagnosticCoverageCliDocument.serializer()
                    ),
                    required = false,
                ),
                ServerSchemaProperty(
                    "progress",
                    generatedOutputSchema(
                        io.github.amichne.kast.protocol.contract.DiagnosticProgressDocument.serializer()
                    ),
                    required = false,
                ),
            )
        CanonicalOperation.DECLARED_EFFECTS_CHECK ->
            unionSchema(
                generatedOutputSchema(CanonicalDeclaredEffectsCheckCliDocuments.listedSerializer),
                generatedOutputSchema(CanonicalDeclaredEffectsCheckCliDocuments.rejectedSerializer),
            )
        CanonicalOperation.CHANGE_PLAN ->
            outcomeSchema(
                operation,
                ServerSchemaProperty("plan_identity", textSchema("Durable change plan identity.")),
                ServerSchemaProperty("changes", changeFilePreviewsSchema()),
            )
        CanonicalOperation.CHANGE_APPLY -> changeApplicationDocumentSchema(operation)
        CanonicalOperation.CHANGE_RECOVER ->
            outcomeSchema(
                operation,
                ServerSchemaProperty("state", textSchema("Recovered workspace state.")),
            )
    }

internal fun changeFilePreviewsSchema(): JsonObject =
    nonEmptyArraySchema(
        objectSchema(
            ServerSchemaProperty("path", workspaceFileSchema()),
            ServerSchemaProperty(
                "kind",
                enumSchema(listOf("ADD", "DELETE", "UPDATE"), "Closed file-change kind."),
            ),
            ServerSchemaProperty("diff", textSchema("Bounded semantic change preview.")),
        )
    )

internal fun compilerErrorsSchema(): JsonObject =
    nonEmptyArraySchema(generatedOutputSchema(ChangeCompilerErrorDocument.serializer()))

private val queryRunDocumentSchema: JsonObject by lazy {
    unionSchema(
        generatedOutputSchema(
            io.github.amichne.kast.protocol.wire.presentation.QueryPresentationHeaderDocument.serializer()
        ),
        generatedOutputSchema(
            io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments.completeSerializer
        ),
        generatedOutputSchema(
            io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments.qualifiedSerializer
        ),
        generatedOutputSchema(
            io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments.rejectedSerializer
        ),
    )
}

private fun queryTerminalReasonSchema(): JsonObject =
    nullableSchema(
        generatedOutputSchema(
            io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments.terminalReasonSerializer
        )
    )

private fun queryQualificationSchema(): JsonObject =
    generatedOutputSchema(
        io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments.qualificationSerializer
    )

private fun queryResultItemSchema(): JsonObject =
    generatedOutputSchema(io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments.itemSerializer)

private fun queryTypedPropertySchema(kind: String, property: String): JsonObject =
    queryResultItemSchema()
        .getValue("anyOf")
        .jsonArray
        .map { it.jsonObject }
        .single { item ->
            item
                .getValue("properties")
                .jsonObject
                .getValue("type")
                .jsonObject
                .getValue("enum")
                .jsonArray
                .single()
                .jsonPrimitive
                .content == kind
        }
        .getValue("properties")
        .jsonObject
        .getValue(property)
        .jsonObject

private fun queryContinuationSchema(): JsonObject =
    generatedOutputPropertySchema(
            io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments.qualifiedSerializer,
            "continuation",
        )
        .getValue("anyOf")
        .jsonArray
        .first()
        .jsonObject

/** Syntax identifies the reference family; only the existing semantic owner can admit its authority. */
private fun queryOutputReferenceSchema(kind: String): JsonObject =
    patternTextSchema(
        if (kind == "exact-symbol") "^exact:v[2345]:" else "^candidate:v[2345]:",
        "Opaque reference. Copy verbatim into the next request; never decode or reconstruct it.",
    )

private fun queryItemFailureSchema(): JsonObject =
    generatedOutputSchema(
        io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments.itemFailureSerializer
    )

private fun queryRejectionSchema(): JsonObject =
    generatedOutputSchema(
        io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments.rejectionSerializer
    )

private fun outcomeSchema(
    operation: CanonicalOperation,
    vararg payload: ServerSchemaProperty,
): JsonObject =
    proofQualifiedOutcomeSchema(
        operation,
        textSchema("Closed qualification reason."),
        *payload,
    )

internal fun proofQualifiedOutcomeSchema(
    operation: CanonicalOperation,
    qualificationSchema: JsonObject,
    vararg payload: ServerSchemaProperty,
): JsonObject =
    unionSchema(
        operationOutcomeVariant(operation, "COMPLETE", *payload),
        operationOutcomeVariant(
            operation,
            "PARTIAL",
            *payload,
            ServerSchemaProperty("qualification", qualificationSchema),
        ),
        operationOutcomeVariant(
            operation,
            "REJECTED",
            ServerSchemaProperty("reason", canonicalReadRejectionSchema(operation)),
            *readRecoveryActionProperties(operation),
        ),
        *admittedReadRejectionVariants(operation),
    )

private fun admittedReadRejectionVariants(operation: CanonicalOperation): Array<JsonObject> =
    when (operation) {
        CanonicalOperation.SOURCE_READ,
        CanonicalOperation.DIAGNOSTIC_CHECK ->
            arrayOf(
                operationOutcomeVariant(
                    operation,
                    "REJECTED",
                    ServerSchemaProperty("reason", canonicalReadRejectionSchema(operation)),
                    *readRecoveryActionProperties(operation),
                    ServerSchemaProperty(
                        "execution_budget",
                        generatedOutputSchema(
                            io.github.amichne.kast.protocol.contract.ExecutionBudgetReport.serializer()
                        ),
                    ),
                )
            )
        else -> emptyArray()
    }

internal fun sourceReadQualificationSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty(
            "progress",
            generatedOutputSchema(
                io.github.amichne.kast.protocol.contract.SourceQualifiedProgressDocument.serializer()
            ),
        ),
        ServerSchemaProperty(
            "known_minimum_entity_count",
            integerSchema(0, description = "Known minimum matching entity count."),
        ),
        ServerSchemaProperty(
            "limitations",
            nonEmptyArraySchema(
                enumSchema(
                    SourceReadLimitationDocument.entries.map { it.name },
                    "Every source-read coverage limitation.",
                )
            ),
        ),
        ServerSchemaProperty(
            "continuation",
            unionSchema(
                objectSchema(
                    ServerSchemaProperty(
                        "type",
                        constantSchema("UNAVAILABLE", "Continuation state."),
                    )
                ),
                objectSchema(
                    ServerSchemaProperty(
                        "type",
                        constantSchema("AVAILABLE", "Continuation state."),
                    ),
                    ServerSchemaProperty(
                        "continuation",
                        textSchema("Snapshot-bound continuation proof."),
                    ),
                ),
            ),
        ),
    )

internal enum class ServerReadEvidenceShape {
    PUBLISHED,
    LIVE,
}

private fun liveReadEvidenceSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty(
            "root",
            buildJsonObject {
                put("type", "string")
                put("pattern", "^/[^\\x00-\\x1F\\x7F]*$")
                put("maxLength", 4096)
                put("description", "Canonical root of the admitted live project.")
            },
        ),
        ServerSchemaProperty(
            "host",
            patternTextSchema(
                "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$",
                "Original live host incarnation.",
            ),
            required = false,
        ),
        ServerSchemaProperty(
            "epoch",
            buildJsonObject {
                put("type", "integer")
                put("minimum", 1)
                put("maximum", Long.MAX_VALUE)
                put("description", "Observed live content and model epoch, never a publication generation.")
            },
            required = false,
        ),
        ServerSchemaProperty(
            "content_view",
            constantSchema("SAVED_PSI_COMMITTED", "Saved and PSI-committed live content."),
        ),
        ServerSchemaProperty("version", integerSchema(1, 1, "Live evidence representation version."), required = false),
    )

internal fun sourceSnapshotSchema(basis: ServerReadEvidenceShape = ServerReadEvidenceShape.PUBLISHED): JsonObject =
    objectSchema(
        ServerSchemaProperty("canonical_root", textSchema("Canonical workspace root.")),
        *when (basis) {
            ServerReadEvidenceShape.PUBLISHED ->
                arrayOf(
                    ServerSchemaProperty("generation", integerSchema(0, description = "Semantic generation.")),
                    ServerSchemaProperty("source_state", textSchema("Workspace source-state identity.")),
                )
            ServerReadEvidenceShape.LIVE -> arrayOf(ServerSchemaProperty("live", liveReadEvidenceSchema()))
        },
        ServerSchemaProperty("file", textSchema("Exact workspace source file.")),
        ServerSchemaProperty("text_identity", textSchema("Committed document text identity.")),
        ServerSchemaProperty(
            "coordinate_unit",
            constantSchema("UTF16_CODE_UNIT", "Source coordinate unit."),
        ),
        ServerSchemaProperty("length", integerSchema(0, description = "Document UTF-16 length.")),
    )

private fun sourceSelectionSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty("selector", textSchema("Reusable exact source selector.")),
        ServerSchemaProperty("range", diagnosticRangeSchema()),
    )

internal fun sourceRegionSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty(
            "kind",
            enumSchema(
                listOf("ANCHOR", "DECLARATION", "CALLABLE_BODY", "CLASS_BODY", "FILE", "WINDOW"),
                "Established structural region kind.",
            ),
        ),
        ServerSchemaProperty("selection", sourceSelectionSchema()),
    )

internal fun sourceEntitySchema(): JsonObject =
    unionSchema(
        objectSchema(
            ServerSchemaProperty("type", constantSchema("DECLARATION", "Source entity kind.")),
            ServerSchemaProperty(
                "kind",
                enumSchema(
                    listOf("CLASSLIKE", "CONSTRUCTOR", "ENUM_ENTRY", "FUNCTION", "PROPERTY", "TYPE_ALIAS"),
                    "Declaration kind.",
                ),
            ),
            ServerSchemaProperty("name", textSchema("Declaration source name.")),
            ServerSchemaProperty(
                "visibility",
                enumSchema(
                    listOf("PUBLIC", "PROTECTED", "INTERNAL", "PRIVATE", "LOCAL"),
                    "Compiler-established visibility.",
                ),
            ),
            *sourceEntityCommonProperties(),
            ServerSchemaProperty("semantic_identity", sourceDeclarationSemanticIdentitySchema()),
        ),
        objectSchema(
            ServerSchemaProperty("type", constantSchema("VALUE_PARAMETER", "Source entity kind.")),
            ServerSchemaProperty("name", textSchema("Value-parameter name.")),
            *sourceEntityCommonProperties(),
        ),
        objectSchema(
            ServerSchemaProperty("type", constantSchema("CALL", "Source entity kind.")),
            *sourceEntityCommonProperties(),
            ServerSchemaProperty("callee", sourceSelectionSchema()),
            ServerSchemaProperty("target", sourceEntityTargetSchema()),
        ),
        objectSchema(
            ServerSchemaProperty("type", constantSchema("REFERENCE", "Source entity kind.")),
            ServerSchemaProperty("name", textSchema("Referenced source name.")),
            *sourceEntityCommonProperties(),
            ServerSchemaProperty("target", sourceEntityTargetSchema()),
        ),
    )

private fun sourceEntityCommonProperties(): Array<ServerSchemaProperty> =
    arrayOf(
        ServerSchemaProperty("nesting_depth", integerSchema(0, description = "Structural nesting depth.")),
        ServerSchemaProperty("parent_selector", textSchema("Exact structural parent selector.")),
        ServerSchemaProperty("selection", sourceSelectionSchema()),
    )

private fun sourceDeclarationSemanticIdentitySchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty("type", constantSchema("CANDIDATE", "Semantic identity state.")),
        ServerSchemaProperty("selector", textSchema("Resolvable declaration candidate selector.")),
    )

private fun sourceEntityTargetSchema(): JsonObject =
    unionSchema(
        objectSchema(
            ServerSchemaProperty("type", constantSchema("CANDIDATE", "Semantic target state.")),
            ServerSchemaProperty("selector", textSchema("Resolvable target candidate selector.")),
        ),
        objectSchema(
            ServerSchemaProperty("type", constantSchema("LOCAL", "Semantic target state.")),
            ServerSchemaProperty("selector", textSchema("Exact local source selector.")),
        ),
        objectSchema(
            ServerSchemaProperty("type", constantSchema("UNRESOLVED", "Semantic target state.")),
            ServerSchemaProperty(
                "reason",
                enumSchema(
                    listOf("NAME_NOT_FOUND", "AMBIGUOUS", "ERROR_TYPE", "UNSUPPORTED_TARGET"),
                    "Compiler-established unresolved reason.",
                ),
            ),
        ),
    )

internal fun sourceTextProjectionSchema(): JsonObject =
    unionSchema(
        objectSchema(ServerSchemaProperty("type", constantSchema("NOT_REQUESTED", "Text projection state."))),
        objectSchema(
            ServerSchemaProperty("type", constantSchema("RETURNED", "Text projection state.")),
            ServerSchemaProperty("selection", sourceSelectionSchema()),
            ServerSchemaProperty("text", sourceTextSchema()),
            ServerSchemaProperty(
                "lines",
                objectSchema(
                    ServerSchemaProperty("start_inclusive", integerSchema(1, description = "First one-based line.")),
                    ServerSchemaProperty("end_inclusive", integerSchema(1, description = "Last one-based line.")),
                ),
            ),
        ),
        objectSchema(
            ServerSchemaProperty("type", constantSchema("WITHHELD", "Text projection state.")),
            ServerSchemaProperty(
                "reason",
                enumSchema(
                    listOf("BYTE_LIMIT_REACHED", "PROVIDER_UNAVAILABLE"),
                    "Explicit reason source text was withheld.",
                ),
            ),
        ),
    )

private fun diagnosticQualificationSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty("continuation", textSchema("Retained same-basis diagnostic progress."), required = false),
        ServerSchemaProperty(
            "retention_failure",
            generatedOutputSchema(
                io.github.amichne.kast.protocol.contract.DiagnosticRetentionFailureDocument.serializer()
            ),
            required = false,
        ),
        ServerSchemaProperty(
            "known_diagnostic_count",
            integerSchema(0, description = "Known diagnostic count before result truncation."),
        ),
        ServerSchemaProperty(
            "result_limit_reached",
            buildJsonObject {
                put("type", "boolean")
                put("description", "Whether returned diagnostics were truncated by the request limit.")
            },
        ),
        ServerSchemaProperty(
            "analyzed_files",
            arraySchema(textSchema("Exact analyzed diagnostic source file.")),
        ),
        ServerSchemaProperty(
            "limitations",
            arraySchema(
                objectSchema(
                    ServerSchemaProperty("file", textSchema("Limited diagnostic source file.")),
                    ServerSchemaProperty(
                        "reason",
                        enumSchema(
                            listOf(
                                "FILE_UNAVAILABLE",
                                "OUTSIDE_SOURCE_CONTENT",
                                "INDEXING",
                                "PSI_UNAVAILABLE",
                                "UNSUPPORTED_FILE_KIND",
                                "UNSUPPORTED_DIAGNOSTIC",
                                "ANALYSIS_UNAVAILABLE",
                            ),
                            "Exact per-file diagnostic limitation.",
                        ),
                    ),
                )
            ),
        ),
    )

internal fun operationOutcomeVariant(
    operation: CanonicalOperation,
    status: String,
    vararg payload: ServerSchemaProperty,
): JsonObject = operationOutcomeVariant(operation, status, payload.toList())

internal fun operationOutcomeVariant(
    operation: CanonicalOperation,
    status: String,
    payload: List<ServerSchemaProperty>,
): JsonObject {
    val identity =
        listOf(
            ServerSchemaProperty("operation", constantSchema(operation.id.value, "Canonical operation identity.")),
            ServerSchemaProperty("status", constantSchema(status, "Canonical operation outcome.")),
        )
    val published = objectSchema(identity + payload)
    if (!operation.supportsLiveEvidence() || status !in setOf("COMPLETE", "PARTIAL")) return published
    val livePayload = payload.map { property ->
        when {
            operation == CanonicalOperation.SOURCE_READ && property.name == "content" ->
                ServerSchemaProperty("content", compactSourceContentSchema(ServerReadEvidenceShape.LIVE))
            operation == CanonicalOperation.SOURCE_READ && property.name == "snapshot" ->
                ServerSchemaProperty("snapshot", sourceSnapshotSchema(ServerReadEvidenceShape.LIVE))
            else -> property
        }
    }
    // The closed variants make top-level and nested Published/Live shapes mutually exclusive.
    return buildJsonObject {
        putJsonArray("oneOf") {
            add(published)
            add(objectSchema(identity + livePayload + ServerSchemaProperty("live", liveReadEvidenceSchema())))
        }
    }
}

private fun symbolSchema(): JsonObject =
    unionSchema(
        symbolVariantSchema("CLASSLIKE", classLikeCompilerSignatureSchema()),
        symbolVariantSchema("CONSTRUCTOR", functionCompilerSignatureSchema()),
        symbolVariantSchema("ENUM_ENTRY", enumEntryCompilerSignatureSchema()),
        symbolVariantSchema("FUNCTION", functionCompilerSignatureSchema()),
        symbolVariantSchema("PROPERTY", propertyCompilerSignatureSchema()),
        symbolVariantSchema("TYPE_ALIAS", typeAliasCompilerSignatureSchema()),
    )

private fun symbolVariantSchema(kind: String, signature: JsonObject): JsonObject =
    objectSchema(
        ServerSchemaProperty("selector", textSchema("Exact generation-bound selector.")),
        ServerSchemaProperty("kind", constantSchema(kind, "Compiler symbol kind.")),
        ServerSchemaProperty("name", textSchema("Source declaration name.")),
        ServerSchemaProperty("qualified_identity", textSchema("Compiler qualified identity.")),
        ServerSchemaProperty("file", textSchema("Exact source file.")),
        ServerSchemaProperty("range", sourceRangeSchema()),
        ServerSchemaProperty("compiler_evidence", compilerEvidenceSchema(signature)),
    )

private fun compilerEvidenceSchema(signature: JsonObject): JsonObject =
    objectSchema(
        ServerSchemaProperty("identity", compilerIdentitySchema()),
        ServerSchemaProperty("signature", signature),
    )

private fun functionCompilerSignatureSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty("type", constantSchema("FUNCTION", "Signature variant.")),
        ServerSchemaProperty("qualified_identity", textSchema("Compiler qualified identity.")),
        ServerSchemaProperty("receiver", compilerReceiverSchema()),
        ServerSchemaProperty("context_receivers", arraySchema(textSchema("Compiler type."))),
        ServerSchemaProperty("value_parameters", arraySchema(textSchema("Compiler type."))),
        ServerSchemaProperty(
            "type_parameter_count",
            integerSchema(0, description = "Exact type parameter count."),
        ),
    )

private fun propertyCompilerSignatureSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty("type", constantSchema("PROPERTY", "Signature variant.")),
        ServerSchemaProperty("qualified_identity", textSchema("Compiler qualified identity.")),
        ServerSchemaProperty("receiver", compilerReceiverSchema()),
        ServerSchemaProperty("context_receivers", arraySchema(textSchema("Compiler type."))),
        ServerSchemaProperty("return_type", textSchema("Canonical compiler return type.")),
    )

private fun typeAliasCompilerSignatureSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty("type", constantSchema("TYPE_ALIAS", "Signature variant.")),
        ServerSchemaProperty("qualified_identity", textSchema("Compiler qualified identity.")),
    )

private fun enumEntryCompilerSignatureSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty("type", constantSchema("ENUM_ENTRY", "Signature variant.")),
        ServerSchemaProperty("qualified_identity", textSchema("Compiler qualified identity.")),
    )

private fun classLikeCompilerSignatureSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty("type", constantSchema("CLASS_LIKE", "Signature variant.")),
        ServerSchemaProperty("qualified_identity", textSchema("Compiler qualified identity.")),
    )

private fun compilerIdentitySchema(): JsonObject = buildJsonObject {
    put("type", "string")
    put("pattern", "^canonical-signature-sha256-v1\\|[0-9a-f]{64}$")
    put("description", "Identity derived from the exact canonical compiler signature.")
}

private fun compilerReceiverSchema(): JsonObject =
    unionSchema(
        objectSchema(ServerSchemaProperty("type", constantSchema("ABSENT", "Receiver state."))),
        objectSchema(
            ServerSchemaProperty("type", constantSchema("PRESENT", "Receiver state.")),
            ServerSchemaProperty("compiler_type", textSchema("Canonical compiler receiver type.")),
        ),
    )

private fun relationFactSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty("meaning", relationSchema()),
        ServerSchemaProperty("source", symbolSchema()),
        ServerSchemaProperty("target", symbolSchema()),
        ServerSchemaProperty(
            "occurrence",
            objectSchema(
                ServerSchemaProperty("candidate_selector", textSchema("Occurrence candidate selector.")),
                ServerSchemaProperty("file", textSchema("Exact occurrence file.")),
                ServerSchemaProperty("range", sourceRangeSchema()),
            ),
        ),
        ServerSchemaProperty(
            "provenance",
            enumSchema(
                listOf("K2_AUTHORED_SOURCE", "K2_GENERATED_SOURCE", "K2_PROJECT_LIBRARY"),
                "Compiler and source-root provenance.",
            ),
        ),
        ServerSchemaProperty(
            "coverage",
            constantSchema("EXACT_COMPILER_CONFIRMED", "Per-edge compiler coverage proof."),
        ),
    )

private fun diagnosticSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty(
            "severity",
            enumSchema(listOf("ERROR", "WARNING", "INFO"), "Compiler diagnostic severity."),
        ),
        ServerSchemaProperty("code", textSchema("Compiler diagnostic code.")),
        ServerSchemaProperty("message", textSchema("Compiler diagnostic message.")),
        ServerSchemaProperty(
            "location",
            objectSchema(
                ServerSchemaProperty("candidate_selector", textSchema("Diagnostic candidate selector.")),
                ServerSchemaProperty("file", textSchema("Diagnostic source file.")),
                ServerSchemaProperty("range", diagnosticRangeSchema()),
            ),
        ),
    )

private fun symbolDiscoverySchema(): JsonObject =
    unionSchema(
        objectSchema(
            ServerSchemaProperty("type", constantSchema("FILE", "Discovery evidence variant.")),
            ServerSchemaProperty("candidate_selector", textSchema("Candidate selector.")),
            ServerSchemaProperty("name", textSchema("File name.")),
            ServerSchemaProperty("file", textSchema("Discovered file.")),
        ),
        objectSchema(
            ServerSchemaProperty(
                "type",
                constantSchema("DECLARATION", "Discovery evidence variant."),
            ),
            ServerSchemaProperty("candidate_selector", textSchema("Candidate selector.")),
            ServerSchemaProperty("kind", enumSchema(listOf("FILE", "CLASS", "SYMBOL"), "Kind.")),
            ServerSchemaProperty("name", textSchema("Declaration name.")),
            ServerSchemaProperty("file", textSchema("Declaration file.")),
            ServerSchemaProperty("offset", integerSchema(0, description = "Declaration offset.")),
        ),
        objectSchema(
            ServerSchemaProperty("type", constantSchema("TEXT_MATCH", "Discovery evidence variant.")),
            ServerSchemaProperty("candidate_selector", textSchema("Candidate selector.")),
            ServerSchemaProperty("query", textSchema("Matched query.")),
            ServerSchemaProperty("file", textSchema("Matched file.")),
            ServerSchemaProperty("range", sourceRangeSchema()),
        ),
    )

private fun sourceRangeSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty("start_inclusive", integerSchema(0, description = "Start offset.")),
        ServerSchemaProperty("end_exclusive", integerSchema(1, description = "Exclusive end offset.")),
    )

private fun diagnosticRangeSchema(): JsonObject =
    objectSchema(
        ServerSchemaProperty("start_inclusive", integerSchema(0, description = "Start offset.")),
        ServerSchemaProperty("end_exclusive", integerSchema(0, description = "Exclusive end offset.")),
    )

internal fun typeOnlyFailureSchema(type: String): JsonObject =
    objectSchema(ServerSchemaProperty("type", constantSchema(type, "Closed failure variant.")))

internal fun typedFailureSchema(type: String, field: String): JsonObject =
    objectSchema(
        ServerSchemaProperty("type", constantSchema(type, "Closed failure variant.")),
        ServerSchemaProperty(field, textSchema("Finite failure evidence.")),
    )

internal fun objectSchema(vararg properties: ServerSchemaProperty): JsonObject = objectSchema(properties.toList())

internal fun objectSchema(properties: List<ServerSchemaProperty>): JsonObject =
    objectSchemaWithRequired(properties.filter { it.required }.map { it.name }.toSet(), *properties.toTypedArray())

internal fun objectSchemaWithRequired(
    required: Set<String>,
    vararg properties: ServerSchemaProperty,
): JsonObject = buildJsonObject {
    require(required.all { requiredName -> properties.any { it.name == requiredName } })
    put("type", "object")
    put("additionalProperties", false)
    putJsonObject("properties") {
        properties.forEach { property -> put(property.name, property.schema) }
    }
    putJsonArray("required") {
        properties
            .filter { it.name in required }
            .forEach { property ->
                add(JsonPrimitive(property.name))
            }
    }
}

internal fun unionSchema(vararg variants: JsonObject): JsonObject = unionSchema(variants.toList())

internal fun unionSchema(variants: List<JsonObject>): JsonObject = buildJsonObject {
    putJsonArray("anyOf") {
        variants.forEach(::add)
    }
}

internal fun nullableSchema(value: JsonObject): JsonObject =
    unionSchema(
        value,
        buildJsonObject { put("type", "null") },
    )

internal fun arraySchema(item: JsonObject): JsonObject = buildJsonObject {
    put("type", "array")
    put("items", item)
    put("maxItems", MAXIMUM_PROTOCOL_COUNT)
}

internal fun nonEmptyArraySchema(item: JsonObject): JsonObject = buildJsonObject {
    put("type", "array")
    put("items", item)
    put("minItems", 1)
    put("maxItems", MAXIMUM_PROTOCOL_COUNT)
}

internal fun uniqueArraySchema(item: JsonObject): JsonObject = buildJsonObject {
    put("type", "array")
    put("items", item)
    put("uniqueItems", true)
    put("maxItems", MAXIMUM_PROTOCOL_COUNT)
}

internal fun uniqueNonEmptyArraySchema(item: JsonObject): JsonObject = buildJsonObject {
    put("type", "array")
    put("items", item)
    put("uniqueItems", true)
    put("minItems", 1)
    put("maxItems", MAXIMUM_PROTOCOL_COUNT)
}

internal fun finiteArraySchema(item: JsonObject): JsonObject = buildJsonObject {
    put("type", "array")
    put("items", item)
}

internal fun textSchema(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("minLength", 1)
    put("maxLength", MAXIMUM_PROTOCOL_TEXT_LENGTH)
    put("description", description)
}

internal fun sourceTextSchema(): JsonObject = buildJsonObject {
    put("type", "string")
    put("maxLength", MAXIMUM_PROTOCOL_TEXT_LENGTH)
    put("description", "Exact normalized source text; empty files remain valid.")
}

internal fun patternTextSchema(pattern: String, description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("minLength", 1)
    put("maxLength", MAXIMUM_PROTOCOL_TEXT_LENGTH)
    put("pattern", pattern)
    put("description", description)
}

internal fun booleanSchema(description: String): JsonObject = buildJsonObject {
    put("type", "boolean")
    put("description", description)
}

internal fun workspaceFileSchema(): JsonObject = buildJsonObject {
    put("type", "string")
    put("minLength", 1)
    put("maxLength", MAXIMUM_WORKSPACE_FILE_LENGTH)
    put("description", "Workspace-relative file path.")
}

internal fun sha256Schema(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("pattern", "^[0-9a-f]{64}$")
    put("description", description)
}

internal fun uuidSchema(description: String): JsonObject =
    patternTextSchema(
        "^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$",
        description,
    )

internal fun countSchema(description: String): JsonObject =
    integerSchema(
        minimum = 1,
        maximum = MAXIMUM_PROTOCOL_COUNT,
        description = description,
    )

internal fun integerSchema(
    minimum: Int,
    maximum: Int? = null,
    description: String,
): JsonObject = buildJsonObject {
    put("type", "integer")
    put("minimum", minimum)
    maximum?.let { put("maximum", it) }
    put("description", description)
}

internal fun constantSchema(value: String, description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("const", value)
    put("description", description)
}

internal fun enumSchema(values: List<String>, description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
    put("enum", buildJsonArray { values.forEach { add(JsonPrimitive(it)) } })
}

private fun relationSchema(): JsonObject =
    enumSchema(
        values =
            listOf(
                "REFERENCES",
                "CALLERS",
                "CALLEES",
                "IMPLEMENTATIONS",
                "INHERITORS",
                "OVERRIDES",
                "TYPE_USES",
            ),
        description = "One canonical Kast semantic relation.",
    )

internal fun executionBudgetProperty() =
    ServerSchemaProperty(
        "execution_budget",
        nullableSchema(
            generatedOutputSchema(io.github.amichne.kast.protocol.contract.ExecutionBudgetReport.serializer())
        ),
        required = false,
    )

private fun readRecoveryActionProperty(): ServerSchemaProperty =
    ServerSchemaProperty(
        "next_action",
        generatedOutputSchema(io.github.amichne.kast.protocol.contract.ReadRecoveryAction.serializer()),
    )

private fun readRecoveryActionProperties(operation: CanonicalOperation): Array<ServerSchemaProperty> =
    when (operation) {
        CanonicalOperation.SOURCE_READ -> arrayOf(readRecoveryActionProperty())
        CanonicalOperation.DIAGNOSTIC_CHECK ->
            arrayOf(
                ServerSchemaProperty(
                    "next_action",
                    generatedOutputSchema(
                        io.github.amichne.kast.protocol.contract.DiagnosticRecoveryAction.serializer()
                    ),
                )
            )
        else -> emptyArray()
    }

internal fun referenceAcquisitionsProperty() =
    ServerSchemaProperty(
        "reference_acquisitions",
        generatedOutputSchema(io.github.amichne.kast.protocol.contract.ReadReferenceAcquisitions.serializer()),
        required = false,
    )
