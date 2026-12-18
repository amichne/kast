package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Exercise the storage tool boundary with a fixture executable. Only the IDE itself can verify the record format. */
class WorkspaceSeedCopyTest {
    @Test
    fun `a private detached table and all indexes fit even when cached contents do not`(@TempDir root: Path) {
        val fixture = Copy(root)
        fixture.tool("safe")
        assertEquals(WorkspaceSeedSnapshotOutcome.Compacted(fixture.reason), fixture.capture())
        val snapshot = fixture.snapshot
        assertEquals("safe", Files.readString(snapshot.resolve("caches/records.dat")))
        assertEquals("names", Files.readString(snapshot.resolve("caches/names.dat")))
        assertEquals("index", Files.readString(snapshot.resolve("index/saved")))
        assertFalse(Files.exists(snapshot.resolve("caches/content.dat")))
        assertFalse(Files.exists(snapshot.resolve("caches/content.dat.hashToId")))
        assertFalse(
            Files.list(snapshot).use { files -> files.anyMatch { it.fileName.toString().startsWith("index-records-") } }
        )
        assertEquals("live", Files.readString(fixture.source.resolve("caches/records.dat")))
        assertEquals("bytes", Files.readString(fixture.source.resolve("caches/content.dat")))
    }

    @Test
    fun `a storage tool cannot grow the table past the reserved budget`(@TempDir root: Path) {
        val fixture = Copy(root)
        fixture.tool("larger")
        assertEquals(WorkspaceSeedSnapshotOutcome.CaptureFailed, fixture.capture())
        assertTrue(Files.notExists(fixture.snapshot))
        assertEquals("live", Files.readString(fixture.source.resolve("caches/records.dat")))
    }

    private class Copy(root: Path) {
        private val store = ContainerStore(root.toRealPath().resolve("store"), platform())
        private val runtime = containerRuntimeFixture(store, jbr = mapOf("bin/java" to "#!/bin/sh\nexit 2\n"))
        private val donor =
            (store.create(creation(store, root, "donor", null, WorkspaceDependencySharing.SHARED), runtime)
                    as Refinement.Refined)
                .value
        val source: Path = donor.state.resolve("system")
        val snapshot: Path =
            store.root
                .resolve("shared/seeds")
                .resolve(WorkspaceSeedSnapshots.snapshotKey(runtime, donor.gradleHome))
                .resolve("system")
        val reason = WorkspaceSeedCloneUnsupported.REFLINK_REFUSED

        init {
            replaceExit(donor, exitRecord())
            Files.writeString(source.resolve("caches/records.dat"), "live")
            Files.writeString(source.resolve("caches/names.dat"), "names")
            Files.writeString(source.resolve("caches/content.dat"), "bytes")
            Files.writeString(source.resolve("caches/content.dat.hashToId"), "mapping")
            Files.writeString(source.resolve("index/saved"), "index")
        }

        fun tool(output: String) {
            val java = runtime.root.resolve(runtime.manifest.platform.javaHome).resolve("bin/java")
            Files.setPosixFilePermissions(java, PosixFilePermissions.fromString("rwx------"))
            Files.writeString(
                java,
                "#!/bin/sh\nset -eu\ntest -f \"\$4/names.dat\"\nprintf '%s' '$output' > \"\$4/records.dat\"\n",
            )
        }

        fun capture() =
            WorkspaceSeedSnapshots(store) { 28L }.capture(donor) { _, _ -> WorkspaceSeedClone.Unsupported(reason) }
    }
}
