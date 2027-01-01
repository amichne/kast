package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.LibraryPathType
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.runtime.hosted.workspace.ImportedCheckout
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Files
import java.nio.file.Path

/** The library files that one model names: those that its import creates, and all [external] to the checkout. */
internal class ModelLibraries(val imported: Set<Path>, val external: Set<Path>)

/** Where an import puts the binary files of the libraries that its model names. */
internal class ImportedLibraryPlaces(
    private val cache: Path,
    private val checkout: Path,
    /** The top of the Git checkout, which can hold other builds beside [checkout]. */
    private val top: Path,
) {
    /**
     * Gradle resolves each JAR and klib into [cache]. The Kotlin plugin also extracts the common source sets of a
     * multiplatform library into klibs below [checkout], so a model that came from another checkout names files that
     * only an import writes. A JAR below [checkout] is a project output, which an import does not write.
     */
    fun libraries(structure: DataNode<ProjectData>): Sequence<Path> =
        binaries(structure)
            .filter { it.toString().endsWith(JAR, true) || it.toString().endsWith(KLIB, true) }
            .filter { it.startsWith(cache) || (it.startsWith(checkout) && it.toString().endsWith(KLIB, true)) }

    /**
     * An import on this machine also puts files outside [cache], such as the libraries of Kotlin/Native in the home
     * directory. A model of another machine can name them although this machine never had them. A file below [top] is
     * an output of a build, which no import creates, or [ImportedCheckout] compares it.
     */
    fun model(structure: DataNode<ProjectData>) =
        ModelLibraries(
            imported = libraries(structure).toSet(),
            external = binaries(structure).filterNot { it.startsWith(top) }.toSet(),
        )

    private fun binaries(structure: DataNode<ProjectData>): Sequence<Path> =
        ExternalSystemApiUtil.findAllRecursively(structure, ProjectKeys.LIBRARY_DEPENDENCY)
            .asSequence()
            .flatMap { it.data.target.getPaths(LibraryPathType.BINARY) }
            .distinct()
            .map { cache.fileSystem.getPath(it).normalize() }

    companion object {
        private const val JAR = ".jar"
        private const val KLIB = ".klib"

        fun of(root: CanonicalWorkspaceRoot, gradleHome: Path): ImportedLibraryPlaces {
            val checkout = gradleHome.fileSystem.getPath(root.value)
            return ImportedLibraryPlaces(
                cache = gradleHome.resolve("caches"),
                checkout = checkout,
                top = ImportedCheckout(checkout).top,
            )
        }
    }
}

/** An import can recreate each of these files. The settings tracker does not watch them. */
internal fun importedLibraryReuse(
    structure: DataNode<ProjectData>,
    places: ImportedLibraryPlaces,
): ManagedImportReuse =
    if (places.libraries(structure).all { Files.isRegularFile(it) && Files.isReadable(it) }) ManagedImportReuse.CURRENT
    else ManagedImportReuse.CACHED_LIBRARY_UNAVAILABLE
