package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.protocol.contract.QueryImpactSourceFailureCode
import io.github.amichne.kast.protocol.contract.QueryImpactSourceFailureDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceRejectionReason
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.query.contract.QueryBudget

/** The part of [budget] that a read keeps after its reference checks and the work it already examined. */
internal fun QueryReferenceAuthority.remainingResources(
    budget: QueryBudget,
    examinedWork: Long,
): Refinement<ResourceBudget, QueryRunRejection> =
    when (val remaining = remainingReadBudget(budget.resources)) {
        is Refinement.Refined ->
            when (val work = budget.resources.intersect(remaining.value).remainingAfter(examinedWork, 0L)) {
                is Refinement.Refined -> Refinement.Refined(work.value)
                is Refinement.Rejected ->
                    Refinement.Rejected(
                        QueryRunRejection.ImpactSourceRejected(
                            QueryImpactSourceFailureDocument.Admission(
                                QueryImpactSourceFailureCode.WORK_LIMIT_REACHED,
                                queryPosition(0),
                            )
                        )
                    )
            }
        is Refinement.Rejected ->
            Refinement.Rejected(
                QueryRunRejection.ReferenceRejected(
                    queryPosition(0),
                    when (remaining.failure) {
                        ReadReacquisitionBudgetFailure.WORK_LIMIT_REACHED ->
                            QueryReferenceRejectionReason.REVALIDATION_WORK_LIMIT_REACHED
                        ReadReacquisitionBudgetFailure.TIME_LIMIT_REACHED ->
                            QueryReferenceRejectionReason.REVALIDATION_TIME_LIMIT_REACHED
                    },
                )
            )
    }
