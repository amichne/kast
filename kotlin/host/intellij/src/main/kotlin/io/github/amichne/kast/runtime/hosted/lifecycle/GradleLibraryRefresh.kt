package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.Files
import java.nio.file.Path

internal enum class GradleLibraryRefresh {
    UNCHANGED,
    REFRESHED,
}

internal fun refreshRecreatedLibraries(libraries: Sequence<Path>): GradleLibraryRefresh {
    val local = LocalFileSystem.getInstance()
    val recreated = libraries.filter { local.findFileByNioFile(it) == null && Files.isRegularFile(it) }.toList()
    if (recreated.isEmpty()) return GradleLibraryRefresh.UNCHANGED
    local.refreshNioFiles(recreated)
    Logger.getInstance(IdeLifecycleNative::class.java).info("kast_gradle_library_refresh files=${recreated.size}")
    return GradleLibraryRefresh.REFRESHED
}
