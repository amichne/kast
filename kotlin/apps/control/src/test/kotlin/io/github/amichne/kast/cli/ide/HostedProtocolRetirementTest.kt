package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.coordinator.ide.HostDescriptor
import io.github.amichne.kast.coordinator.ide.HostDocuments
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.ide.HostedEndpointOwnerPid
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HostedProtocolRetirementTest {
    private val root = canonicalRootFixture(Path.of("/workspace"))
    private val descriptor =
        HostDescriptor(
            (HostedEndpointOwnerPid.parse("123") as Refinement.Refined).value,
            UUID.fromString("00000000-0000-0000-0000-000000000001"),
        )

    @Test
    fun `old descriptor protocol is unavailable even with otherwise valid metadata`() {
        val raw = HostedDescriptorFixture.endpoint("/workspace", "/tmp/host.sock", descriptor.host, protocol = 2)
        assertEquals(
            Refinement.Rejected(HostFailure.DESCRIPTOR_REJECTED),
            HostDocuments.descriptor(raw.toByteArray(), root, Path.of("/tmp/host.sock")),
        )
    }
}
