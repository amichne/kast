package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSRecordsStorageFactory
import com.intellij.platform.util.io.storages.enumerator.DurableStringEnumerator
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceIndexRecordsTest {
    @Test
    fun `detach cached contents and invalidate checkout stamps even for files with no content blob`(
        @TempDir directory: Path
    ) {
        val donor = directory.toRealPath()
        val workspace = Files.createDirectory(donor.resolve("project"))
        val records = donor.resolve("records.dat")
        val names = donor.resolve("names.dat")
        val factory = PersistentFSRecordsStorageFactory.storageImplementation()
        val (source, library) =
            DurableStringEnumerator.open(names).use { table ->
                factory.open(records).use { storage ->
                    fun allocate(parent: Int, name: String): Int {
                        val id = storage.allocateRecord()
                        storage.updateNameId(id, table.enumerate(name))
                        storage.setParent(id, parent)
                        storage.setTimestamp(id, STAMP)
                        return id
                    }
                    val root = allocate(0, "/")
                    val parent = donor.fold(root) { id, part -> allocate(id, part.toString()) }
                    val project = allocate(parent, "project")
                    val source = allocate(allocate(project, "src"), "New.kt")
                    val other = allocate(allocate(parent, "other"), "project")
                    val library = allocate(other, "Library.kt")
                    storage.setAttributeRecordId(source, 35)
                    storage.setContentRecordId(library, 12)
                    source to library
                }
            }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceIndexRecords.main(arrayOf(donor.toString(), workspace.toString()))
        }
        val copy = Files.createDirectory(donor.resolve("index-records-test"))
        val copiedRecords = Files.copy(records, copy.resolve("records.dat"))
        Files.copy(names, copy.resolve("names.dat"))
        WorkspaceIndexRecords.main(arrayOf(copy.toString(), workspace.toString()))
        factory.open(copiedRecords).use {
            assertEquals(0, it.getContentRecordId(library))
            assertEquals(STAMP, it.getTimestamp(library))
            assertEquals(35, it.getAttributeRecordId(source))
            assertEquals(-1L, it.getTimestamp(source))
        }
        factory.open(records).use {
            assertEquals(12, it.getContentRecordId(library))
            assertEquals(STAMP, it.getTimestamp(source))
        }
    }

    private companion object {
        const val STAMP = 10000L
    }
}
