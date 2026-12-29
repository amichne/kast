package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFile.PROP_SYMLINK_TARGET
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.FileAttribute
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import java.util.concurrent.atomic.AtomicLong

/**
 * The archives whose file changed after the IDE recorded their entries, until a read lists those entries again.
 *
 * The record is an attribute of the archive in the file storage of the IDE. That storage also holds the entries and the
 * time of the archive, so a Host that stops between the change and the listing does not lose the change.
 */
internal object ChangedArchives {
    /** Identifies the change, so that a change during a listing stays on record. */
    private val change = FileAttribute("kast.changed.archive", 1, true)

    private val count = AtomicLong()

    /** Grows with each change on record and with each removed file. An equal count means that nothing changed. */
    fun changes(): Long = count.get()

    /** The IDE can keep the entries of an archive that is gone. */
    fun removed() {
        count.incrementAndGet()
    }

    /**
     * Records the change of [archive] if the storage has a list of its entries. A new archive has none. The list is
     * empty if the IDE could not read the archive, for example behind a symbolic link whose target was missing.
     */
    @Synchronized
    fun record(archive: VirtualFile) {
        val entries = JarFileSystem.getInstance().getRootByLocal(archive)
        if (entries != null && hasListOf(entries)) {
            write(archive, archive.modificationStamp)
            count.incrementAndGet()
        }
    }

    /** The storage calls an empty list loaded, but not accessed. */
    private fun hasListOf(entries: VirtualFile): Boolean =
        ManagingFS.getInstance().let { it.areChildrenLoaded(entries) || it.wereChildrenAccessed(entries) }

    /** Runs [list] if [archive] changed. The change stays on record until [list] returns. */
    fun listAgain(archive: VirtualFile, list: () -> Unit) {
        val listed = read(archive)
        if (listed == LISTED) return
        list()
        settle(archive, listed)
    }

    @Synchronized
    private fun settle(archive: VirtualFile, listed: Long) {
        if (archive.isValid && read(archive) == listed) write(archive, LISTED)
    }

    private fun read(archive: VirtualFile): Long = change.readFileAttribute(archive)?.use { it.readLong() } ?: LISTED

    private fun write(archive: VirtualFile, value: Long) =
        change.writeFileAttribute(archive).use { it.writeLong(value) }

    private const val LISTED = Long.MIN_VALUE
}

/** Declared in `plugin.xml`, so that it also sees a change that the IDE finds before the first read. */
internal class ChangedArchiveListener : BulkFileListener {
    override fun after(events: List<VFileEvent>) {
        for (event in events) {
            when (event) {
                is VFileContentChangeEvent -> recordArchive(event.file)
                is VFileCreateEvent -> event.file?.let(::recordArchive)
                is VFileDeleteEvent -> ChangedArchives.removed()
                is VFilePropertyChangeEvent -> if (event.propertyName == PROP_SYMLINK_TARGET) recordArchive(event.file)
                else -> Unit
            }
        }
    }

    private fun recordArchive(file: VirtualFile) {
        if (file.isInLocalFileSystem && !file.isDirectory) ChangedArchives.record(file)
    }
}
