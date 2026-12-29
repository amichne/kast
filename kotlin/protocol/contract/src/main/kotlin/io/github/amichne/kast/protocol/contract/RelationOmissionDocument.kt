package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable

/** Returned facts remain exact; omission evidence describes enumeration completeness separately. */
@Serializable
enum class RelationProviderDocument {
    INTELLIJ_REFERENCES_V2,
    INTELLIJ_DEFINITIONS_V2,
    INTELLIJ_CALLEES_V2,
}

/** The closed next action for an omission. `CHECK_DIAGNOSTICS` does not assert that a source error exists. */
@Serializable
enum class RelationRemediationDocument {
    INCREASE_READ_LIMIT,
    WAIT_FOR_INDEXING,
    CHECK_DIAGNOSTICS,
    USE_SUPPORTED_DECLARATIONS,
    RETRY_PROVIDER,
    REPAIR_PROVIDER,
    READ_OMITTED_SOURCE,
}

sealed interface RelationOmissionMeasurementDocument {
    data class ObservedOnPage(val items: RelationObservedItemsDocument) : RelationOmissionMeasurementDocument

    data object UnmeasuredOnPage : RelationOmissionMeasurementDocument
}

@JvmInline
value class RelationObservedItemsDocument private constructor(val value: Long) {
    companion object {
        fun parse(raw: Long): Refinement<RelationObservedItemsDocument, RelationOmissionDocumentFailure> =
            if (raw >= 0) Refinement.Refined(RelationObservedItemsDocument(raw))
            else Refinement.Rejected(RelationOmissionDocumentFailure.NEGATIVE_COUNT)
    }
}

data class RelationOmissionLocationDocument(val file: ProtocolText, val range: SourceRangeDocument)

/** A construct that by itself makes the omission's reason hold. Samples locate omitted items separately. */
sealed interface RelationOmissionCauseDocument {
    /** The provider named no construct beyond the reason. */
    data object Unattributed : RelationOmissionCauseDocument

    /** Native reference search cannot prove that no convention use of the subject remains. */
    data class ConventionSearch(val gap: ConventionSearchGapDocument) : RelationOmissionCauseDocument

    /** Kast cannot read the archive [library], which the compiler of [module] reads. */
    data class UnreadableLibrary(val module: ProtocolText, val library: ProtocolText) : RelationOmissionCauseDocument
}

/** The rule that kept exhausted native reference search from proving every convention use. */
sealed interface ConventionSearchGapDocument {
    /** Native search misses the convention uses of a compiled declaration. */
    data object CompiledDeclaration : ConventionSearchGapDocument
}

enum class RelationOmissionDocumentFailure {
    NEGATIVE_COUNT,
    TOO_MANY_SAMPLES,
    DUPLICATE_SAMPLES,
    INVALID_TRUNCATION,
    INCONSISTENT_SAMPLE_MEASUREMENT,
    INCONSISTENT_CAUSE,
}

@ConsistentCopyVisibility
data class RelationOmissionDocument
private constructor(
    val provider: RelationProviderDocument,
    val reason: RelationLimitationDocument,
    val measurement: RelationOmissionMeasurementDocument,
    val samples: RelationOmissionSamplesDocument,
    val cause: RelationOmissionCauseDocument,
) {
    /** The omitted places that [samples] does not hold. A place that the provider observed twice counts twice. */
    val unsampled: Long
        get() =
            when (samples.retention) {
                RelationOmissionSampleRetentionDocument.COMPLETE -> 0L
                RelationOmissionSampleRetentionDocument.TRUNCATED ->
                    when (val measured = measurement) {
                        is RelationOmissionMeasurementDocument.ObservedOnPage ->
                            measured.items.value - samples.locations.values.size
                        RelationOmissionMeasurementDocument.UnmeasuredOnPage -> 1L
                    }
            }

    val remediation: RelationRemediationDocument
        get() =
            when (reason) {
                RelationLimitationDocument.RESULT_LIMIT_REACHED,
                RelationLimitationDocument.BYTE_LIMIT_REACHED,
                RelationLimitationDocument.WORK_LIMIT_REACHED,
                RelationLimitationDocument.TIME_LIMIT_REACHED,
                RelationLimitationDocument.CANDIDATE_LIMIT_REACHED,
                RelationLimitationDocument.RETENTION_LIMIT_REACHED -> RelationRemediationDocument.INCREASE_READ_LIMIT
                RelationLimitationDocument.DUMB_MODE_TRANSITION -> RelationRemediationDocument.WAIT_FOR_INDEXING
                RelationLimitationDocument.UNRESOLVED_TARGET -> RelationRemediationDocument.CHECK_DIAGNOSTICS
                RelationLimitationDocument.UNSUPPORTED_ITEM -> RelationRemediationDocument.USE_SUPPORTED_DECLARATIONS
                RelationLimitationDocument.PROVIDER_FAILURE -> RelationRemediationDocument.RETRY_PROVIDER
                RelationLimitationDocument.PROVIDER_INCOMPLETE,
                RelationLimitationDocument.PROVIDER_STALLED,
                RelationLimitationDocument.PARTITION_INVENTORY_UNAVAILABLE ->
                    RelationRemediationDocument.REPAIR_PROVIDER
                RelationLimitationDocument.SOURCE_NOT_IMPORTED -> RelationRemediationDocument.READ_OMITTED_SOURCE
            }

    companion object {
        val Empty: BoundedProtocolList<RelationOmissionDocument> =
            (BoundedProtocolList.create(emptyList<RelationOmissionDocument>()) as Refinement.Refined).value

        fun create(
            provider: RelationProviderDocument,
            reason: RelationLimitationDocument,
            measurement: RelationOmissionMeasurementDocument,
            samples: RelationOmissionSamplesDocument,
            cause: RelationOmissionCauseDocument,
        ): Refinement<RelationOmissionDocument, RelationOmissionDocumentFailure> {
            val minimum =
                samples.locations.values.size +
                    if (samples.retention == RelationOmissionSampleRetentionDocument.TRUNCATED) 1 else 0
            if (measurement is RelationOmissionMeasurementDocument.ObservedOnPage && measurement.items.value < minimum)
                return Refinement.Rejected(RelationOmissionDocumentFailure.INCONSISTENT_SAMPLE_MEASUREMENT)
            if (!cause.explains(reason)) return Refinement.Rejected(RelationOmissionDocumentFailure.INCONSISTENT_CAUSE)
            return Refinement.Refined(RelationOmissionDocument(provider, reason, measurement, samples, cause))
        }
    }
}

/** Each named construct leaves only the provider incomplete; an unattributed cause explains any reason. */
private fun RelationOmissionCauseDocument.explains(reason: RelationLimitationDocument): Boolean =
    when (this) {
        RelationOmissionCauseDocument.Unattributed -> true
        is RelationOmissionCauseDocument.ConventionSearch,
        is RelationOmissionCauseDocument.UnreadableLibrary -> reason == RelationLimitationDocument.PROVIDER_INCOMPLETE
    }
