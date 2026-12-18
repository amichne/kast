package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.ValueFlowObligation
import io.github.amichne.kast.relation.contract.ValueFlowObligationEvidence
import io.github.amichne.kast.relation.contract.ValueFlowStopLocation
import io.github.amichne.kast.relation.contract.stopLocation
import junit.framework.TestCase.assertTrue

/** A stop at an expression names that expression; only a grant stop keeps no evidence (#1441). */
internal fun assertExpressionStopsNamed(obligations: List<ValueFlowObligation>) {
    val unnamed =
        obligations.filter { obligation ->
            obligation.cause.stopLocation == ValueFlowStopLocation.EXPRESSION &&
                obligation.evidence == ValueFlowObligationEvidence.None
        }
    assertTrue("An expression stop names no expression: $unnamed", unnamed.isEmpty())
}
