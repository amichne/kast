package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.kernel.Refinement

@JvmInline
value class HostedEndpointOwnerPid private constructor(val value: Long) {
    companion object {
        fun parse(raw: String): Refinement<HostedEndpointOwnerPid, HostFailure> =
            raw.toLongOrNull()?.takeIf { it > 0 }?.let { Refinement.Refined(HostedEndpointOwnerPid(it)) }
                ?: Refinement.Rejected(HostFailure.DESCRIPTOR_REJECTED)
    }
}
