@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.DiagnosticCheckResult
import io.github.amichne.kast.protocol.contract.DiagnosticDocument
import io.github.amichne.kast.protocol.contract.DiagnosticLocationDocument
import io.github.amichne.kast.protocol.contract.DiagnosticRangeDocument
import io.github.amichne.kast.protocol.contract.DiagnosticSeverityDocument
import io.github.amichne.kast.protocol.contract.ProtocolCount
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class DiagnosticCheckResultDocument(
    val diagnostics: List<DiagnosticWireDocument>,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val progress: io.github.amichne.kast.protocol.contract.DiagnosticProgressDocument? = null,
)

@Serializable
internal data class DiagnosticWireDocument(
    val severity: DiagnosticSeverityWireDocument,
    val code: String,
    val message: String,
    val location: DiagnosticLocationWireDocument,
)

@Serializable
internal data class DiagnosticLocationWireDocument(
    @SerialName("candidate_selector") val candidateSelector: String,
    val file: String,
    val range: DiagnosticRangeWireDocument,
)

@Serializable
internal data class DiagnosticRangeWireDocument(
    @SerialName("start_inclusive") val startInclusive: Int,
    @SerialName("end_exclusive") val endExclusive: Int,
)

@Serializable
internal enum class DiagnosticSeverityWireDocument {
    ERROR,
    WARNING,
    INFO,
}

@Serializable
internal enum class RelationKindWireDocument {
    REFERENCES,
    CALLERS,
    CALLEES,
    IMPLEMENTATIONS,
    INHERITORS,
    OVERRIDES,
    SUPERS,
    TYPE_USES,
}

@Serializable
internal enum class RelationLimitationWireDocument {
    RESULT_LIMIT_REACHED,
    BYTE_LIMIT_REACHED,
    WORK_LIMIT_REACHED,
    TIME_LIMIT_REACHED,
    CANDIDATE_LIMIT_REACHED,
    RETENTION_LIMIT_REACHED,
    PARTITION_INVENTORY_UNAVAILABLE,
    DUMB_MODE_TRANSITION,
    UNRESOLVED_TARGET,
    UNSUPPORTED_ITEM,
    PROVIDER_FAILURE,
    PROVIDER_INCOMPLETE,
    PROVIDER_STALLED,
}

@Serializable
internal enum class TraversalLimitationWireDocument {
    RECORD_LIMIT_REACHED,
    BYTE_LIMIT_REACHED,
    WORK_LIMIT_REACHED,
    TIME_LIMIT_REACHED,
    DEPTH_LIMIT_REACHED,
    DEPTH_REPRESENTATION_EXHAUSTED,
    FRONTIER_LIMIT_REACHED,
    ONE_HOP_INCOMPLETE,
    NO_PROGRESS,
}

@Serializable
internal data class DiagnosticCheckQualificationWireDocument(
    @SerialName("known_diagnostic_count") val knownDiagnosticCount: Int,
    @SerialName("result_limit_reached") val resultLimitReached: Boolean,
    @SerialName("analyzed_files") val analyzedFiles: List<String>,
    val limitations: List<DiagnosticLimitationWireDocument>,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val continuation: io.github.amichne.kast.protocol.contract.ProtocolText? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("retention_failure")
    val retentionFailure: io.github.amichne.kast.protocol.contract.DiagnosticRetentionFailureDocument? = null,
)

@Serializable
internal data class DiagnosticLimitationWireDocument(
    val file: String,
    val reason: DiagnosticLimitationReasonWireDocument,
)

@Serializable
internal enum class DiagnosticLimitationReasonWireDocument {
    FILE_UNAVAILABLE,
    OUTSIDE_SOURCE_CONTENT,
    INDEXING,
    PSI_UNAVAILABLE,
    UNSUPPORTED_FILE_KIND,
    UNSUPPORTED_DIAGNOSTIC,
    ANALYSIS_UNAVAILABLE,
    MODULE_JDK_UNDECLARED,
    MODULE_JDK_UNREGISTERED,
    MODULE_JDK_NOT_JAVA,
    MODULE_JDK_WITHOUT_CLASSES,
}

@Serializable
internal enum class DiagnosticCheckRejectionWireDocument {
    PUBLICATION_OWNER_RETIRED,
    PUBLICATION_CLAIM_UNAVAILABLE,
    PUBLICATION_EXPIRED,
    PUBLICATION_DEPENDENCY_UNAVAILABLE,
    PUBLICATION_PAGE_MISMATCH,
    PUBLICATION_NON_ADVANCING,
    PUBLICATION_INVALID_FITTED_PAGE,
    CONTINUATION_IN_USE,
    ENUMERATION_INDEX_MODE_UNSUPPORTED,
    EXECUTION_TIME_GRANT_TOO_SMALL,
    CONTINUATION_UNAVAILABLE,
    CONTINUATION_REQUEST_MISMATCH,
    STALE_CONTINUATION,
    CONTINUATION_CAPACITY_EXCEEDED,
    ENUMERATION_WORK_GRANT_TOO_SMALL,
    ENUMERATION_TIME_GRANT_TOO_SMALL,
    ENUMERATION_RETENTION_EXCEEDED,
    COMPILER_UNIT_GRANT_TOO_SMALL,
    COMPILER_CONTRACT_VIOLATION,
    WORKSPACE_INDEX_UNAVAILABLE,
    WORKSPACE_ROOT_MISMATCH,
    STALE_GENERATION,
    OUTPUT_GRANT_TOO_SMALL,
    WORKSPACE_NOT_READY,
    SCOPE_REJECTED,
    SCOPE_EMPTY,
    SCOPE_PATH_ABSENT,
    SCOPE_LIMIT_EXCEEDED,
    SCOPE_UNAVAILABLE,
}

internal fun DiagnosticCheckResult.toReadDocument(): DiagnosticCheckResultDocument =
    DiagnosticCheckResultDocument(diagnostics.values.map { it.toWireDocument() }, progress)

/**
 * Proof transition: `DiagnosticCheckResultDocument -> DiagnosticCheckResult`.
 *
 * Establishes a bounded list of refined diagnostic text. [WireDocumentConversion.Rejected] is the closed expected
 * failure. Raw strings are extracted only in this wire adapter.
 */
internal fun DiagnosticCheckResultDocument.toContract(): WireDocumentConversion<DiagnosticCheckResult> =
    diagnostics
        .convertEach { it.toContract() }
        .flatMapConverted { values ->
            BoundedProtocolList.create(values).toWireDocumentConversion()
        }
        .mapConverted { DiagnosticCheckResult(it, progress) }

private fun DiagnosticDocument.toWireDocument(): DiagnosticWireDocument =
    DiagnosticWireDocument(
        severity = severity.toWireDocument(),
        code = code.value,
        message = message.value,
        location =
            DiagnosticLocationWireDocument(
                location.candidateSelector.value,
                location.file.value,
                DiagnosticRangeWireDocument(
                    location.range.startInclusive.value,
                    location.range.endExclusive.value,
                ),
            ),
    )

private fun DiagnosticWireDocument.toContract(): WireDocumentConversion<DiagnosticDocument> =
    combineConverted(
        code.protocolText(),
        message.protocolText(),
        location.toContract(),
    ) { code, message, location ->
        DiagnosticDocument(severity.toContract(), code, message, location)
    }

private fun DiagnosticLocationWireDocument.toContract(): WireDocumentConversion<DiagnosticLocationDocument> =
    combineConverted(
        candidateSelector.protocolText(),
        file.protocolText(),
        range.toContract(),
        ::DiagnosticLocationDocument,
    )

private fun DiagnosticRangeWireDocument.toContract(): WireDocumentConversion<DiagnosticRangeDocument> =
    combineConverted(
            ProtocolOffset.parse(startInclusive).toWireDocumentConversion(),
            ProtocolOffset.parse(endExclusive).toWireDocumentConversion(),
        ) { start, end ->
            start to end
        }
        .flatMapConverted { (start, end) ->
            DiagnosticRangeDocument.create(start, end).toWireDocumentConversion()
        }

private fun DiagnosticSeverityDocument.toWireDocument(): DiagnosticSeverityWireDocument =
    when (this) {
        DiagnosticSeverityDocument.ERROR -> DiagnosticSeverityWireDocument.ERROR
        DiagnosticSeverityDocument.WARNING -> DiagnosticSeverityWireDocument.WARNING
        DiagnosticSeverityDocument.INFO -> DiagnosticSeverityWireDocument.INFO
    }

private fun DiagnosticSeverityWireDocument.toContract(): DiagnosticSeverityDocument =
    when (this) {
        DiagnosticSeverityWireDocument.ERROR -> DiagnosticSeverityDocument.ERROR
        DiagnosticSeverityWireDocument.WARNING -> DiagnosticSeverityDocument.WARNING
        DiagnosticSeverityWireDocument.INFO -> DiagnosticSeverityDocument.INFO
    }

/**
 * Proof transition: `String -> ProtocolText`.
 *
 * Establishes non-blank bounded protocol text. [WireDocumentConversion.Rejected] is the closed expected failure. Raw
 * extraction is permitted only in generated document conversion.
 */
private fun String.protocolText(): WireDocumentConversion<ProtocolText> =
    ProtocolText.parse(this).toWireDocumentConversion()

/**
 * Proof transition: `Int -> ProtocolCount`.
 *
 * Establishes a positive count within the public protocol bound. [WireDocumentConversion.Rejected] is the closed
 * expected failure. Raw extraction is permitted only in generated document conversion.
 */
private fun Int.protocolCount(): WireDocumentConversion<ProtocolCount> =
    ProtocolCount.parse(this).toWireDocumentConversion()
