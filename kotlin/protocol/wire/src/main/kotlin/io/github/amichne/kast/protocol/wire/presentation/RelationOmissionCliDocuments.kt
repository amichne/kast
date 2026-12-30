package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.ConventionSearchGapDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionCauseDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionMeasurementDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionSampleRetentionDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionSamplesDocument
import io.github.amichne.kast.protocol.contract.RelationProviderDocument
import io.github.amichne.kast.protocol.contract.RelationRemediationDocument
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

    /** Kast cannot read the archive `library`, which the compiler of `module` reads. */
    @Serializable
    @SerialName("UNREADABLE_LIBRARY")
    data class UnreadableLibrary(val module: String, val library: String) : RelationOmissionCauseCliDocument
}

@Serializable
sealed interface ConventionSearchGapCliDocument {
    @Serializable @SerialName("COMPILED_DECLARATION") data object CompiledDeclaration : ConventionSearchGapCliDocument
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
                when (gap) {
                    ConventionSearchGapDocument.CompiledDeclaration ->
                        ConventionSearchGapCliDocument.CompiledDeclaration
                }
            )
        is RelationOmissionCauseDocument.UnreadableLibrary ->
            RelationOmissionCauseCliDocument.UnreadableLibrary(module.value, library.value)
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
