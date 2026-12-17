package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSRecordsStorage
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSRecordsStorage.NULL_ID
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSRecordsStorageFactory
import com.intellij.platform.util.io.storages.enumerator.DurableStringEnumerator
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Operate only on private copies using the stopped Host's own storage implementation. As in IntelliJ's
 * ContentStoragesRecoverer, unlink the content blobs (which can include Gradle user properties) while retaining file
 * ids, names and attributes. A fresh checkout can have different bytes under identical timestamps and lengths. Make the
 * VFS refresh those files, leaving library and JDK stamps alone.
 */
internal object WorkspaceIndexRecords {
    @JvmStatic
    fun main(args: Array<String>) {
        val copy = ManagedHeadlessHost.canonical(args[0])
        val workspace = ManagedHeadlessHost.canonical(args[1])
        require(copy.fileName.toString().startsWith("index-records-"))
        val files = copy.resolve("records.dat")
        val names = copy.resolve("names.dat")
        require(Files.isRegularFile(files, NOFOLLOW_LINKS) && Files.isRegularFile(names, NOFOLLOW_LINKS))
        val path =
            DurableStringEnumerator.open(names).use { table ->
                (listOf(workspace.root.toString()) + workspace.map(Path::toString)).map(table::tryEnumerate).reversed()
            }
        PersistentFSRecordsStorageFactory.storageImplementation().open(files).use { records ->
            check(records.wasClosedProperly())
            val ids = 1..records.maxAllocatedID()
            val checkout = ids.first { records.matches(it, path) }
            for (id in ids) {
                if (records.getContentRecordId(id) != 0) records.setContentRecordId(id, 0)
                if (records.getLength(id) >= 0 && records.below(id, checkout)) records.setTimestamp(id, -1L)
            }
        }
    }

    private fun PersistentFSRecordsStorage.matches(id: Int, path: List<Int>): Boolean {
        var current = id
        for (name in path) {
            if (current == NULL_ID || getNameId(current) != name) return false
            current = getParent(current)
        }
        return current == NULL_ID
    }

    private fun PersistentFSRecordsStorage.below(id: Int, root: Int): Boolean {
        var parent = getParent(id)
        while (parent != NULL_ID) {
            if (parent == root) return true
            parent = getParent(parent)
        }
        return false
    }
}
