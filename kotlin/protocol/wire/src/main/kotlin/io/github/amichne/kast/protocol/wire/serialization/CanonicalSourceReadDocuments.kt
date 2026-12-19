@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.evidence.read.SnapshotFields
import io.github.amichne.kast.protocol.contract.SourceDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.SourceDeclarationVisibilityDocument
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class SourceReadResultWireDocument(
    val snapshot: SourceSnapshotWireDocument,
    val region: SourceRegionWireDocument,
    val entities: List<SourceEntityWireDocument>,
    val text: SourceTextProjectionWireDocument,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("execution_budget")
    val executionBudget: io.github.amichne.kast.protocol.contract.ExecutionBudgetReport? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @kotlinx.serialization.SerialName("reference_acquisitions")
    val referenceAcquisitions: io.github.amichne.kast.protocol.contract.ReadReferenceAcquisitions? = null,
)

internal typealias SourceSnapshotWireDocument =
    SnapshotFields<String, SourceCoordinateUnitWireDocument, LiveEvidenceDocument>

@Serializable
enum class SourceCoordinateUnitWireDocument {
    UTF16_CODE_UNIT
}

@Serializable
internal data class SourceSelectionRangeWireDocument(
    @SerialName("start_inclusive") val startInclusive: Int,
    @SerialName("end_exclusive") val endExclusive: Int,
)

@Serializable
internal data class SourceSelectionWireDocument(
    val selector: String,
    val range: SourceSelectionRangeWireDocument,
)

@Serializable
internal data class SourceRegionWireDocument(
    val kind: SourceRegionKindWireDocument,
    val selection: SourceSelectionWireDocument,
)

@Serializable
enum class SourceRegionKindWireDocument {
    ANCHOR,
    DECLARATION,
    CALLABLE_BODY,
    CLASS_BODY,
    FILE,
    WINDOW,
}

@Serializable
internal sealed interface SourceDeclarationSemanticIdentityWireDocument {
    @Serializable
    @SerialName("CANDIDATE")
    data class Candidate(val selector: String) : SourceDeclarationSemanticIdentityWireDocument
}

@Serializable
internal sealed interface SourceEntityTargetWireDocument {
    @Serializable @SerialName("CANDIDATE") data class Candidate(val selector: String) : SourceEntityTargetWireDocument

    @Serializable @SerialName("LOCAL") data class Local(val selector: String) : SourceEntityTargetWireDocument

    @Serializable
    @SerialName("UNRESOLVED")
    data class Unresolved(val reason: SourceUnresolvedReasonWireDocument) : SourceEntityTargetWireDocument
}

@Serializable
enum class SourceUnresolvedReasonWireDocument {
    NAME_NOT_FOUND,
    AMBIGUOUS,
    ERROR_TYPE,
    UNSUPPORTED_TARGET,
}

@Serializable
internal sealed interface SourceEntityWireDocument {
    @Serializable
    @SerialName("DECLARATION")
    data class Declaration(
        val kind: SourceDeclarationKindDocument,
        val name: String,
        val visibility: SourceDeclarationVisibilityDocument,
        @SerialName("nesting_depth") val nestingDepth: Int,
        @SerialName("parent_selector") val parentSelector: String,
        val selection: SourceSelectionWireDocument,
        @SerialName("semantic_identity") val semanticIdentity: SourceDeclarationSemanticIdentityWireDocument,
    ) : SourceEntityWireDocument

    @Serializable
    @SerialName("VALUE_PARAMETER")
    data class ValueParameter(
        val name: String,
        @SerialName("nesting_depth") val nestingDepth: Int,
        @SerialName("parent_selector") val parentSelector: String,
        val selection: SourceSelectionWireDocument,
    ) : SourceEntityWireDocument

    @Serializable
    @SerialName("CALL")
    data class Call(
        @SerialName("nesting_depth") val nestingDepth: Int,
        @SerialName("parent_selector") val parentSelector: String,
        val selection: SourceSelectionWireDocument,
        val callee: SourceSelectionWireDocument,
        val target: SourceEntityTargetWireDocument,
    ) : SourceEntityWireDocument

    @Serializable
    @SerialName("REFERENCE")
    data class Reference(
        val name: String,
        @SerialName("nesting_depth") val nestingDepth: Int,
        @SerialName("parent_selector") val parentSelector: String,
        val selection: SourceSelectionWireDocument,
        val target: SourceEntityTargetWireDocument,
    ) : SourceEntityWireDocument
}

@Serializable
internal sealed interface SourceTextProjectionWireDocument {
    @Serializable @SerialName("NOT_REQUESTED") data object NotRequested : SourceTextProjectionWireDocument

    @Serializable
    @SerialName("RETURNED")
    data class Returned(
        val selection: SourceSelectionWireDocument,
        val text: String,
        val lines: SourceLineRangeWireDocument,
    ) : SourceTextProjectionWireDocument

    @Serializable
    @SerialName("WITHHELD")
    data class Withheld(val reason: SourceTextWithheldReasonWireDocument) : SourceTextProjectionWireDocument
}

@Serializable
enum class SourceTextWithheldReasonWireDocument {
    BYTE_LIMIT_REACHED,
    PROVIDER_UNAVAILABLE,
}

@Serializable
internal data class SourceReadQualificationWireDocument(
    @SerialName("known_minimum_entity_count") val knownMinimumEntityCount: Int,
    val limitations: List<SourceReadLimitationWireDocument>,
    val progress: io.github.amichne.kast.protocol.contract.SourceQualifiedProgressDocument,
)

@Serializable
internal enum class SourceReadLimitationWireDocument {
    ENTITY_LIMIT_REACHED,
    TEXT_BYTE_LIMIT_REACHED,
    RETURNED_BYTE_LIMIT_REACHED,
    WORK_LIMIT_REACHED,
    TIME_LIMIT_REACHED,
    DUMB_MODE_TRANSITION,
    SEMANTIC_RESOLUTION_INCOMPLETE,
    UNSUPPORTED_ENTITY,
    PROVIDER_FAILURE,
    RETENTION_LIMIT_REACHED,
}

@Serializable
internal data class SourceLineRangeWireDocument(
    @SerialName("start_inclusive") val startInclusive: Long,
    @SerialName("end_inclusive") val endInclusive: Long,
)
