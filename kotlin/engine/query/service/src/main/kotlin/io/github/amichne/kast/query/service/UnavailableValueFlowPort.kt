package io.github.amichne.kast.query.service

import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.relation.contract.ValueFlowCompilerPort
import io.github.amichne.kast.relation.contract.ValueFlowRead
import io.github.amichne.kast.relation.contract.ValueFlowRejection
import io.github.amichne.kast.relation.contract.ValueNativeOperation

/** The port of a service with no compiler value flow: each read is rejected as unconfigured, and nothing is placed. */
internal val unavailableValueFlowPort = ValueFlowCompilerPort.withoutPlacement {
    ValueFlowRead.Rejected(
        ValueFlowRejection.Native.PortUnconfigured(ValueNativeOperation.FLOW_READ),
        RelationWorkCount.NONE,
    )
}
