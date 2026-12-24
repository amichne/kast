package io.github.amichne.kast.protocol.registry

import io.github.amichne.kast.protocol.contract.CanonicalOperation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HostedOperationProjectionTest {
    @Test
    fun `only add declaration is advertised for hosted change`() {
        assertEquals(
            HostedVariants.Intents(setOf(HostedChangeIntent.ADD_DECLARATION)),
            CanonicalOperationDefinitions.change.hostedVariants,
        )
        assertEquals(
            CanonicalOperationDefinitions.all
                .filterNot { it.operation in setOf(CanonicalOperation.CHANGE, CanonicalOperation.CHANGE_PLAN) }
                .associate { it.operation to HostedVariants.None },
            CanonicalOperationDefinitions.all
                .filterNot { it.operation in setOf(CanonicalOperation.CHANGE, CanonicalOperation.CHANGE_PLAN) }
                .associate { it.operation to it.hostedVariants },
        )
    }
}
