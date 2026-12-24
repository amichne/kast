package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSRecordsStorageFactory
import com.intellij.platform.util.io.storages.enumerator.DurableStringEnumerator
import io.github.amichne.kast.distribution.contract.GradleLibraryFile
import io.github.amichne.kast.distribution.contract.GradleLibraryStampRecording
import io.github.amichne.kast.distribution.contract.GradleLibraryStampRestoration
import io.github.amichne.kast.distribution.contract.GradleLibraryStamps
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceLibraryStampsTest {
    @Test
    fun `export records only archives beneath the Gradle home that still match their VFS record`(
        @TempDir directory: Path
    ) {
        val fixture = Fixture(directory.toRealPath())
        val current = fixture.file("caches/modules-2/lib.jar", "abc", STAMP)
        val stale = fixture.file("caches/transforms/stale.jar", "abc", STAMP)
        val _ = fixture.file("caches/modules-2/lib.pom", "abc", STAMP)
        val outside = fixture.file("../elsewhere/other.jar", "abc", STAMP)
        val ids = fixture.records(listOf(current, stale, outside, fixture.home.resolve("caches/modules-2/lib.pom")))
        Files.setLastModifiedTime(stale, FileTime.fromMillis(STAMP + 60_000))
        val copy = fixture.copy()
        val table = copy.resolve(GradleLibraryStamps.ENTRY)

        val report = run("record", copy, fixture.home)

        assertEquals(
            GradleLibraryStampRecording(recorded = 1, stale = 1),
            json.decodeFromString<GradleLibraryStampRecording>(report),
        )
        assertEquals(
            GradleLibraryStamps(listOf(GradleLibraryFile("caches/modules-2/lib.jar", 3, ABC_SHA256))),
            json.decodeFromString<GradleLibraryStamps>(Files.readString(table)),
        )
        assertEquals(STAMP, fixture.timestamp(copy, ids.getValue(current)))
    }

    @Test
    fun `import gives the recipient's time only to an archive with the producer's bytes`(@TempDir directory: Path) {
        val fixture = Fixture(directory.toRealPath())
        val moved = fixture.file("caches/moved.jar", "abc", STAMP)
        val same = fixture.file("caches/same.jar", "abc", STAMP)
        val edited = fixture.file("caches/edited.jar", "abc", STAMP)
        val missing = fixture.file("caches/missing.jar", "abc", STAMP)
        val unlisted = fixture.file("caches/unlisted.jar", "abc", STAMP)
        val ids = fixture.records(listOf(moved, same, edited, missing, unlisted))
        // The recipient's Gradle extracted the same and different bytes at other times.
        val later = STAMP + 60_000
        for (file in listOf(moved, edited, unlisted)) Files.setLastModifiedTime(file, FileTime.fromMillis(later))
        Files.writeString(edited, "abd")
        Files.setLastModifiedTime(edited, FileTime.fromMillis(later))
        Files.delete(missing)
        val copy = fixture.copy()
        val table = copy.resolve(GradleLibraryStamps.ENTRY)
        val listed = listOf(moved, same, edited, missing).map { fixture.home.relativize(it).toString() }
        Files.writeString(
            table,
            json.encodeToString(GradleLibraryStamps(listed.map { GradleLibraryFile(it, 3, ABC_SHA256) })),
        )

        val report = run("restore", copy, fixture.home)

        assertEquals(
            GradleLibraryStampRestoration(restored = 1, current = 1, changed = 1, absent = 1),
            json.decodeFromString<GradleLibraryStampRestoration>(report),
        )
        assertEquals(later, fixture.timestamp(copy, ids.getValue(moved)))
        assertEquals(STAMP, fixture.timestamp(copy, ids.getValue(same)))
        assertEquals(STAMP, fixture.timestamp(copy, ids.getValue(edited)))
        assertEquals(STAMP, fixture.timestamp(copy, ids.getValue(missing)))
        assertEquals(STAMP, fixture.timestamp(copy, ids.getValue(unlisted)))
        assertEquals(STAMP, fixture.timestamp(fixture.root, ids.getValue(moved)))
    }

    @Test
    fun `import refuses a table that names a path outside the Gradle home`(@TempDir directory: Path) {
        val fixture = Fixture(directory.toRealPath())
        val outside = fixture.file("../escape.jar", "abc", STAMP)
        val ids = fixture.records(listOf(outside))
        Files.setLastModifiedTime(outside, FileTime.fromMillis(STAMP + 60_000))
        val copy = fixture.copy()
        val table = copy.resolve(GradleLibraryStamps.ENTRY)
        Files.writeString(
            table,
            json.encodeToString(GradleLibraryStamps(listOf(GradleLibraryFile("../escape.jar", 3, ABC_SHA256)))),
        )

        assertThrows(IllegalArgumentException::class.java) {
            val _ = run("restore", copy, fixture.home)
        }
        assertEquals(STAMP, fixture.timestamp(copy, ids.getValue(outside)))
    }

    /** A VFS file table whose records describe real files beneath a Gradle home. */
    private class Fixture(val root: Path) {
        val home: Path = Files.createDirectories(root.resolve("store/gradle"))
        private val records = root.resolve("records.dat")
        private val names = root.resolve("names.dat")

        fun file(relative: String, content: String, modified: Long): Path {
            val file = home.resolve(relative).normalize()
            Files.createDirectories(file.parent)
            Files.writeString(file, content)
            Files.setLastModifiedTime(file, FileTime.fromMillis(modified))
            return file
        }

        /** Records each file as IntelliJ saw it at its current length and time. */
        fun records(files: List<Path>): Map<Path, Int> =
            DurableStringEnumerator.open(names).use { table ->
                factory.open(records).use { storage ->
                    val directories = mutableMapOf<Path, Int>()
                    fun directory(path: Path): Int =
                        directories.getOrPut(path) {
                            val parent = path.parent?.let(::directory) ?: 0
                            val id = storage.allocateRecord()
                            storage.updateNameId(id, table.enumerate(path.fileName?.toString() ?: path.toString()))
                            storage.setParent(id, parent)
                            id
                        }
                    files.associateWith { file ->
                        val id = storage.allocateRecord()
                        storage.updateNameId(id, table.enumerate(file.fileName.toString()))
                        storage.setParent(id, directory(file.parent))
                        storage.setLength(id, Files.size(file))
                        storage.setTimestamp(id, Files.getLastModifiedTime(file).toMillis())
                        id
                    }
                }
            }

        fun copy(): Path {
            val copy = Files.createDirectory(root.resolve("index-records-test"))
            Files.copy(records, copy.resolve("records.dat"))
            Files.copy(names, copy.resolve("names.dat"))
            return copy
        }

        fun timestamp(directory: Path, id: Int): Long =
            factory.open(directory.resolve("records.dat")).use { it.getTimestamp(id) }
    }

    private fun run(mode: String, copy: Path, home: Path): String {
        val captured = ByteArrayOutputStream()
        val previous = System.out
        System.setOut(PrintStream(captured, true))
        try {
            WorkspaceLibraryStamps.main(arrayOf(mode, copy.toString(), home.toString()))
        } finally {
            System.setOut(previous)
        }
        return captured.toString().trim()
    }

    private companion object {
        const val STAMP = 1_700_000_000_000L
        /** SHA-256 of the three bytes `abc`, from FIPS 180-2 appendix B.1. */
        const val ABC_SHA256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        val factory = PersistentFSRecordsStorageFactory.storageImplementation()
        val json = Json { encodeDefaults = true }
    }
}
