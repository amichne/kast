package io.github.amichne.kast.cli

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.DeclarationKeyCandidateDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryRunRejection

/** A rejected key with one candidate, for the tests of its wire shape, recovery and exit status. */
internal fun declarationKeyRejection(reason: DeclarationKeyRejectionReason): QueryRunRejection.DeclarationKeyRejected {
    val candidate =
        DeclarationKeyCandidateDocument(
            DeclarationKeyDocument.parse("v1:function:demo.run:(kotlin.Int)").refined(),
            ProtocolText.parse("/workspace/src/Run.kt").refined(),
            ProtocolOffset.parse(17).refined(),
        )
    return QueryRunRejection.DeclarationKeyRejected(
        key = DeclarationKeyDocument.parse("v1:function:demo.run:()").refined(),
        reason = reason,
        candidates = BoundedProtocolList.create(listOf(candidate)).refined(),
        omittedCandidates = 3,
    )
}

private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("Invalid key fixture: $failure")
    }
