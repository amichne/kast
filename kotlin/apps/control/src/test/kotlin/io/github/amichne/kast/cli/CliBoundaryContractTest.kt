package io.github.amichne.kast.cli

import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.CanonicalRootFailure
import io.github.amichne.kast.distribution.managed.FilesystemCanonicalRootDiscovery
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CliBoundaryContractTest {
    @Test
    fun `semantic rejection is data and exits successfully`() {
        val rejected =
            CliExit.OperationRejected(
                CanonicalJsonDocument.generated(TestRejectedCliDocument.serializer())
                    .create(TestRejectedCliDocument("rejected", "selector-stale"))
            )

        assertEquals(0, rejected.code)
    }

    @Test
    fun `root discovery returns nearest canonical settings owner`(@TempDir temporary: Path) {
        val root = Files.createDirectories(temporary.resolve("repo"))
        Files.writeString(root.resolve("settings.gradle.kts"), "rootProject.name = \"fixture\"")
        val nested = Files.createDirectories(root.resolve("module/src"))

        val discovered = FilesystemCanonicalRootDiscovery.discover(nested).discoveredRoot()

        assertEquals(root.toRealPath(), discovered.path)
        assertEquals(
            CanonicalRootDiscovery.Rejected(CanonicalRootFailure.ROOT_MARKER_NOT_FOUND),
            FilesystemCanonicalRootDiscovery.discover(temporary.resolve("outside").also(Files::createDirectory)),
        )
    }

    private fun CanonicalRootDiscovery.discoveredRoot(): CanonicalRoot =
        when (this) {
            is CanonicalRootDiscovery.Discovered -> root
            is CanonicalRootDiscovery.Rejected -> error("Expected discovered root, got $failure")
        }
}

@Serializable
private data class TestRejectedCliDocument(
    val status: String,
    val reason: String,
)
