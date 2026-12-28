package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.isMovedPublicRead
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRunDocument
import io.github.amichne.kast.protocol.contract.DiagnosticCheckRejection
import io.github.amichne.kast.protocol.contract.QuerySemanticHeaderDocumentCoverageType
import io.github.amichne.kast.protocol.contract.QuerySemanticHeaderDocumentOriginalOutcome
import io.github.amichne.kast.protocol.contract.ReadRejectionOrigin
import io.github.amichne.kast.protocol.contract.ReadResumeActionDocument
import io.github.amichne.kast.protocol.contract.rejectionOrigin
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalSourceReadCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.QueryPresentationHeaderDocument
import io.github.amichne.kast.protocol.wire.presentation.QueryPresentationHeaderStop
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

@Suppress("MagicNumber") // Published shell status constants.
internal enum class PublicShellExit(val code: Int) {
    COMPLETE(0),
    DEFECT(1),
    INPUT(2),
    WORKSPACE(3),
    RUNTIME(4),
    IO(5),
    PROTOCOL(6),
    BOOTSTRAP(9),
    SEMANTIC(10),
    DELIVERY(11),
    /** A rule check found a violation. The check itself worked, so no other status fits. */
    RULE_VIOLATED(12),
    ELAPSED(124),
    INTERRUPTED(130),
    TERMINATED(143),
}

internal enum class PublicElapsedGrant {
    ABSENT,
    EXPLICIT,
}

/** Called only after the shared RPC result owner admits the complete canonical document. */
internal fun classifyPublicReply(
    reply: ToolRpcReply,
    grant: PublicElapsedGrant = PublicElapsedGrant.ABSENT,
): PublicShellExit =
    when (reply) {
        is ToolRpcReply.Catalog -> PublicShellExit.COMPLETE
        is ToolRpcReply.Rejected ->
            when (reply.failure) {
                ToolRpcFailure.INVALID_COMMAND,
                ToolRpcFailure.REQUEST_TOO_LARGE,
                ToolRpcFailure.UNKNOWN_TOOL,
                ToolRpcFailure.INVALID_ARGUMENTS,
                ToolRpcFailure.QUERY_SESSION_TRANSITION_REJECTED -> PublicShellExit.INPUT
                ToolRpcFailure.OUT_OF_SCOPE -> PublicShellExit.WORKSPACE
                ToolRpcFailure.INSTALLATION_STOPPED,
                ToolRpcFailure.CATALOG_UNAVAILABLE -> PublicShellExit.RUNTIME
                ToolRpcFailure.OBSERVATION_UNAVAILABLE,
                ToolRpcFailure.INVOCATION_FAILED -> PublicShellExit.DEFECT
                ToolRpcFailure.INVALID_RESULT -> PublicShellExit.PROTOCOL
            }
        is ToolRpcReply.Complete -> classifyDocument(reply.document, grant)
        is ToolRpcReply.Qualified -> classifyDocument(reply.document, grant)
        is ToolRpcReply.RejectedDocument ->
            if (isMovedPublicRead(reply.document)) PublicShellExit.SEMANTIC else classifyDocument(reply.document, grant)
    }

/**
 * A controlled edit answers with one change run document. Only a verified receipt completes; a planning, apply or
 * recovery failure is a semantic failure that keeps its recovery evidence. Other replies, such as a boundary or input
 * rejection, keep the shared classification.
 */
internal fun classifyChangeReply(reply: ToolRpcReply): PublicShellExit {
    val document =
        when (reply) {
            is ToolRpcReply.Complete -> reply.document
            is ToolRpcReply.RejectedDocument -> reply.document
            is ToolRpcReply.Qualified -> return PublicShellExit.PROTOCOL
            is ToolRpcReply.Catalog,
            is ToolRpcReply.Rejected -> return classifyPublicReply(reply)
        }
    val run =
        try {
            classificationJson.decodeFromJsonElement(ChangeRunDocument.serializer(), document)
        } catch (_: SerializationException) {
            return classifyPublicReply(reply)
        } catch (_: IllegalArgumentException) {
            return classifyPublicReply(reply)
        }
    return when (run) {
        is ChangeRunDocument.Complete ->
            if (reply is ToolRpcReply.Complete) PublicShellExit.COMPLETE else PublicShellExit.PROTOCOL
        is ChangeRunDocument.Rejected ->
            if (reply is ToolRpcReply.RejectedDocument) PublicShellExit.SEMANTIC else PublicShellExit.PROTOCOL
    }
}

/**
 * Whether a rejected document is an admitted semantic answer: a query, source read, or diagnostic check that reports
 * its own rejection. Host, boundary, runtime, and moved-read documents are failure evidence, not answers.
 */
internal fun isSemanticRejection(document: JsonObject): Boolean =
    !isMovedPublicRead(document) &&
        try {
            val facts = classificationJson.decodeFromJsonElement<PublicAnswerFacts>(document)
            facts.operation != null &&
                facts.status == io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.REJECTED
        } catch (_: SerializationException) {
            false
        }

private fun classifyDocument(document: JsonObject, grant: PublicElapsedGrant): PublicShellExit =
    try {
        val shape = classificationJson.decodeFromJsonElement<PublicOutcomeShape>(document)
        when (shape.type) {
            PublicOutcomeType.HOST_REJECTED ->
                classifyPublicHostRejection(classificationJson.decodeFromJsonElement(document))
            PublicOutcomeType.HEADER -> classifyHeader(classificationJson.decodeFromJsonElement(document), grant)
            null -> shape.boundary?.let(::classifyBoundary) ?: classifyOperation(document, grant)
        }
    } catch (_: SerializationException) {
        PublicShellExit.PROTOCOL
    }

private fun classifyBoundary(category: PublicFailureCategory): PublicShellExit =
    when (category) {
        PublicFailureCategory.USAGE -> PublicShellExit.INPUT
        PublicFailureCategory.ROOT -> PublicShellExit.WORKSPACE
        PublicFailureCategory.RUNTIME,
        PublicFailureCategory.MANAGED_WORKSPACE,
        PublicFailureCategory.MANAGED_PREPARATION -> PublicShellExit.RUNTIME
        PublicFailureCategory.TRANSPORT -> PublicShellExit.IO
        PublicFailureCategory.PROTOCOL -> PublicShellExit.PROTOCOL
        PublicFailureCategory.BOOTSTRAP -> PublicShellExit.BOOTSTRAP
    }

private fun classifyOperation(document: JsonObject, grant: PublicElapsedGrant): PublicShellExit =
    when (classificationJson.decodeFromJsonElement<PublicOperationFacts>(document).operation) {
        PublicSemanticOperation.QUERY ->
            classifySemantic(CanonicalQueryCliDocuments.classificationFacts(document), grant)
        PublicSemanticOperation.SOURCE ->
            classifySource(CanonicalSourceReadCliDocuments.classificationFacts(document), grant)
        PublicSemanticOperation.DIAGNOSTIC -> {
            val facts = classificationJson.decodeFromJsonElement<PublicDiagnosticFacts>(document)
            when (facts.status) {
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.COMPLETE -> PublicShellExit.COMPLETE
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.PARTIAL -> PublicShellExit.SEMANTIC
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.REJECTED ->
                    classifyRejection(facts.reason?.rejectionOrigin())
            }
        }
        // The check answers whether every rule applies. A set or manifest that it rejects is that answer.
        PublicSemanticOperation.DECLARED_EFFECTS ->
            when (classificationJson.decodeFromJsonElement<PublicDeclaredEffectsFacts>(document).status) {
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.COMPLETE -> PublicShellExit.COMPLETE
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.PARTIAL,
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.REJECTED -> PublicShellExit.SEMANTIC
            }
        PublicSemanticOperation.CALL_REPLACEMENT -> {
            val facts = classificationJson.decodeFromJsonElement<PublicCallReplacementFacts>(document)
            when (facts.status) {
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.COMPLETE -> PublicShellExit.COMPLETE
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.PARTIAL -> PublicShellExit.SEMANTIC
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.REJECTED ->
                    classifyRejection(facts.cause?.rejectionOrigin())
            }
        }
        PublicSemanticOperation.EDIT_RESTORE -> {
            val facts = classificationJson.decodeFromJsonElement<PublicEditRestoreFacts>(document)
            when (facts.status) {
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.COMPLETE -> PublicShellExit.COMPLETE
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.PARTIAL -> PublicShellExit.SEMANTIC
                io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus.REJECTED ->
                    classifyRejection(facts.cause?.rejectionOrigin())
            }
        }
        null -> classifyReadRejection(document, grant)
    }

/** Status 10 is only for an answer that Kast did not prove. A rejection without a cause breaks the contract. */
internal fun classifyRejection(origin: ReadRejectionOrigin?): PublicShellExit =
    when (origin) {
        ReadRejectionOrigin.REQUEST -> PublicShellExit.INPUT
        ReadRejectionOrigin.PROOF -> PublicShellExit.SEMANTIC
        null -> PublicShellExit.PROTOCOL
    }

private fun classifyReadRejection(document: JsonObject, grant: PublicElapsedGrant): PublicShellExit =
    when (classificationJson.decodeFromJsonElement<PublicReadFailureFacts>(document).failure) {
        PublicReadFailure.BUDGET_EXCEEDED ->
            when (classificationJson.decodeFromJsonElement<PublicReadRejectionFacts>(document).detail.cause) {
                PublicReadCause.CALLER_TIMEOUT -> grant.expiredExit()
            }
        // The caller's time ended in the reader queue; it is the same elapsed outcome with a distinct reason.
        PublicReadFailure.READER_WAIT_EXPIRED -> grant.expiredExit()
    }

private fun PublicElapsedGrant.expiredExit(): PublicShellExit =
    when (this) {
        PublicElapsedGrant.EXPLICIT -> PublicShellExit.ELAPSED
        PublicElapsedGrant.ABSENT -> PublicShellExit.SEMANTIC
    }

private fun classifyHeader(header: QueryPresentationHeaderDocument, grant: PublicElapsedGrant): PublicShellExit {
    if (!header.hasConsistentOutcome()) return PublicShellExit.PROTOCOL
    // The header contract carries interpretation text. Refine its finite public values before policy.
    val interpretation =
        when (header.semantic.completion.interpretation?.value) {
            null -> null
            "QUERY_RESULT" -> PublicHeaderInterpretation.QUERY_RESULT
            "SOURCE_RELATIONSHIPS" -> PublicHeaderInterpretation.SOURCE_RELATIONSHIPS
            "POLICY_REJECTED_EVIDENCE" -> PublicHeaderInterpretation.POLICY_REJECTED_EVIDENCE
            else -> return PublicShellExit.PROTOCOL
        }
    if (grant == PublicElapsedGrant.EXPLICIT && header.semantic.blockers.stop?.value == "TIME_LIMIT_REACHED")
        return PublicShellExit.ELAPSED
    if (
        interpretation == PublicHeaderInterpretation.POLICY_REJECTED_EVIDENCE ||
            header.semantic.coverage.type == QuerySemanticHeaderDocumentCoverageType.PARTIAL
    )
        return PublicShellExit.SEMANTIC
    return classifyHeaderDelivery(header)
}

private fun classifyHeaderDelivery(header: QueryPresentationHeaderDocument): PublicShellExit =
    when (header.semantic.originalOutcome) {
        QuerySemanticHeaderDocumentOriginalOutcome.PARTIAL,
        QuerySemanticHeaderDocumentOriginalOutcome.REJECTED,
        QuerySemanticHeaderDocumentOriginalOutcome.REJECTED_DOCUMENT -> PublicShellExit.SEMANTIC
        QuerySemanticHeaderDocumentOriginalOutcome.COMPLETE ->
            when (header.deliveryStop) {
                QueryPresentationHeaderStop.BYTE_LIMIT -> PublicShellExit.DELIVERY
                QueryPresentationHeaderStop.DETAIL_SECTION ->
                    if (header.detail == null) PublicShellExit.DELIVERY else PublicShellExit.COMPLETE
            }
    }

@Serializable
private data class PublicAnswerFacts(
    val operation: PublicSemanticOperation? = null,
    val status: io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus? = null,
)

@Serializable private data class PublicOperationFacts(val operation: PublicSemanticOperation? = null)

@Serializable
private data class PublicDiagnosticFacts(
    val status: io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus,
    val reason: DiagnosticCheckRejection? = null,
)

@Serializable
private data class PublicDeclaredEffectsFacts(
    val status: io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus
)

@Serializable
private data class PublicCallReplacementFacts(
    val status: io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus,
    val cause: CallReplacementPlanRejection? = null,
)

@Serializable
private data class PublicEditRestoreFacts(
    val status: io.github.amichne.kast.protocol.wire.presentation.ReadOutcomeStatus,
    val cause: ChangeRestoreRejection? = null,
)

/** Recognizes the host's caller timeout before an operation document exists; other shapes fail closed. */
@Serializable private data class PublicReadFailureFacts(val failure: PublicReadFailure)

@Serializable private data class PublicReadRejectionFacts(val detail: PublicReadRejectionDetail)

@Serializable private data class PublicReadRejectionDetail(val cause: PublicReadCause)

@Serializable
private enum class PublicReadFailure {
    BUDGET_EXCEEDED,
    READER_WAIT_EXPIRED,
}

@Serializable
private enum class PublicReadCause {
    CALLER_TIMEOUT
}

@Serializable
private enum class PublicSemanticOperation {
    @SerialName("query.run") QUERY,
    @SerialName("source.read") SOURCE,
    @SerialName("diagnostic.check") DIAGNOSTIC,
    @SerialName("declared-effects.check") DECLARED_EFFECTS,
    @SerialName("call-replacement.plan") CALL_REPLACEMENT,
    @SerialName("change.restore") EDIT_RESTORE,
}

/** Narrow typed projections of schema-admitted results. They neither rewrite nor remove output fields. */
@Serializable
private data class PublicOutcomeShape(val type: PublicOutcomeType? = null, val boundary: PublicFailureCategory? = null)

@Serializable
private enum class PublicOutcomeType {
    @SerialName("QUERY_PRESENTATION_HEADER") HEADER,
    HOST_REJECTED,
}

@Serializable
private enum class PublicFailureCategory {
    USAGE,
    ROOT,
    RUNTIME,
    TRANSPORT,
    PROTOCOL,
    BOOTSTRAP,
    MANAGED_WORKSPACE,
    MANAGED_PREPARATION,
}

private enum class PublicHeaderInterpretation {
    QUERY_RESULT,
    SOURCE_RELATIONSHIPS,
    POLICY_REJECTED_EVIDENCE,
}

internal fun classifyResumeAction(action: ReadResumeActionDocument): PublicShellExit =
    when (action) {
        ReadResumeActionDocument.RESUME -> PublicShellExit.COMPLETE
        ReadResumeActionDocument.INCREASE_EXECUTION_BUDGET -> PublicShellExit.DELIVERY
    }

private val classificationJson = Json { ignoreUnknownKeys = true }
