package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.openapi.vfs.newvfs.VfsImplUtil
import com.intellij.platform.eel.provider.LocalEelDescriptor
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.extension
import org.jetbrains.plugins.gradle.properties.GradlePropertiesFile
import org.jetbrains.plugins.gradle.settings.GradleSettings

/**
 * The files in the Gradle home that every build reads, as the IDE knows them after their refresh. The IDE reports that
 * refresh as a change even when the content is the same, so the refresh comes before the comparison that decides
 * whether a change is pending.
 */
internal class GradleHomeFiles private constructor(val home: Path, val files: List<GradleHomeFile>) {
    companion object {
        fun refreshed(home: Path): GradleHomeFiles =
            GradleHomeFiles(
                home,
                listOf(GRADLE_PROPERTIES, "init.gradle", INIT_SCRIPT_KTS).map { refreshedFile(home.resolve(it)) },
            )
    }
}

internal sealed interface GradleHomeFile {
    val path: Path

    data class Absent(override val path: Path) : GradleHomeFile

    data class Known(override val path: Path, val file: VirtualFile) : GradleHomeFile

    data class Unavailable(override val path: Path) : GradleHomeFile
}

internal const val INIT_SCRIPT_KTS = "init.gradle.kts"
private const val GRADLE_PROPERTIES = "gradle.properties"

/** The home that the import by Kast uses. It can differ from the home of the user's own builds. */
internal fun gradleHome(project: Project): Path =
    GradlePropertiesFile.getPropertyPathInGradleUserHome(
            GradleSettings.getInstance(project).serviceDirectoryPath,
            LocalEelDescriptor,
        )
        .parent

private fun refreshedFile(path: Path): GradleHomeFile {
    val unavailable = GradleHomeFile.Unavailable(path)
    if (Files.notExists(path, NOFOLLOW_LINKS)) return GradleHomeFile.Absent(path)
    return try {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || !Files.isReadable(path) || path.toRealPath() != path)
            return unavailable
        if (Files.size(path) > FileSizeLimit.getContentLoadLimit(path.extension)) return unavailable
        val file = LocalFileSystem.getInstance().findFileByNioFile(path)
        if (file == null || !file.isValid || file.isDirectory) return unavailable
        // A timestamp-based refresh misses same-size edits with a restored timestamp. The native checksum and a later
        // import must see the same file.
        VfsImplUtil.forceSyncRefresh(file)
        GradleHomeFile.Known(path, file)
    } catch (_: IOException) {
        unavailable
    }
}
