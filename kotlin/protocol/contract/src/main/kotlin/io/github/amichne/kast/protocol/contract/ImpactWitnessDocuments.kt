@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

@Serializable
enum class ImpactWitnessSectionDocument {
    PRODUCERS,
    MODELS,
    NATIVE_READS,
    READ_REJECTIONS,
    FINDINGS,
    SITE_ACCOUNTING,
}

/** Stable ordinal within one section of the original immutable retained investigation. */
@Serializable
data class ImpactWitnessItemDocument(
    val section: ImpactWitnessSectionDocument,
    val ordinal: QueryDiscoveryCountDocument,
    val witness: ImpactWitnessDocument,
)

@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactWitnessDocument {
    @Serializable
    @SerialName("PEER_BOUNDARY_MODEL")
    data class PeerBoundaryModel(
        val reference: ImpactRuleReferenceDocument,
        val rule: ImpactBoundaryRuleDocument,
        val admission: ImpactPeerSiteAdmissionDocument,
    ) : ImpactWitnessDocument

    @Serializable
    @SerialName("SITE_ACCOUNTING")
    data class SiteAccounting(val accounting: ImpactSiteAccountingDocument) : ImpactWitnessDocument

    @Serializable @SerialName("FINDING") data class Finding(val finding: ImpactFindingDocument) : ImpactWitnessDocument

    @Serializable
    @SerialName("PRODUCER_SITE_ONLY")
    data class ProducerSiteOnly(val site: ImpactValueSiteReferenceDocument) : ImpactWitnessDocument

    @Serializable
    @SerialName("PRODUCER")
    data class Producer(val site: ImpactValueSiteReferenceDocument, val invocation: ImpactInvocationReferenceDocument) :
        ImpactWitnessDocument

    @Serializable
    @SerialName("REPRESENTATION_MODEL")
    data class RepresentationModel(
        val reference: ImpactRuleReferenceDocument,
        val rule: ImpactRepresentationRuleDocument,
    ) : ImpactWitnessDocument

    @Serializable
    @SerialName("BOUNDARY_MODEL")
    data class BoundaryModel(val reference: ImpactRuleReferenceDocument, val rule: ImpactBoundaryRuleDocument) :
        ImpactWitnessDocument

    @Serializable
    @SerialName("NATIVE_READ")
    data class NativeRead(
        val observationOrdinal: QueryDiscoveryCountDocument,
        val source: ImpactValueSiteReferenceDocument,
        val domain: ImpactFlowDomainDocument,
        val examinedWorkUnits: QueryDiscoveryCountDocument,
        val retainedBytes: QueryDiscoveryCountDocument,
        val terminal: ImpactNativeObservationTerminalDocument,
        val transferCount: QueryDiscoveryCountDocument,
        val obligationCount: QueryDiscoveryCountDocument,
        val receipts: BoundedProtocolList<ImpactNativeReadReceiptDocument> =
            (BoundedProtocolList.create(emptyList<ImpactNativeReadReceiptDocument>()) as Refinement.Refined).value,
        @EncodeDefault
        val reviewedTransferCount: QueryDiscoveryCountDocument =
            (QueryDiscoveryCountDocument.parse(0) as Refinement.Refined).value,
        val stringConstructions: BoundedProtocolList<ImpactStringConstructionDocument> = EmptyImpactStringConstructions,
    ) : ImpactWitnessDocument

    @Serializable
    @SerialName("COMPILER_TRANSFER")
    data class CompilerTransfer(
        val observationOrdinal: QueryDiscoveryCountDocument,
        val transferOrdinal: QueryDiscoveryCountDocument,
        val transfer: ImpactCompilerTransferDocument,
    ) : ImpactWitnessDocument

    @Serializable
    @SerialName("REVIEWED_TRANSFER")
    data class ReviewedTransfer(
        val observationOrdinal: QueryDiscoveryCountDocument,
        val transferOrdinal: QueryDiscoveryCountDocument,
        val transfer: ImpactReviewedValueTransferDocument,
    ) : ImpactWitnessDocument

    @Serializable
    @SerialName("FLOW_OBLIGATION")
    data class FlowObligation(
        val observationOrdinal: QueryDiscoveryCountDocument,
        val obligationOrdinal: QueryDiscoveryCountDocument,
        val site: ImpactValueSiteReferenceDocument,
        val cause: ImpactFlowUnsupportedDocument,
        @EncodeDefault val evidence: ImpactFlowObligationEvidenceDocument = ImpactFlowObligationEvidenceDocument.None,
    ) : ImpactWitnessDocument

    @Serializable
    @SerialName("READ_REJECTION")
    data class ReadRejection(
        val rejection: ImpactReadRejectionDocument,
        val receipts: BoundedProtocolList<ImpactNativeReadReceiptDocument> =
            (BoundedProtocolList.create(emptyList<ImpactNativeReadReceiptDocument>()) as Refinement.Refined).value,
    ) : ImpactWitnessDocument
}

/**
 * Compact projection of an original retained path; its reference expands the unchanged full evidence. [lastEdge] is the
 * last edge that the path confirms before it stops, [missing] names each obligation the path leaves open, and
 * [positions] places the producer, the last edge, the destination and the stop expression, each with its excerpt.
 */
@Serializable
data class ImpactFindingDocument(
    val path: ImpactFindingEvidenceReferenceDocument,
    val producer: ImpactValueSiteReferenceDocument,
    val destination: ImpactValueSiteReferenceDocument,
    val representation: ImpactFindingRepresentationDocument,
    val terminal: ImpactFindingTerminalDocument,
    val boundaryObligations: BoundedProtocolList<ImpactBoundaryObligationDocument>,
    val classification: ImpactPathClassificationDocument,
    val lastEdge: ImpactFindingLastEdgeDocument,
    @ProtocolCollectionConstraint(uniqueItems = true)
    val missing: BoundedProtocolList<ImpactRequiredObligationDocument>,
    val positions: BoundedProtocolList<ImpactSitePositionDocument>,
    @EncodeDefault
    val reviewedRelations: BoundedProtocolList<ImpactReviewedValueRelationshipDocument> =
        (BoundedProtocolList.create(emptyList<ImpactReviewedValueRelationshipDocument>()) as Refinement.Refined).value,
) {
    init {
        require(missing.values == missing.values.distinct().sortedBy { it.ordinal }) {
            "A finding names each missing obligation once, in declared order"
        }
    }
}

/** A site by its identity alone: its workspace file and UTF-16 range. A finding's positions place it. */
@Serializable
data class ImpactSiteKeyDocument(
    @Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText,
    val range: ImpactSourceRangeDocument,
)

/** The last edge that a path confirms before it stops, or none when it stops at its producer. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactFindingLastEdgeDocument {
    /** The path stops at its producer: it confirms no edge. */
    @Serializable @SerialName("NONE") data object None : ImpactFindingLastEdgeDocument

    @Serializable
    @SerialName("COMPILER")
    data class Compiler(
        val kind: ImpactTransferKindDocument,
        val from: ImpactSiteKeyDocument,
        val to: ImpactSiteKeyDocument,
    ) : ImpactFindingLastEdgeDocument

    @Serializable
    @SerialName("REVIEWED_LIBRARY")
    data class ReviewedLibrary(val from: ImpactSiteKeyDocument, val to: ImpactSiteKeyDocument) :
        ImpactFindingLastEdgeDocument

    @Serializable
    @SerialName("MODELED_REPRESENTATION")
    data class ModeledRepresentation(val from: ImpactSiteKeyDocument, val to: ImpactSiteKeyDocument) :
        ImpactFindingLastEdgeDocument

    @Serializable
    @SerialName("MODELED_BOUNDARY")
    data class ModeledBoundary(val from: ImpactSiteKeyDocument, val to: ImpactSiteKeyDocument) :
        ImpactFindingLastEdgeDocument
}

@Serializable
data class ImpactFindingEvidenceReferenceDocument(
    val pathOrdinal: QueryDiscoveryCountDocument,
    val pathRowId: QueryResultRowReference,
)

@Serializable
data class ImpactFindingBranchDocument(
    val current: ImpactRepresentationCurrentDocument,
    val provenance: BoundedProtocolList<ImpactFindingProvenanceDocument>,
)

@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactFindingRepresentationDocument {
    @Serializable @SerialName("NOT_MODELED") data object NotModeled : ImpactFindingRepresentationDocument

    @Serializable
    @SerialName("PRESENT")
    data class Present(val branches: BoundedProtocolList<ImpactFindingBranchDocument>) :
        ImpactFindingRepresentationDocument
}

@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactFindingProvenanceDocument {
    @Serializable
    @SerialName("REVIEWED_LIBRARY")
    data class ReviewedLibrary(val binding: ImpactReviewedValueRelationshipDocument) : ImpactFindingProvenanceDocument

    @Serializable
    @SerialName("ORIGIN")
    data class Origin(val reference: ImpactRuleReferenceDocument, val state: ImpactRepresentationStateDocument) :
        ImpactFindingProvenanceDocument

    @Serializable
    @SerialName("MODELED_TRANSFER")
    data class ModeledTransfer(val reference: ImpactRuleReferenceDocument) : ImpactFindingProvenanceDocument

    @Serializable
    @SerialName("MODELED_TRANSFORMATION")
    data class ModeledTransformation(val reference: ImpactRuleReferenceDocument) : ImpactFindingProvenanceDocument

    @Serializable
    @SerialName("BOUNDARY_MODEL")
    data class BoundaryModel(val reference: ImpactRuleReferenceDocument) : ImpactFindingProvenanceDocument

    @Serializable @SerialName("UNMODELED") data object Unmodeled : ImpactFindingProvenanceDocument
}

@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactFindingTerminalDocument {
    @Serializable
    @SerialName("UNRESOLVED_PEER_CONTINUATION")
    data class UnresolvedPeerContinuation(
        val reference: ImpactRuleReferenceDocument,
        val target: ImpactValueSiteReferenceDocument,
        val admission: ImpactPeerSiteAdmissionDocument,
        val reason: ImpactPeerContinuationReasonDocument,
    ) : ImpactFindingTerminalDocument

    @Serializable
    @SerialName("CONSUMER")
    data class Consumer(
        val reference: ImpactRuleReferenceDocument,
        val expectedState: ImpactRepresentationStateDocument,
        val outcome: ImpactConsumerOutcomeDocument,
    ) : ImpactFindingTerminalDocument

    @Serializable
    @SerialName("MODELED_TERMINAL")
    data class ModeledTerminal(
        val reference: ImpactRuleReferenceDocument,
        val source: ImpactBoundaryPositionDocument,
        val meaning: ImpactBoundaryTerminalDocument,
        val obligations: BoundedProtocolList<ImpactBoundaryObligationDocument>,
    ) : ImpactFindingTerminalDocument

    @Serializable
    @SerialName("UNRESOLVED_FLOW")
    data class UnresolvedFlow(
        val cause: ImpactFlowUnsupportedDocument,
        @EncodeDefault val evidence: ImpactFlowObligationEvidenceDocument = ImpactFlowObligationEvidenceDocument.None,
    ) : ImpactFindingTerminalDocument

    @Serializable
    @SerialName("UNRESOLVED_READ")
    data class UnresolvedRead(val rejection: ImpactReadRejectionDocument) : ImpactFindingTerminalDocument

    @Serializable
    @SerialName("UNRESOLVED_BOUNDARY")
    data class UnresolvedBoundary(
        val source: ImpactBoundaryPositionDocument,
        val reason: ImpactBoundaryUnresolvedDocument,
        val obligation: ImpactBoundaryObligationDocument,
    ) : ImpactFindingTerminalDocument

    @Serializable
    @SerialName("EXECUTION_STOP")
    data class ExecutionStop(val stop: ImpactFindingExecutionStopDocument) : ImpactFindingTerminalDocument

    @Serializable
    @SerialName("SUPPORTED_DOMAIN_END")
    data class SupportedDomainEnd(val observation: ImpactFlowEndObservationDocument) : ImpactFindingTerminalDocument

    @Serializable
    @SerialName("EXPLICIT_SCOPE_EXCLUSION")
    data class ExplicitScopeExclusion(
        val domain: QueryRelationDomainDocument,
        val cause: ImpactScopeExclusionDocument,
    ) : ImpactFindingTerminalDocument
}

@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactFindingExecutionStopDocument {
    @Serializable
    @SerialName("CYCLE")
    data class Cycle(val repeatedAt: QueryDiscoveryCountDocument) : ImpactFindingExecutionStopDocument

    @Serializable
    @SerialName("CHECKPOINT_CAPACITY")
    data class CheckpointCapacity(
        val requiredBytes: QueryDiscoveryCountDocument,
        val availableBytes: QueryDiscoveryCountDocument,
    ) : ImpactFindingExecutionStopDocument
}

@Serializable
enum class ImpactNativeObservationTerminalDocument {
    SUPPORTED_DOMAIN_EXHAUSTED,
    UNRESOLVED,
    RESOURCE_SUSPENDED,
}

@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactAccountingViewDocument {
    @Serializable @SerialName("PATHS") data object Paths : ImpactAccountingViewDocument

    @Serializable
    @SerialName("WITNESS")
    data class Witness(
        val section: ImpactWitnessSectionDocument,
        val firstOrdinal: QueryDiscoveryCountDocument,
        val nextOrdinal: QueryDiscoveryCountDocument,
        val sectionCount: QueryDiscoveryCountDocument,
    ) : ImpactAccountingViewDocument
}

/** Actual per-call authority and detached work/output receipt, separate from accumulated native evidence. */
@Serializable
data class ImpactNativeReadReceiptDocument(
    val domain: ImpactFlowDomainDocument,
    val examinedWorkUnits: QueryDiscoveryCountDocument,
    val returnedResults: QueryDiscoveryCountDocument,
    val returnedBytes: QueryDiscoveryCountDocument,
)
