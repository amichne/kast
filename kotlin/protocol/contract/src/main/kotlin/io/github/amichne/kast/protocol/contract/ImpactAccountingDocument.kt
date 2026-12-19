@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

@Serializable
enum class ImpactFlowSemanticsDocument {
    KOTLIN_FORWARD_V1,
    KOTLIN_JAVA_FORWARD_V2,
}

@Serializable
enum class ImpactRequiredObligationDocument {
    NATIVE_FLOW,
    BOUNDARY,
    REPRESENTATION_STATE,
    EXECUTION_BOUNDARY,
    PRODUCER_IDENTITY,
    REQUESTED_SITE_RELATIONSHIP,
}

/** A qualification projected from retained investigation evidence, never a separate completion authority. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactAccountingDocument {
    @Serializable @SerialName("NOT_APPLICABLE") data object NotApplicable : ImpactAccountingDocument

    @Serializable
    @SerialName("EVIDENCE_ONLY")
    data class EvidenceOnly(@SerialName("page_path_count") val pagePathCount: QueryDiscoveryCountDocument) :
        ImpactAccountingDocument

    @Serializable
    @SerialName("INVESTIGATED")
    data class Investigated(
        val seeds: BoundedProtocolList<ImpactValueSiteReferenceDocument>,
        @SerialName("requested_domain") val requestedDomain: ImpactRequestedBoundaryDocument,
        val semantics: ImpactFlowSemanticsDocument,
        @SerialName("representation_model_references")
        val representationModelReferences: BoundedProtocolList<ImpactRuleReferenceDocument>,
        @SerialName("boundary_model_references")
        val boundaryModelReferences: BoundedProtocolList<ImpactRuleReferenceDocument>,
        @SerialName("original_read_rejection_count") val originalReadRejectionCount: QueryDiscoveryCountDocument,
        @SerialName("original_observation_count") val originalObservationCount: QueryDiscoveryCountDocument,
        @SerialName("original_path_count") val originalPathCount: QueryDiscoveryCountDocument,
        @SerialName("page_path_count") val pagePathCount: QueryDiscoveryCountDocument,
        val status: ImpactAccountingStatusDocument,
        val view: ImpactAccountingViewDocument,
        @ProtocolCollectionConstraint(maximumItems = 128)
        @SerialName("requested_sites")
        val requestedSites: BoundedProtocolList<ImpactValueSiteReferenceDocument>,
    ) : ImpactAccountingDocument
}

@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactAccountingStatusDocument {
    @Serializable @SerialName("CONSERVED") data object Conserved : ImpactAccountingStatusDocument

    @Serializable
    @SerialName("UNRESOLVED")
    data class Unresolved(val required: BoundedProtocolList<ImpactRequiredObligationDocument>) :
        ImpactAccountingStatusDocument

    @Serializable
    @SerialName("SELECTED_SUBSET")
    data class SelectedSubset(@SerialName("original_closure") val originalClosure: ImpactClosureDocument) :
        ImpactAccountingStatusDocument
}

@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactClosureDocument {
    @Serializable @SerialName("DISCHARGED") data object Discharged : ImpactClosureDocument

    @Serializable
    @SerialName("UNRESOLVED")
    data class Unresolved(val required: BoundedProtocolList<ImpactRequiredObligationDocument>) : ImpactClosureDocument
}
