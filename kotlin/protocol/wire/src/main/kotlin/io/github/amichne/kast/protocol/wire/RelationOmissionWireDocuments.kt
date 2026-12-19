@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ConventionLinkLocationDocument
import io.github.amichne.kast.protocol.contract.ConventionSearchGapDocument
import io.github.amichne.kast.protocol.contract.ConventionTypeLinkRoleDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.RelationObservedItemsDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionCauseDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionLocationDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionMeasurementDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionSampleRetentionDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionSamplesDocument
import io.github.amichne.kast.protocol.contract.RelationProviderDocument
import io.github.amichne.kast.protocol.contract.RelationRemediationDocument
import io.github.amichne.kast.protocol.contract.UnsearchableConventionRoleDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class RelationOmissionWireDocument(
    val provider: RelationProviderDocument,
    val reason: RelationLimitationDocument,
    val measurement: RelationOmissionMeasurementWireDocument,
    val samples: RelationOmissionSamplesWireDocument,
    val cause: RelationOmissionCauseWireDocument,
    val remediation: RelationRemediationDocument,
)

@Serializable
internal sealed interface RelationOmissionCauseWireDocument {
    @Serializable @SerialName("UNATTRIBUTED") data object Unattributed : RelationOmissionCauseWireDocument

    @Serializable
    @SerialName("CONVENTION_SEARCH")
    data class ConventionSearch(val gap: ConventionSearchGapWireDocument) : RelationOmissionCauseWireDocument
}

@Serializable
internal sealed interface ConventionSearchGapWireDocument {
    @Serializable
    @SerialName("NO_PROVIDER")
    data class NoProvider(val role: UnsearchableConventionRoleDocument) : ConventionSearchGapWireDocument

    @Serializable @SerialName("COMPILED_DECLARATION") data object CompiledDeclaration : ConventionSearchGapWireDocument

    @Serializable
    @SerialName("TYPE_LINK")
    data class TypeLink(val role: ConventionTypeLinkRoleDocument, val location: ConventionLinkLocationWireDocument) :
        ConventionSearchGapWireDocument
}

@Serializable
internal sealed interface ConventionLinkLocationWireDocument {
    @Serializable
    @SerialName("LOCATED")
    data class Located(val file: String, val range: SourceRangeWireDocument) : ConventionLinkLocationWireDocument

    @Serializable @SerialName("UNAVAILABLE") data object Unavailable : ConventionLinkLocationWireDocument
}

@Serializable
internal sealed interface RelationOmissionMeasurementWireDocument {
    @Serializable
    @SerialName("OBSERVED_ON_PAGE")
    data class ObservedOnPage(val items: Long) : RelationOmissionMeasurementWireDocument

    @Serializable
    @SerialName("UNMEASURED_ON_PAGE")
    data object UnmeasuredOnPage : RelationOmissionMeasurementWireDocument
}

@Serializable
internal sealed interface RelationOmissionSamplesWireDocument {
    val locations: List<RelationOmissionLocationWireDocument>

    @Serializable
    @SerialName("COMPLETE")
    data class Complete(override val locations: List<RelationOmissionLocationWireDocument>) :
        RelationOmissionSamplesWireDocument

    @Serializable
    @SerialName("TRUNCATED")
    data class Truncated(override val locations: List<RelationOmissionLocationWireDocument>) :
        RelationOmissionSamplesWireDocument
}

@Serializable
internal data class RelationOmissionLocationWireDocument(val file: String, val range: SourceRangeWireDocument)

internal fun RelationOmissionDocument.toWireDocument() =
    RelationOmissionWireDocument(
        provider = provider,
        reason = reason,
        measurement =
            when (val observed = measurement) {
                is RelationOmissionMeasurementDocument.ObservedOnPage ->
                    RelationOmissionMeasurementWireDocument.ObservedOnPage(observed.items.value)
                RelationOmissionMeasurementDocument.UnmeasuredOnPage ->
                    RelationOmissionMeasurementWireDocument.UnmeasuredOnPage
            },
        samples = samples.toWireDocument(),
        cause = cause.toWireDocument(),
        remediation = remediation,
    )

private fun RelationOmissionCauseDocument.toWireDocument(): RelationOmissionCauseWireDocument =
    when (this) {
        RelationOmissionCauseDocument.Unattributed -> RelationOmissionCauseWireDocument.Unattributed
        is RelationOmissionCauseDocument.ConventionSearch ->
            RelationOmissionCauseWireDocument.ConventionSearch(
                when (val convention = gap) {
                    is ConventionSearchGapDocument.NoProvider ->
                        ConventionSearchGapWireDocument.NoProvider(convention.role)
                    ConventionSearchGapDocument.CompiledDeclaration ->
                        ConventionSearchGapWireDocument.CompiledDeclaration
                    is ConventionSearchGapDocument.TypeLink ->
                        ConventionSearchGapWireDocument.TypeLink(
                            convention.role,
                            when (val location = convention.location) {
                                is ConventionLinkLocationDocument.Located ->
                                    ConventionLinkLocationWireDocument.Located(
                                        location.location.file.value,
                                        location.location.range.toWireDocument(),
                                    )
                                ConventionLinkLocationDocument.Unavailable ->
                                    ConventionLinkLocationWireDocument.Unavailable
                            },
                        )
                }
            )
    }

private fun RelationOmissionCauseWireDocument.toContract(): WireDocumentConversion<RelationOmissionCauseDocument> =
    when (this) {
        RelationOmissionCauseWireDocument.Unattributed ->
            WireDocumentConversion.Converted(RelationOmissionCauseDocument.Unattributed)
        is RelationOmissionCauseWireDocument.ConventionSearch ->
            gap.toContract().mapConverted(RelationOmissionCauseDocument::ConventionSearch)
    }

private fun ConventionSearchGapWireDocument.toContract(): WireDocumentConversion<ConventionSearchGapDocument> =
    when (this) {
        is ConventionSearchGapWireDocument.NoProvider ->
            WireDocumentConversion.Converted(ConventionSearchGapDocument.NoProvider(role))
        ConventionSearchGapWireDocument.CompiledDeclaration ->
            WireDocumentConversion.Converted(ConventionSearchGapDocument.CompiledDeclaration)
        is ConventionSearchGapWireDocument.TypeLink ->
            location.toContract().mapConverted { ConventionSearchGapDocument.TypeLink(role, it) }
    }

private fun ConventionLinkLocationWireDocument.toContract(): WireDocumentConversion<ConventionLinkLocationDocument> =
    when (this) {
        is ConventionLinkLocationWireDocument.Located ->
            ProtocolText.parse(file).toWireDocumentConversion().flatMapConverted { path ->
                range.toContract().mapConverted { span ->
                    ConventionLinkLocationDocument.Located(RelationOmissionLocationDocument(path, span))
                }
            }
        ConventionLinkLocationWireDocument.Unavailable ->
            WireDocumentConversion.Converted(ConventionLinkLocationDocument.Unavailable)
    }

internal fun RelationOmissionWireDocument.toContract(): WireDocumentConversion<RelationOmissionDocument> =
    measurement.toContract().flatMapConverted { measure ->
        samples.toContract().flatMapConverted { retained ->
            cause.toContract().flatMapConverted { named ->
                RelationOmissionDocument.create(provider, reason, measure, retained, named)
                    .toWireDocumentConversion()
                    .flatMapConverted { admitted ->
                        if (admitted.remediation == remediation) WireDocumentConversion.Converted(admitted)
                        else WireDocumentConversion.Rejected
                    }
            }
        }
    }

private fun RelationOmissionMeasurementWireDocument.toContract():
    WireDocumentConversion<RelationOmissionMeasurementDocument> =
    when (this) {
        is RelationOmissionMeasurementWireDocument.ObservedOnPage ->
            RelationObservedItemsDocument.parse(items).toWireDocumentConversion().mapConverted {
                RelationOmissionMeasurementDocument.ObservedOnPage(it)
            }
        RelationOmissionMeasurementWireDocument.UnmeasuredOnPage ->
            WireDocumentConversion.Converted(RelationOmissionMeasurementDocument.UnmeasuredOnPage)
    }

private fun RelationOmissionSamplesDocument.toWireDocument(): RelationOmissionSamplesWireDocument {
    val locations =
        locations.values.map { RelationOmissionLocationWireDocument(it.file.value, it.range.toWireDocument()) }
    return when (retention) {
        RelationOmissionSampleRetentionDocument.COMPLETE -> RelationOmissionSamplesWireDocument.Complete(locations)
        RelationOmissionSampleRetentionDocument.TRUNCATED -> RelationOmissionSamplesWireDocument.Truncated(locations)
    }
}

private fun RelationOmissionSamplesWireDocument.toContract(): WireDocumentConversion<RelationOmissionSamplesDocument> =
    locations
        .convertEach { sample ->
            ProtocolText.parse(sample.file).toWireDocumentConversion().flatMapConverted { file ->
                sample.range.toContract().mapConverted { RelationOmissionLocationDocument(file, it) }
            }
        }
        .flatMapConverted { locations ->
            BoundedProtocolList.create(locations).toWireDocumentConversion().flatMapConverted { bounded ->
                when (this) {
                    is RelationOmissionSamplesWireDocument.Complete -> RelationOmissionSamplesDocument.complete(bounded)
                    is RelationOmissionSamplesWireDocument.Truncated ->
                        RelationOmissionSamplesDocument.truncated(bounded)
                }.toWireDocumentConversion()
            }
        }
