package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.externalSystem.util.calculateCrc
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem

/** What the IDE knows about the content of one Gradle model input. */
internal sealed interface InputContent {
    data object Absent : InputContent

    /** The checksum that the platform saves with an import. It leaves out comments where Gradle does. */
    data class Known(val checksum: Long) : InputContent

    /** The platform gives an unreadable and an empty file the same checksum, so this content equals no other. */
    data object Unknown : InputContent

    companion object {
        fun of(project: Project, path: String): InputContent =
            ReadAction.compute<InputContent, RuntimeException> {
                when (val file = LocalFileSystem.getInstance().findFileByPath(path)) {
                    null -> Absent
                    else -> of(file.calculateCrc(project, IntellijWorkspaceRefreshPort.GRADLE))
                }
            }

        private fun of(checksum: Long): InputContent = if (checksum == 0L) Unknown else Known(checksum)
    }
}

/**
 * Decides whether an event for one of the [files] changes the model. A build can write such a file itself while Gradle
 * configures it, mostly with the same text. The content counts and not the event: an import that began with the same
 * content already has it.
 */
internal class ImportedInputContents(private val files: () -> Set<String>, private val read: (String) -> InputContent) {
    private var imported = emptyMap<String, InputContent>()

    fun importBegins() {
        // Reading needs the read lock, which an event on another thread can hold while it waits for this monitor.
        val contents = files().associateWith(read)
        synchronized(this) { imported = contents }
    }

    /** The model is no longer the one of the import that began last, so each event is a change. */
    @Synchronized
    fun forget() {
        imported = emptyMap()
    }

    fun changed(path: String): Boolean = changed(path, read(path))

    /** Whether a new file or directory brought the file at [path]. A new directory can also be without it. */
    fun appeared(path: String): Boolean {
        val content = read(path)
        return content != InputContent.Absent && changed(path, content)
    }

    private fun changed(path: String, content: InputContent): Boolean =
        content == InputContent.Unknown || content != synchronized(this) { imported[path] }
}
