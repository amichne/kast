package io.github.amichne.kast.distribution.cli

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * The file system records and the indexes over them, which are valid only together. Every other system directory holds
 * one project's model or one runtime's paths.
 */
internal val WORKSPACE_SEED_STORAGE = listOf("caches", "index")

/**
 * The project store and project caches, the imported Gradle model among them. They name the workspace root and the
 * container's Gradle and JDK homes, so only a rebuilt generation of the same workspace may start from them. A Host that
 * never saved its project has none.
 */
internal val WORKSPACE_PROJECT_STORAGE = listOf("projects", "kast-projects")

/** Which of a donor's system directories one clone takes. */
internal enum class WorkspaceSeedScope {
    /** Index storage, which any workspace on the same IDE distribution may start from. */
    INDEX,

    /** Index storage and project storage, for a rebuilt generation of the donor's own workspace. */
    WORKSPACE,
}

internal fun WorkspaceSeedScope.storage(source: Path): List<Path> =
    when (this) {
        WorkspaceSeedScope.INDEX -> WORKSPACE_SEED_STORAGE.map(source::resolve)
        WorkspaceSeedScope.WORKSPACE ->
            WORKSPACE_SEED_STORAGE.map(source::resolve) +
                WORKSPACE_PROJECT_STORAGE.map(source::resolve).filter { Files.isDirectory(it, NOFOLLOW_LINKS) }
    }
