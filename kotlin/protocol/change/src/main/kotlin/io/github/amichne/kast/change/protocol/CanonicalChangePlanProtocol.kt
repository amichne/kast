package io.github.amichne.kast.change.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ProtocolText

internal fun io.github.amichne.kast.change.contract.ChangePlanIdentity.protocolText(): ProtocolText =
    when (val parsed = ProtocolText.parse(value)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("canonical change plan identity is protocol text")
    }
