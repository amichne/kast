package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.coordinator.ide.HostDescriptor
import io.github.amichne.kast.coordinator.ide.HostDocuments
import io.github.amichne.kast.coordinator.ide.HostExchange
import io.github.amichne.kast.coordinator.ide.HostOperation
import io.github.amichne.kast.coordinator.ide.HostedEndpointOwnerPid
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class HostReadinessTest {
    private val root = canonicalRootFixture(Path.of("/workspace"))
    private val descriptor =
        HostDescriptor(
            (HostedEndpointOwnerPid.parse("123") as Refinement.Refined).value,
            UUID.fromString("00000000-0000-0000-0000-000000000001"),
        )

    @Test
    fun `status admits observed cold and ready states and rejects invented importing state`() {
        for (name in listOf("cold", "ready")) {
            val document = checkNotNull(javaClass.getResource("/hosted-readiness/$name.json")).readText()
            assertInstanceOf(
                HostExchange.Received::class.java,
                HostDocuments.response(document.toByteArray(), root, HostOperation.Status, descriptor),
            )
            val unknown = document.replace(if (name == "cold") "unavailable" else "admission_ready", "importing")
            assertInstanceOf(
                HostExchange.Rejected::class.java,
                HostDocuments.response(unknown.toByteArray(), root, HostOperation.Status, descriptor),
            )
        }
    }
}
