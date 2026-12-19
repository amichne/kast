@file:OptIn(
    kotlinx.serialization.ExperimentalSerializationApi::class,
    io.github.amichne.kast.evidence.read.EvidenceCodec::class,
)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.evidence.read.GenerationField
import io.github.amichne.kast.evidence.read.SnapshotOutputFields
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.SourceDeclarationSemanticIdentityDocument
import io.github.amichne.kast.protocol.contract.SourceEntityDocument
import io.github.amichne.kast.protocol.contract.SourceEntityTargetDocument
import io.github.amichne.kast.protocol.contract.SourceReadContinuationStateDocument
import io.github.amichne.kast.protocol.contract.SourceReadFailure
import io.github.amichne.kast.protocol.contract.SourceReadFormatDocument
import io.github.amichne.kast.protocol.contract.SourceReadQualification
import io.github.amichne.kast.protocol.contract.SourceReadResult
import io.github.amichne.kast.protocol.contract.SourceRegionDocument
import io.github.amichne.kast.protocol.contract.SourceSelectionDocument
import io.github.amichne.kast.protocol.contract.SourceSnapshotDocument
import io.github.amichne.kast.protocol.contract.SourceTextProjectionDocument
import io.github.amichne.kast.protocol.contract.WorkspaceFileSerializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object CanonicalSourceReadCliDocuments {
    fun classificationFacts(document: kotlinx.serialization.json.JsonObject): SourceClassificationFacts =
        sourceClassificationFacts(document)

    fun project(outcome: OperationOutcome<SourceReadResult, SourceReadQualification, SourceReadFailure>) =
        projectClosedOutcome(
            outcome,
            complete = { result, live ->
                if (result.format == SourceReadFormatDocument.COMPACT) compactSourceComplete(result, live)
                else
                    completeFactory.create(
                        SourceReadCompleteCliDocument(
                            operation = CanonicalOperation.SOURCE_READ.id.value,
                            status = "COMPLETE",
                            snapshot = result.snapshot.toCliDocument(),
                            region = result.region.toCliDocument(),
                            entities = result.entities.values.map(SourceEntityDocument::toCliDocument),
                            text = result.text.toCliDocument(),
                            executionBudget = result.executionBudget,
                            referenceAcquisitions = result.referenceAcquisitions,
                            live = live,
                        )
                    )
            },
            qualified = { result, qualification, live ->
                if (result.format == SourceReadFormatDocument.COMPACT)
                    compactSourceQualified(result, qualification.toCliDocument(), live)
                else
                    qualifiedFactory.create(
                        SourceReadQualifiedCliDocument(
                            operation = CanonicalOperation.SOURCE_READ.id.value,
                            status = "PARTIAL",
                            snapshot = result.snapshot.toCliDocument(),
                            region = result.region.toCliDocument(),
                            entities = result.entities.values.map(SourceEntityDocument::toCliDocument),
                            text = result.text.toCliDocument(),
                            executionBudget = result.executionBudget,
                            referenceAcquisitions = result.referenceAcquisitions,
                            qualification = qualification.toCliDocument(),
                            live = live,
                        )
                    )
            },
            rejected = { rejection ->
                canonicalReadRejectedDocument(rejection)
            },
        )
}

@Serializable
private data class SourceReadCompleteCliDocument(
    val operation: String,
    val status: String,
    @Serializable(with = SnapshotOutputCodec::class) val snapshot: SourceSnapshotCliDocument,
    val region: SourceRegionCliDocument,
    val entities: List<SourceEntityCliDocument>,
    val text: SourceTextProjectionCliDocument,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("execution_budget")
    val executionBudget: io.github.amichne.kast.protocol.contract.ExecutionBudgetReport? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @kotlinx.serialization.SerialName("reference_acquisitions")
    val referenceAcquisitions: io.github.amichne.kast.protocol.contract.ReadReferenceAcquisitions? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val live: LiveReadCliEvidence? = null,
)

@Serializable
private data class SourceReadQualifiedCliDocument(
    val operation: String,
    val status: String,
    @Serializable(with = SnapshotOutputCodec::class) val snapshot: SourceSnapshotCliDocument,
    val region: SourceRegionCliDocument,
    val entities: List<SourceEntityCliDocument>,
    val text: SourceTextProjectionCliDocument,
    val qualification: SourceReadQualificationCliDocument,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("execution_budget")
    val executionBudget: io.github.amichne.kast.protocol.contract.ExecutionBudgetReport? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @kotlinx.serialization.SerialName("reference_acquisitions")
    val referenceAcquisitions: io.github.amichne.kast.protocol.contract.ReadReferenceAcquisitions? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val live: LiveReadCliEvidence? = null,
)

private typealias SourceSnapshotCliDocument = SnapshotOutputFields<String, LiveReadCliEvidence>

private object SnapshotOutputCodec :
    KSerializer<SourceSnapshotCliDocument> by SnapshotOutputFields.serializer(
        WorkspaceFileSerializer,
        LiveReadCliEvidence.serializer(),
    )

@Serializable
private data class SourceRegionCliDocument(
    val kind: String,
    val selection: SourceSelectionCliDocument,
)

@Serializable
private data class SourceSelectionCliDocument(
    val selector: String,
    val range: SourceSelectionRangeCliDocument,
)

@Serializable
private data class SourceSelectionRangeCliDocument(
    @SerialName("start_inclusive") val startInclusive: Int,
    @SerialName("end_exclusive") val endExclusive: Int,
)

@Serializable
private sealed interface SourceDeclarationSemanticIdentityCliDocument {
    @Serializable
    @SerialName("CANDIDATE")
    data class Candidate(val selector: String) : SourceDeclarationSemanticIdentityCliDocument
}

@Serializable
private sealed interface SourceEntityTargetCliDocument {
    @Serializable @SerialName("CANDIDATE") data class Candidate(val selector: String) : SourceEntityTargetCliDocument

    @Serializable @SerialName("LOCAL") data class Local(val selector: String) : SourceEntityTargetCliDocument

    @Serializable @SerialName("UNRESOLVED") data class Unresolved(val reason: String) : SourceEntityTargetCliDocument
}

@Serializable
private sealed interface SourceEntityCliDocument {
    @Serializable
    @SerialName("DECLARATION")
    data class Declaration(
        val kind: String,
        val name: String,
        val visibility: String,
        @SerialName("nesting_depth") val nestingDepth: Int,
        @SerialName("parent_selector") val parentSelector: String,
        val selection: SourceSelectionCliDocument,
        @SerialName("semantic_identity") val semanticIdentity: SourceDeclarationSemanticIdentityCliDocument,
    ) : SourceEntityCliDocument

    @Serializable
    @SerialName("VALUE_PARAMETER")
    data class ValueParameter(
        val name: String,
        @SerialName("nesting_depth") val nestingDepth: Int,
        @SerialName("parent_selector") val parentSelector: String,
        val selection: SourceSelectionCliDocument,
    ) : SourceEntityCliDocument

    @Serializable
    @SerialName("CALL")
    data class Call(
        @SerialName("nesting_depth") val nestingDepth: Int,
        @SerialName("parent_selector") val parentSelector: String,
        val selection: SourceSelectionCliDocument,
        val callee: SourceSelectionCliDocument,
        val target: SourceEntityTargetCliDocument,
    ) : SourceEntityCliDocument

    @Serializable
    @SerialName("REFERENCE")
    data class Reference(
        val name: String,
        @SerialName("nesting_depth") val nestingDepth: Int,
        @SerialName("parent_selector") val parentSelector: String,
        val selection: SourceSelectionCliDocument,
        val target: SourceEntityTargetCliDocument,
    ) : SourceEntityCliDocument
}

@Serializable
private sealed interface SourceTextProjectionCliDocument {
    @Serializable @SerialName("NOT_REQUESTED") data object NotRequested : SourceTextProjectionCliDocument

    @Serializable
    @SerialName("RETURNED")
    data class Returned(
        val selection: SourceSelectionCliDocument,
        val text: String,
        val lines: SourceLineRangeCliDocument,
    ) : SourceTextProjectionCliDocument

    @Serializable @SerialName("WITHHELD") data class Withheld(val reason: String) : SourceTextProjectionCliDocument
}

@Serializable
data class SourceReadQualificationCliDocument(
    @SerialName("known_minimum_entity_count") val knownMinimumEntityCount: Int,
    val limitations: List<String>,
    val continuation: SourceReadContinuationCliDocument,
    val progress: io.github.amichne.kast.protocol.contract.SourceQualifiedProgressDocument,
)

@Serializable
sealed interface SourceReadContinuationCliDocument {
    @Serializable @SerialName("UNAVAILABLE") data object Unavailable : SourceReadContinuationCliDocument

    @Serializable
    @SerialName("AVAILABLE")
    data class Available(val continuation: String) : SourceReadContinuationCliDocument
}

private fun SourceSnapshotDocument.toCliDocument(): SourceSnapshotCliDocument =
    when (val context = context) {
        is io.github.amichne.kast.protocol.contract.SourceSnapshotContextDocument.Published ->
            SourceSnapshotCliDocument(
                canonicalRoot.value,
                file.value,
                textIdentity.value,
                coordinateUnit.name,
                length.value,
                generation = GenerationField.published(context.generation),
                sourceState = context.sourceState.value,
            )
        is io.github.amichne.kast.protocol.contract.SourceSnapshotContextDocument.Live ->
            SourceSnapshotCliDocument(
                canonicalRoot.value,
                file.value,
                textIdentity.value,
                coordinateUnit.name,
                length.value,
                live = LiveReadCliEvidence.from(context.evidence),
            )
    }

private fun SourceRegionDocument.toCliDocument() =
    SourceRegionCliDocument(
        kind.name,
        selection.toCliDocument(),
    )

private fun SourceSelectionDocument.toCliDocument() =
    SourceSelectionCliDocument(
        selector.value,
        SourceSelectionRangeCliDocument(range.startInclusive.value, range.endExclusive.value),
    )

private fun SourceEntityDocument.toCliDocument(): SourceEntityCliDocument =
    when (this) {
        is SourceEntityDocument.Declaration ->
            SourceEntityCliDocument.Declaration(
                kind.name,
                name.value,
                visibility.name,
                nestingDepth.value,
                parentSelector.value,
                selection.toCliDocument(),
                semanticIdentity.toCliDocument(),
            )
        is SourceEntityDocument.ValueParameter ->
            SourceEntityCliDocument.ValueParameter(
                name.value,
                nestingDepth.value,
                parentSelector.value,
                selection.toCliDocument(),
            )
        is SourceEntityDocument.Call ->
            SourceEntityCliDocument.Call(
                nestingDepth.value,
                parentSelector.value,
                selection.toCliDocument(),
                callee.toCliDocument(),
                target.toCliDocument(),
            )
        is SourceEntityDocument.Reference ->
            SourceEntityCliDocument.Reference(
                name.value,
                nestingDepth.value,
                parentSelector.value,
                selection.toCliDocument(),
                target.toCliDocument(),
            )
    }

private fun SourceDeclarationSemanticIdentityDocument.toCliDocument(): SourceDeclarationSemanticIdentityCliDocument =
    when (this) {
        is SourceDeclarationSemanticIdentityDocument.Candidate ->
            SourceDeclarationSemanticIdentityCliDocument.Candidate(selector.value)
    }

private fun SourceEntityTargetDocument.toCliDocument(): SourceEntityTargetCliDocument =
    when (this) {
        is SourceEntityTargetDocument.Candidate -> SourceEntityTargetCliDocument.Candidate(selector.value)
        is SourceEntityTargetDocument.Local -> SourceEntityTargetCliDocument.Local(selector.value)
        is SourceEntityTargetDocument.Unresolved -> SourceEntityTargetCliDocument.Unresolved(reason.name)
    }

private fun SourceTextProjectionDocument.toCliDocument(): SourceTextProjectionCliDocument =
    when (this) {
        SourceTextProjectionDocument.NotRequested -> SourceTextProjectionCliDocument.NotRequested
        is SourceTextProjectionDocument.Returned ->
            SourceTextProjectionCliDocument.Returned(
                selection.toCliDocument(),
                text.value,
                SourceLineRangeCliDocument(lines.startInclusive.value, lines.endInclusive.value),
            )
        is SourceTextProjectionDocument.Withheld -> SourceTextProjectionCliDocument.Withheld(reason.name)
    }

internal fun SourceReadQualification.toCliDocument() =
    SourceReadQualificationCliDocument(
        knownMinimumEntityCount.value,
        limitations.map { it.name },
        when (val state = continuation) {
            SourceReadContinuationStateDocument.Unavailable -> SourceReadContinuationCliDocument.Unavailable
            is SourceReadContinuationStateDocument.Available ->
                SourceReadContinuationCliDocument.Available(state.continuation.value)
        },
        progress,
    )

private val completeFactory = CanonicalJsonDocument.generated(SourceReadCompleteCliDocument.serializer())
private val qualifiedFactory = CanonicalJsonDocument.generated(SourceReadQualifiedCliDocument.serializer())

@Serializable
private data class SourceLineRangeCliDocument(
    @SerialName("start_inclusive") val startInclusive: Long,
    @SerialName("end_inclusive") val endInclusive: Long,
)
