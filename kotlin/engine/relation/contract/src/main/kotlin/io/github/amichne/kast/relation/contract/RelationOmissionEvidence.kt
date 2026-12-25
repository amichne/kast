package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement

/** Counts observed rejected provider items on this page; never estimates the number of missing edges. */
sealed interface RelationOmissionMeasurement {
    data class ObservedOnPage(val items: RelationWorkCount) : RelationOmissionMeasurement

    data object UnmeasuredOnPage : RelationOmissionMeasurement
}

/**
 * The suggested next action for one omission. It claims only what the omission evidence holds. An unresolved target
 * carries no compiler diagnostic, so its action is to check diagnostics at the omitted locations: an error there
 * explains the omission, and a clean file means that Kast could not resolve the reference.
 */

/**
 * The suggested next action for one omission. It claims only what the omission evidence holds. An unresolved target
 * carries no compiler diagnostic, so its action is to check diagnostics at the omitted locations: an error there
 * explains the omission, and a clean file means that Kast could not resolve the reference.
 */
enum class RelationRemediation {
    INCREASE_READ_LIMIT,
    WAIT_FOR_INDEXING,
    CHECK_DIAGNOSTICS,
    USE_SUPPORTED_DECLARATIONS,
    RETRY_PROVIDER,
    REPAIR_PROVIDER,
    READ_OMITTED_SOURCE,
}

enum class RelationOmissionEvidenceFailure {
    INCONSISTENT_SAMPLE_MEASUREMENT,
    INCONSISTENT_CAUSE,
}

/** Detached diagnostic evidence. Samples are bounded and cannot confer relation authority. */
@ConsistentCopyVisibility
data class RelationOmissionEvidence
private constructor(
    val provider: RelationProviderKind,
    val reason: RelationLimitation,
    val measurement: RelationOmissionMeasurement,
    val samples: RelationOmissionSamples,
    val cause: RelationOmissionCause,
) {
    /** The omitted places that [samples] does not hold. A place that the provider observed twice counts twice. */
    val unsampled: Long
        get() =
            when (samples.retention) {
                RelationOmissionSampleRetention.COMPLETE -> 0L
                RelationOmissionSampleRetention.TRUNCATED ->
                    when (val measured = measurement) {
                        is RelationOmissionMeasurement.ObservedOnPage -> measured.items.value - samples.locations.size
                        RelationOmissionMeasurement.UnmeasuredOnPage -> 1L
                    }
            }

    val remediation: RelationRemediation
        get() =
            when (reason) {
                RelationLimitation.RESULT_LIMIT_REACHED,
                RelationLimitation.BYTE_LIMIT_REACHED,
                RelationLimitation.WORK_LIMIT_REACHED,
                RelationLimitation.TIME_LIMIT_REACHED,
                RelationLimitation.CANDIDATE_LIMIT_REACHED,
                RelationLimitation.RETENTION_LIMIT_REACHED -> RelationRemediation.INCREASE_READ_LIMIT
                RelationLimitation.DUMB_MODE_TRANSITION -> RelationRemediation.WAIT_FOR_INDEXING
                RelationLimitation.UNRESOLVED_TARGET -> RelationRemediation.CHECK_DIAGNOSTICS
                RelationLimitation.UNSUPPORTED_ITEM -> RelationRemediation.USE_SUPPORTED_DECLARATIONS
                RelationLimitation.PROVIDER_FAILURE -> RelationRemediation.RETRY_PROVIDER
                RelationLimitation.PROVIDER_INCOMPLETE,
                RelationLimitation.PROVIDER_STALLED,
                RelationLimitation.PARTITION_INVENTORY_UNAVAILABLE -> RelationRemediation.REPAIR_PROVIDER
                RelationLimitation.SOURCE_NOT_IMPORTED -> RelationRemediation.READ_OMITTED_SOURCE
            }

    companion object {
        fun unmeasured(provider: RelationProviderKind, reason: RelationLimitation): RelationOmissionEvidence =
            RelationOmissionEvidence(
                provider,
                reason,
                RelationOmissionMeasurement.UnmeasuredOnPage,
                RelationOmissionSamples.Empty,
                RelationOmissionCause.Unattributed,
            )

        fun fromObservedPage(
            provider: RelationProviderKind,
            reason: RelationLimitation,
            measurement: RelationOmissionMeasurement,
            samples: RelationOmissionSamples,
            cause: RelationOmissionCause,
        ): Refinement<RelationOmissionEvidence, RelationOmissionEvidenceFailure> {
            val minimum =
                samples.locations.size + if (samples.retention == RelationOmissionSampleRetention.TRUNCATED) 1 else 0
            if (measurement is RelationOmissionMeasurement.ObservedOnPage && measurement.items.value < minimum)
                return Refinement.Rejected(RelationOmissionEvidenceFailure.INCONSISTENT_SAMPLE_MEASUREMENT)
            if (!cause.explains(reason)) return Refinement.Rejected(RelationOmissionEvidenceFailure.INCONSISTENT_CAUSE)
            return Refinement.Refined(
                RelationOmissionEvidence(
                    provider = provider,
                    reason = reason,
                    measurement = measurement,
                    samples = samples,
                    cause = cause,
                )
            )
        }
    }
}

sealed interface RelationOmissionSample {
    data class Located(val occurrence: RelationOccurrence) : RelationOmissionSample

    data object Unavailable : RelationOmissionSample
}
