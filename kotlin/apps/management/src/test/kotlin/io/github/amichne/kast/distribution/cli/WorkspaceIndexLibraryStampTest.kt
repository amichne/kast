package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.GradleLibraryFile
import io.github.amichne.kast.distribution.contract.GradleLibraryStampRestoration
import io.github.amichne.kast.distribution.contract.GradleLibraryStamps
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceIndexLibraryStampTest {
    @Test
    fun `a stamp table reaches import as data and never enters the snapshot`(@TempDir temporary: Path) {
        val store = artifactStore(temporary)
        val runtime = containerRuntimeFixture(store)
        val exported = exportedArtifact(store, temporary, runtime)
        deleteTree(store.root.resolve("shared/seeds"))
        val table = GradleLibraryStamps(listOf(GradleLibraryFile("caches/modules-2/files-2.1/a/b/1/c/b-1.jar", 3, ABC)))
        val artifact =
            rewritten(exported, temporary.resolve("stamped.zip")) {
                add(GradleLibraryStamps.ENTRY to containerJson.encodeToString(table))
            }
        assertTrue(
            importWorkspaceIndex(store, runtime, store.sharedGradleHome, artifact) is WorkspaceIndexImport.Installed
        )
        val published = Files.walk(store.root.resolve("shared/seeds")).use { paths -> paths.toList() }
        assertFalse(published.any { it.fileName.toString() == GradleLibraryStamps.ENTRY })
        assertFalse(published.any { it.fileName.toString().startsWith("index-records-") })
    }

    @Test
    fun `a repeated or invalid stamp table rejects the whole artifact`(@TempDir temporary: Path) {
        val store = artifactStore(temporary)
        val runtime = containerRuntimeFixture(store)
        val exported = exportedArtifact(store, temporary, runtime)
        deleteTree(store.root.resolve("shared/seeds"))
        val valid = GradleLibraryFile("caches/a.jar", 3, ABC)
        fun stamped(table: String) =
            rewritten(exported, temporary.resolve("stamped.zip")) { add(GradleLibraryStamps.ENTRY to table) }
        val good = containerJson.encodeToString(GradleLibraryStamps(listOf(valid)))
        // A ZIP writer refuses a repeated name, so give the second entry one of equal length and patch the bytes.
        val placeholder = GradleLibraryStamps.ENTRY.dropLast(1) + "_"
        val twice =
            rewritten(exported, temporary.resolve("twice.zip")) {
                add(GradleLibraryStamps.ENTRY to good)
                add(placeholder to good)
            }
        Files.write(
            twice,
            String(Files.readAllBytes(twice), Charsets.ISO_8859_1)
                .replace(placeholder, GradleLibraryStamps.ENTRY)
                .toByteArray(Charsets.ISO_8859_1),
        )
        assertEquals(
            WorkspaceIndexImport.Defective(IndexArtifactDefect.ENTRY_REJECTED),
            importWorkspaceIndex(store, runtime, store.sharedGradleHome, twice),
        )
        val invalid =
            listOf(
                GradleLibraryStamps(listOf(valid.copy(path = "caches/../../escape.jar"))),
                GradleLibraryStamps(listOf(valid.copy(path = "/caches/a.jar"))),
                GradleLibraryStamps(listOf(valid.copy(bytes = -1))),
                GradleLibraryStamps(listOf(valid.copy(sha256 = ABC.uppercase()))),
                GradleLibraryStamps(listOf(valid, valid)),
                GradleLibraryStamps(listOf(valid), schemaVersion = GradleLibraryStamps.SCHEMA_VERSION + 1),
            )
        for (table in invalid.map { containerJson.encodeToString(it) } + "not a table") {
            assertEquals(
                WorkspaceIndexImport.Defective(IndexArtifactDefect.LIBRARY_STAMPS_INVALID),
                importWorkspaceIndex(store, runtime, store.sharedGradleHome, stamped(table)),
                table,
            )
        }
        assertEquals(emptyList<String>(), snapshots(store))
    }

    @Test
    fun `restore keeps the producer's records unless the storage tool reports a restoration`(@TempDir temporary: Path) {
        val store = artifactStore(temporary)
        val runtime = containerRuntimeFixture(store, jbr = mapOf("bin/java" to "#!/bin/sh\nexit 3\n"))
        val java = runtime.root.resolve(runtime.manifest.platform.javaHome).resolve("bin/java")
        check(Files.isRegularFile(java)) { java.toString() }
        Files.setPosixFilePermissions(java, PosixFilePermissions.fromString("rwx------"))
        val system = Files.createDirectories(temporary.resolve("system"))
        val records =
            Files.writeString(Files.createDirectories(system.resolve("caches")).resolve("records.dat"), "producer")
        val names = Files.writeString(system.resolve("caches/names.dat"), "names")
        val gradleHome = temporary.resolve("gradle")
        val table =
            ArtifactLibraryStamps.Present(GradleLibraryStamps(listOf(GradleLibraryFile("caches/a.jar", 3, ABC))))
        fun restore(stamps: ArtifactLibraryStamps = table) = restoreLibraryStamps(runtime, system, gradleHome, stamps)

        assertEquals(LibraryStampRestore.Absent, restore(ArtifactLibraryStamps.Absent))
        assertEquals(LibraryStampRestore.GradleHomeAbsent, restore())
        Files.createDirectories(gradleHome)
        assertEquals(LibraryStampRestore.Unavailable, restore())
        Files.writeString(java, "#!/bin/sh\nprintf '%s' 'not a report'\n")
        assertEquals(LibraryStampRestore.Unavailable, restore())
        assertEquals("producer", Files.readString(records))

        // The plugin's libraries hold the contract types, so they must reach the tool before the IDE's.
        val classpath = "${runtime.plugins}/kast-ide-hosted/lib/*:${runtime.home}/lib/*"
        val report = GradleLibraryStampRestoration(restored = 1, current = 0, changed = 0, absent = 0)
        Files.writeString(
            java,
            """
            #!/bin/sh
            [ "${'$'}1" = -cp ] && [ "${'$'}2" = "$classpath" ] || exit 9
            [ "${'$'}3" = io.github.amichne.kast.runtime.hosted.lifecycle.WorkspaceLibraryStamps ] || exit 9
            [ "${'$'}#" = 6 ] && [ "${'$'}4" = restore ] && [ "${'$'}6" = "$gradleHome" ] || exit 9
            [ -f "${'$'}5/${GradleLibraryStamps.ENTRY}" ] || exit 9
            printf '%s' recipient > "${'$'}5/records.dat"
            printf '%s' '${containerJson.encodeToString(report)}'
            """
                .trimIndent() + "\n",
        )
        assertEquals(LibraryStampRestore.Restored(report), restore())
        assertEquals("recipient", Files.readString(records))
        assertEquals("names", Files.readString(names))
        Files.list(system).use { entries ->
            assertEquals(listOf("caches"), entries.map { it.fileName.toString() }.toList())
        }
    }
}

private const val ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
