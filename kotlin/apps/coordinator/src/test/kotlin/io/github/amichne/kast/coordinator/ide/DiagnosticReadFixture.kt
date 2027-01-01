package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DiagnosticCheckRequest
import io.github.amichne.kast.protocol.contract.ProtocolCount
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.wire.presentation.OperationPreparation
import io.github.amichne.kast.protocol.wire.presentation.canonicalCliRequestPreparers
import org.junit.jupiter.api.assertInstanceOf

/** A read that the installed Control sends, for tests in which the kind of the read does not matter. */
internal fun diagnosticReadFixture(): HostOperation.Read =
    admitted(
        HostOperation.Read.admit(
            assertInstanceOf<OperationPreparation.Prepared>(
                    canonicalCliRequestPreparers()
                        .diagnosticCheck
                        .prepare(
                            DiagnosticCheckRequest(
                                admitted(ProtocolText.parse("src")),
                                admitted(ProtocolCount.parse(10)),
                            )
                        )
                )
                .request
        )
    )

private fun <Value> admitted(parsed: Refinement<Value, *>): Value =
    assertInstanceOf<Refinement.Refined<Value>>(parsed).value
