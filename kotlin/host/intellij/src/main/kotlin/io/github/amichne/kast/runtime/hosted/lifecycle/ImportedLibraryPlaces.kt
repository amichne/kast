package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.LibraryPathType
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Files
import java.nio.file.Path

/** Where an import puts the binary files of the libraries that its model names. */
internal class ImportedLibraryPlaces(private val cache: Path, private val checkout: Path) {
    /**
     * Gradle resolves each JAR and klib into [cache]. The Kotlin plugin also extracts the common source sets of a
     * multiplatform library into klibs below [checkout], so a model that came from another checkout names files that
     * only an import writes. A JAR below [checkout] is a project output, which an import does not write.
     */
    fun libraries(structure: DataNode<ProjectData>): Sequence<Path> =
        ExternalSystemApiUtil.findAllRecursively(structure, ProjectKeys.LIBRARY_DEPENDENCY)
            .asSequence()
            .flatMap { it.data.target.getPaths(LibraryPathType.BINARY) }
            .distinct()
            .filter { it.endsWith(JAR, ignoreCase = true) || it.endsWith(KLIB, ignoreCase = true) }
            .map { cache.fileSystem.getPath(it).normalize() }
            .filter { it.startsWith(cache) || (it.startsWith(checkout) && it.toString().endsWith(KLIB, true)) }

    companion object {
        private const val JAR = ".jar"
        private const val KLIB = ".klib"

        fun of(root: CanonicalWorkspaceRoot, gradleHome: Path) =
            ImportedLibraryPlaces(
                cache = gradleHome.resolve("caches"),
                checkout = gradleHome.fileSystem.getPath(root.value),
            )
    }
}

/** An import can recreate each of these files. The settings tracker does not watch them. */
internal fun importedLibraryReuse(
    structure: DataNode<ProjectData>,
    places: ImportedLibraryPlaces,
): ManagedImportReuse =
    if (places.libraries(structure).all { Files.isRegularFile(it) && Files.isReadable(it) }) ManagedImportReuse.CURRENT
    else ManagedImportReuse.CACHED_LIBRARY_UNAVAILABLE
