package io.github.amichne.kast.change.protocol

import io.github.amichne.kast.change.contract.ChangePlanningFailure
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangePlanRejection
import io.github.amichne.kast.protocol.contract.ProtocolText

internal fun io.github.amichne.kast.change.contract.ChangePlanIdentity.protocolText(): ProtocolText =
    when (val parsed = ProtocolText.parse(value)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("canonical change plan identity is protocol text")
    }

internal fun ChangePlanningFailure.protocol(): ChangePlanRejection =
    when (this) {
        ChangePlanningFailure.RELATION_EVIDENCE_REQUIRED,
        ChangePlanningFailure.RELATION_EVIDENCE_INCOMPLETE -> ChangePlanRejection.RELATION_READ_REQUIRED
        ChangePlanningFailure.TRAVERSAL_EVIDENCE_REQUIRED -> ChangePlanRejection.INTENT_REJECTED
        ChangePlanningFailure.TRAVERSAL_EVIDENCE_INCOMPLETE -> ChangePlanRejection.REQUIRED_TRAVERSAL_INCOMPLETE
        ChangePlanningFailure.DIAGNOSTIC_EVIDENCE_REQUIRED,
        ChangePlanningFailure.DIAGNOSTIC_EVIDENCE_INCOMPLETE -> ChangePlanRejection.DIAGNOSTIC_CHECK_REQUIRED
        ChangePlanningFailure.EVIDENCE_LEASE_MISMATCH,
        ChangePlanningFailure.EVIDENCE_TARGET_MISMATCH -> ChangePlanRejection.EXACT_SYMBOL_REQUIRED
    }
