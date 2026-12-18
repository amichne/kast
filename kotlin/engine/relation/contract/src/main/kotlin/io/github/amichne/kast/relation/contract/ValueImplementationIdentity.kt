package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.evidence.read.CanonicalWriter

/** Observation counters do not identify the compiler relationship or its qualifications. */
@JvmInline
internal value class ValueImplementationIdentity private constructor(val canonical: CanonicalMaterial) {
    companion object {
        fun from(batch: RelationBatch, coverage: ValueImplementationCoverage): ValueImplementationIdentity =
            ValueImplementationIdentity(
                CanonicalMaterial.build {
                    field(batch.request.subject.fingerprint.value)
                    field(batch.request.scopeFingerprint.value)
                    field(batch.request.boundary.canonical(batch.request.subject))
                    when (val position = batch.request.position) {
                        RelationReadPosition.Start -> field("START")
                        is RelationReadPosition.Resume -> {
                            field("RESUME")
                            field(position.continuation.fingerprint.value)
                        }
                    }
                    field(batch.facts.size.toString())
                    batch.facts.forEach { field(it.canonicalProjection()) }
                    field(batch.scopeExclusions.size.toString())
                    batch.scopeExclusions.forEach { field(it.canonicalProjection()) }
                    field(batch.omissions.size.toString())
                    batch.omissions.forEach { omission(it) }
                    implementationCoverage(coverage)
                }
            )
    }
}

private fun CanonicalWriter.omission(value: RelationOmissionEvidence) {
    field(value.provider.name)
    field(value.reason.name)
    when (val measurement = value.measurement) {
        is RelationOmissionMeasurement.ObservedOnPage -> {
            field("OBSERVED_ON_PAGE")
            field(measurement.items.value.toString())
        }
        RelationOmissionMeasurement.UnmeasuredOnPage -> field("UNMEASURED_ON_PAGE")
    }
    field(value.samples.retention.name)
    field(value.samples.locations.size.toString())
    value.samples.locations.forEach { occurrence ->
        field(occurrence.file.stableValue)
        range(occurrence.range)
    }
    omissionCause(value.cause)
}

private fun CanonicalWriter.omissionCause(cause: RelationOmissionCause) {
    when (cause) {
        RelationOmissionCause.Unattributed -> field("UNATTRIBUTED")
        is RelationOmissionCause.ConventionSearch ->
            when (val gap = cause.gap) {
                is ConventionSearchGap.NoProvider -> {
                    field("CONVENTION_NO_PROVIDER")
                    field(gap.role.name)
                }
                ConventionSearchGap.CompiledDeclaration -> field("CONVENTION_COMPILED_DECLARATION")
                is ConventionSearchGap.TypeLink -> {
                    field("CONVENTION_TYPE_LINK")
                    field(gap.role.name)
                    when (val location = gap.location) {
                        is RelationOmissionSample.Located -> {
                            field("LOCATED")
                            field(location.occurrence.file.stableValue)
                            range(location.occurrence.range)
                        }
                        RelationOmissionSample.Unavailable -> field("UNAVAILABLE")
                    }
                }
            }
    }
}

private fun CanonicalWriter.implementationCoverage(coverage: ValueImplementationCoverage) {
    when (coverage) {
        is ValueImplementationCoverage.Exhausted -> {
            field("EXHAUSTED")
            field(coverage.evidence.exactCount.value.toString())
        }
        is ValueImplementationCoverage.Incomplete -> {
            val evidence = coverage.evidence
            when (evidence) {
                is RelationIncompleteCoverage.Resumable -> {
                    field("RESUMABLE")
                    field(evidence.continuation.fingerprint.value)
                }
                is RelationIncompleteCoverage.TerminalIncomplete -> field("TERMINAL_INCOMPLETE")
                is RelationIncompleteCoverage.Refused -> field("REFUSED")
            }
            field(evidence.knownMinimum.value.toString())
            field(evidence.limitations.size.toString())
            evidence.limitations.sortedBy { it.ordinal }.forEach { field(it.name) }
        }
    }
}
