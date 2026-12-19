package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.ConventionLinkLocationDocument
import io.github.amichne.kast.protocol.contract.ConventionSearchGapDocument
import io.github.amichne.kast.protocol.contract.ConventionTypeLinkRoleDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionCauseDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionMeasurementDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionSampleRetentionDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionSamplesDocument
import io.github.amichne.kast.protocol.contract.RelationProviderDocument
import io.github.amichne.kast.protocol.contract.RelationRemediationDocument
import io.github.amichne.kast.protocol.contract.UnsearchableConventionRoleDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class RelationOmissionCliDocument(
    val provider: RelationProviderDocument,
    val reason: RelationLimitationDocument,
    val measurement: RelationOmissionMeasurementCliDocument,
    val samples: RelationOmissionSamplesCliDocument,
    val cause: RelationOmissionCauseCliDocument,
    val remediation: RelationRemediationDocument,
)

/** The construct that by itself makes the reason hold; `unattributed` names none beyond the reason. */
@Serializable
sealed interface RelationOmissionCauseCliDocument {
    @Serializable @SerialName("UNATTRIBUTED") data object Unattributed : RelationOmissionCauseCliDocument

    @Serializable
    @SerialName("CONVENTION_SEARCH")
    data class ConventionSearch(val gap: ConventionSearchGapCliDocument) : RelationOmissionCauseCliDocument
}

@Serializable
sealed interface ConventionSearchGapCliDocument {
    @Serializable
    @SerialName("NO_PROVIDER")
    data class NoProvider(val role: UnsearchableConventionRoleDocument) : ConventionSearchGapCliDocument

    @Serializable @SerialName("COMPILED_DECLARATION") data object CompiledDeclaration : ConventionSearchGapCliDocument

    @Serializable
    @SerialName("TYPE_LINK")
    data class TypeLink(val role: ConventionTypeLinkRoleDocument, val location: ConventionLinkLocationCliDocument) :
        ConventionSearchGapCliDocument
}

@Serializable
sealed interface ConventionLinkLocationCliDocument {
    @Serializable
    @SerialName("LOCATED")
    data class Located(
        @Serializable(with = io.github.amichne.kast.protocol.contract.WorkspaceFileSerializer::class) val file: String,
        val range: SourceRangeCliDocument,
    ) : ConventionLinkLocationCliDocument

    @Serializable @SerialName("UNAVAILABLE") data object Unavailable : ConventionLinkLocationCliDocument
}

@Serializable
sealed interface RelationOmissionMeasurementCliDocument {
    @Serializable
    @SerialName("OBSERVED_ON_PAGE")
    data class ObservedOnPage(val items: Long) : RelationOmissionMeasurementCliDocument

    @Serializable
    @SerialName("UNMEASURED_ON_PAGE")
    data object UnmeasuredOnPage : RelationOmissionMeasurementCliDocument
}

@Serializable
sealed interface RelationOmissionSamplesCliDocument {
    val locations: List<RelationOmissionLocationCliDocument>

    @Serializable
    @SerialName("COMPLETE")
    data class Complete(override val locations: List<RelationOmissionLocationCliDocument>) :
        RelationOmissionSamplesCliDocument

    @Serializable
    @SerialName("TRUNCATED")
    data class Truncated(override val locations: List<RelationOmissionLocationCliDocument>) :
        RelationOmissionSamplesCliDocument
}

@Serializable
data class RelationOmissionLocationCliDocument(
    @Serializable(with = io.github.amichne.kast.protocol.contract.WorkspaceFileSerializer::class) val file: String,
    val range: SourceRangeCliDocument,
)

fun RelationOmissionDocument.toCliDocument() =
    RelationOmissionCliDocument(
        provider = provider,
        reason = reason,
        measurement =
            when (val observed = measurement) {
                is RelationOmissionMeasurementDocument.ObservedOnPage ->
                    RelationOmissionMeasurementCliDocument.ObservedOnPage(observed.items.value)
                RelationOmissionMeasurementDocument.UnmeasuredOnPage ->
                    RelationOmissionMeasurementCliDocument.UnmeasuredOnPage
            },
        samples = samples.toCliDocument(),
        cause = cause.toCliDocument(),
        remediation = remediation,
    )

private fun RelationOmissionCauseDocument.toCliDocument(): RelationOmissionCauseCliDocument =
    when (this) {
        RelationOmissionCauseDocument.Unattributed -> RelationOmissionCauseCliDocument.Unattributed
        is RelationOmissionCauseDocument.ConventionSearch ->
            RelationOmissionCauseCliDocument.ConventionSearch(
                when (val convention = gap) {
                    is ConventionSearchGapDocument.NoProvider ->
                        ConventionSearchGapCliDocument.NoProvider(convention.role)
                    ConventionSearchGapDocument.CompiledDeclaration ->
                        ConventionSearchGapCliDocument.CompiledDeclaration
                    is ConventionSearchGapDocument.TypeLink ->
                        ConventionSearchGapCliDocument.TypeLink(
                            convention.role,
                            when (val location = convention.location) {
                                is ConventionLinkLocationDocument.Located ->
                                    ConventionLinkLocationCliDocument.Located(
                                        location.location.file.value,
                                        SourceRangeCliDocument(
                                            location.location.range.startInclusive.value,
                                            location.location.range.endExclusive.value,
                                        ),
                                    )
                                ConventionLinkLocationDocument.Unavailable ->
                                    ConventionLinkLocationCliDocument.Unavailable
                            },
                        )
                }
            )
    }

private fun RelationOmissionSamplesDocument.toCliDocument(): RelationOmissionSamplesCliDocument {
    val locations =
        locations.values.map {
            RelationOmissionLocationCliDocument(
                it.file.value,
                SourceRangeCliDocument(it.range.startInclusive.value, it.range.endExclusive.value),
            )
        }
    return when (retention) {
        RelationOmissionSampleRetentionDocument.COMPLETE -> RelationOmissionSamplesCliDocument.Complete(locations)
        RelationOmissionSampleRetentionDocument.TRUNCATED -> RelationOmissionSamplesCliDocument.Truncated(locations)
    }
}
