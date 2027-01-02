package io.github.amichne.kast.coordinator

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class VersionedServiceLifecycleTest {
    @Test
    fun `one installation keeps its identity across generations and separate installations differ`(
        @TempDir root: Path
    ) {
        val first = product(root.resolve("a"))
        assertEquals(identity(first), identity(first))
        assertNotEquals(identity(first), identity(product(root.resolve("b"))))
    }

    @Test
    fun `a changed payload changes the installation identity`(@TempDir root: Path) {
        val installation = product(root.resolve("product"))
        val before = identity(installation)
        Files.writeString(installation.resolve("lib/control.jar"), "different payload")
        assertNotEquals(before, identity(installation))
    }

    @Test
    fun `an installation path through a symbolic link rejects`(@TempDir root: Path) {
        val link = Files.createSymbolicLink(root.toRealPath().resolve("alias"), product(root.resolve("product")))
        assertEquals(Refinement.Rejected(InstallationStateFailure.PATH_REJECTED), admit(link))
    }

    @Test
    fun `current distribution above historical inventory ceiling is admitted`(@TempDir root: Path) {
        val installation = product(root.resolve("product"))
        repeat(4_097) { Files.writeString(installation.resolve("share/resource-$it"), "") }
        assertTrue(admit(installation) is Refinement.Refined)
    }

    @Test
    fun `traversal budget applies across all payload trees`(@TempDir root: Path) {
        val installation = product(root.resolve("product"))
        // Each tree fits individually; their combined entries exceed the installed traversal budget.
        for (tree in listOf("bin", "lib", "share")) {
            repeat(11_000) { Files.createDirectory(installation.resolve("$tree/d-$it")) }
        }
        assertEquals(
            Refinement.Rejected(InstallationStateFailure.PAYLOAD_LIMIT_EXCEEDED),
            admit(installation),
        )
        assertFalse(Files.exists(installation.resolve("state")))
    }

    @Test
    fun `shared admission preserves the historical payload identity bytes`(@TempDir root: Path) {
        val installation = product(root.resolve("product"))
        val expected = java.security.MessageDigest.getInstance("SHA-256")
        expected.update(installation.toString().toByteArray())
        for ((path, content) in listOf("bin/kast" to "launcher", "lib/control.jar" to "payload")) {
            expected.update(0)
            expected.update(path.toByteArray())
            expected.update(0)
            expected.update(content.toByteArray())
        }
        assertEquals("sha256:" + java.util.HexFormat.of().formatHex(expected.digest()), identity(installation))
    }

    private fun admit(installation: Path) =
        CoordinatorInstallationState.admitSemantic(installation, CoordinatorServiceGeneration.fresh())

    private fun identity(installation: Path): String =
        (admit(installation) as Refinement.Refined).value.installationId.value

    private fun product(root: Path): Path {
        listOf("bin", "lib", "share").forEach { Files.createDirectories(root.resolve(it)) }
        Files.writeString(root.resolve("lib/control.jar"), "payload")
        Files.writeString(root.resolve("bin/kast"), "launcher")
        return root.toRealPath()
    }
}
