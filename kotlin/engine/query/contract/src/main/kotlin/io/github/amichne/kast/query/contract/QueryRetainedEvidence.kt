package io.github.amichne.kast.query.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

internal const val RETAINED_STATE_BASE_BYTES = 512L
private const val RETAINED_STATE_OVERHEAD_MULTIPLIER = 8L
private const val MAX_UTF8_BYTES_PER_UTF16_CODE_UNIT = 3L

/** Authority, copied coverage, and resource evidence retained with immutable rows. */
internal fun Refinement<QueryCount, QueryCountFailure>.refinedCount(): QueryCount =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("A collection size cannot be negative")
    }

internal fun QueryCoverage.copyCoverage(): QueryCoverage =
    when (this) {
        is QueryCoverage.Complete -> copy()
        is QueryCoverage.Qualified ->
            when (val copied = QueryCoverage.Qualified.create(knownMinimum, limitations.toSet())) {
                is Refinement.Refined -> copied.value
                is Refinement.Rejected -> error("A partial query result lost its limitations")
            }
    }

internal fun QuerySymbol.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    selector.lease != lease ||
        textMatches.values.any { it.lease != lease } ||
        connections.any { fact ->
            fact.authority != lease.identity ||
                fact.subject.lease != lease ||
                fact.source.lease != lease ||
                fact.target.lease != lease
        }

internal fun QueryResult.hasForeignBasis(
    lease: SemanticReadAuthority,
    basis: QueryRetainedCapture = QueryRetainedCapture.Initial,
    observation: QueryRetainedBasisObservation = QueryRetainedBasisObservation.None,
): Boolean =
    rows.hasForeignBasis(lease, basis, observation) ||
        failures.any { it.hasForeignBasis(lease) } ||
        omissions.any { it.subject.lease != lease } ||
        walkObservations.any { it.subject.lease != lease } ||
        referenceObservations.any { it.target.lease != lease || it.authority != lease.identity } ||
        discoveryObservations.any { it.authority != lease } ||
        relationObservations.any { it.question.subject.lease != lease }

private fun QueryRows.hasForeignBasis(
    lease: SemanticReadAuthority,
    basis: QueryRetainedCapture,
    observation: QueryRetainedBasisObservation,
): Boolean =
    when (val resultRows = this) {
        is QueryRows.ImpactWitness -> resultRows.view.ledger.hasForeignBasis(lease)
        is QueryRows.Symbols -> resultRows.values.any { it.hasForeignBasis(lease) }
        is QueryRows.ValuePaths ->
            resultRows.values.any { it.hasForeignBasis(lease) } ||
                when (val witness = resultRows.accounting) {
                    QueryValuePathAccounting.EvidenceOnly -> false
                    is QueryValuePathAccounting.Investigated ->
                        basis.hasForeignLedgerBasis(witness.ledger, lease, observation)
                }
        is QueryRows.Occurrences ->
            resultRows.values.any { occurrence ->
                when (occurrence) {
                    is QueryOccurrence.Reference ->
                        occurrence.value.target.lease != lease || occurrence.value.authority != lease.identity
                    is QueryOccurrence.Declaration -> occurrence.symbol.hasForeignBasis(lease)
                }
            }
        is QueryRows.Bindings ->
            resultRows.values.any { row ->
                row.left.value.symbol.hasForeignBasis(lease) || row.right.value.symbol.hasForeignBasis(lease)
            }
    }

internal fun QueryItemFailure.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    when (this) {
        is QueryItemFailure.Refinement -> candidate.lease != lease
        is QueryItemFailure.Visibility -> selector.lease != lease
        is QueryItemFailure.ExactReference -> selector.lease != lease
        is QueryItemFailure.PredicateUnproven -> selector.lease != lease
        is QueryItemFailure.Source -> selector.lease != lease
        is QueryItemFailure.Facts -> selector.lease != lease
        is QueryItemFailure.Relation -> selector.lease != lease
        is QueryItemFailure.Walk -> selector.lease != lease
        is QueryItemFailure.CallAbsence -> selector.lease != lease
    }

internal fun retainedStorageBytes(
    rows: List<QuerySymbol>,
    failures: List<QueryItemFailure>,
    omissions: List<QueryRelationOmission>,
    walkObservations: List<QueryWalkObservation>,
    coverage: QueryCoverage,
    progress: QueryContinuationState?,
    lease: SemanticReadAuthority,
    references: List<io.github.amichne.kast.relation.contract.RelationReferenceOccurrence>,
    discoveries: List<QueryDiscoveryObservation>,
    relations: List<QueryRelationObservation>,
    checkpointBytes: Long = (progress as? QueryContinuationState.Resumable)?.checkpoint?.retainedBytes ?: 0L,
): Long {
    val sourceText =
        rows.fold(0L) { size, row ->
            val returned = row.source as? QuerySymbolSource.Returned
            size.saturatedAdd(returned?.value?.text?.utf8UpperBound() ?: 0L)
        }
    val relationEvidence =
        rows.fold(0L) { size, row ->
            row.connections.fold(size) { total, fact ->
                total.saturatedAdd(fact.canonicalProjection().utf8UpperBound())
            }
        }
    val checkpoint = (progress as? QueryContinuationState.Resumable)?.checkpoint
    val priorRetainedSource = (checkpoint?.plan as? AdmittedQueryPlan.Retained)?.source?.retainedBytes ?: 0L
    return RETAINED_STATE_BASE_BYTES.saturatedAdd(rows.toString().utf8UpperBound())
        .saturatedAdd(failures.toString().utf8UpperBound())
        .saturatedAdd(omissions.toString().utf8UpperBound())
        .saturatedAdd(walkObservations.toString().utf8UpperBound())
        .saturatedAdd(
            walkObservations.sumOf { observation ->
                observation.callbackObservations.sumOf { it.observation.retainedBytes } +
                    observation.callableObservations.sumOf { it.observation.retainedBytes } +
                    observation.scopeExclusions.sumOf { it.exclusion.canonicalProjection().utf8UpperBound() }
            }
        )
        .saturatedAdd(coverage.retainedCoverageBytes())
        .saturatedAdd(lease.toString().utf8UpperBound())
        .saturatedAdd(sourceText)
        .saturatedAdd(rows.fold(0L) { size, row -> size.saturatedAdd(row.textMatches.projectedUtf8Size()) })
        .saturatedAdd(relationEvidence)
        .saturatedAdd(references.sumOf { it.retainedBytes })
        .saturatedAdd(discoveries.sumOf { it.retainedBytes })
        .saturatedAdd(relations.sumOf { it.retainedBytes })
        .saturatedMultiply(RETAINED_STATE_OVERHEAD_MULTIPLIER)
        // These owners already provide conservative byte charges; retain them without scaling their proof again.
        .saturatedAdd(checkpointBytes)
        .saturatedAdd(priorRetainedSource)
}

internal fun CanonicalMaterial.utf8UpperBound(): Long =
    length.toLong().saturatedMultiply(MAX_UTF8_BYTES_PER_UTF16_CODE_UNIT)

internal fun String.utf8UpperBound(): Long = length.toLong().saturatedMultiply(MAX_UTF8_BYTES_PER_UTF16_CODE_UNIT)

/** Keeps the prior accounting ceiling without strings or process-specific object hashes. */
internal fun QueryCoverage.retainedCoverageBytes(): Long =
    when (this) {
        is QueryCoverage.Complete ->
            COMPLETE_COVERAGE_BASE_BYTES.saturatedAdd(
                resultCount.decimalUnits().saturatedMultiply(MAX_UTF8_BYTES_PER_UTF16_CODE_UNIT)
            )
        is QueryCoverage.Qualified -> QUALIFIED_COVERAGE_BYTES
    }

private fun QueryCount.decimalUnits(): Long {
    var remaining = value
    var units = 1L
    while (remaining >= DECIMAL_RADIX) {
        remaining /= DECIMAL_RADIX
        units++
    }
    return units
}

private const val COMPLETE_COVERAGE_BASE_BYTES = 120L
private const val QUALIFIED_COVERAGE_BYTES = 210L
private const val DECIMAL_RADIX = 10

internal fun Long.saturatedAdd(other: Long): Long =
    if (this < 0L || other < 0L || this > Long.MAX_VALUE - other) Long.MAX_VALUE else this + other

internal fun Long.saturatedMultiply(other: Long): Long =
    if (this < 0L || other < 0L || this > Long.MAX_VALUE / other) Long.MAX_VALUE else this * other
