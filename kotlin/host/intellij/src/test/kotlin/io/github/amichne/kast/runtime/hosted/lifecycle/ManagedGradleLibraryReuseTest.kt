package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.LibraryData
import com.intellij.openapi.externalSystem.model.project.LibraryDependencyData
import com.intellij.openapi.externalSystem.model.project.LibraryLevel
import com.intellij.openapi.externalSystem.model.project.LibraryPathType
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.runtime.hosted.workspace.IntellijWorkspaceRefreshPort
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ManagedGradleLibraryReuseTest {
    @TempDir lateinit var directory: Path

    private val gradle = IntellijWorkspaceRefreshPort.GRADLE
    private val target = IdeProjectTarget("host", "project", "/workspace")
    private val project =
        DataNode(ProjectKeys.PROJECT, ProjectData(gradle, "fixture", "/workspace", "/workspace"), null)
    private val module =
        project.createChild(
            ProjectKeys.MODULE,
            ModuleData(":", gradle, "JAVA_MODULE", "fixture", "/workspace", "/workspace"),
        )

    private val cache: Path
        get() = directory.resolve("caches")

    private val checkout: Path
        get() = directory.resolve("checkout")

    @Test
    fun `library paths are checked on the file system of the Gradle cache`() {
        FileSystems.newFileSystem(directory.resolve("files.zip"), mapOf("create" to "true")).use { fileSystem ->
            val cacheRoot = Files.createDirectory(fileSystem.getPath("/caches"))
            val jar = cacheRoot.resolve("lib.jar")
            val _ = dependency(jar)

            assertEquals(
                ManagedImportReuse.CACHED_LIBRARY_UNAVAILABLE,
                libraryReuse(project, cacheRoot, cacheRoot.resolveSibling("checkout")),
            )
            Files.createFile(jar)
            assertEquals(
                ManagedImportReuse.CURRENT,
                libraryReuse(project, cacheRoot, cacheRoot.resolveSibling("checkout")),
            )
        }
    }

    @Test
    fun `the same library in a new transform directory cannot satisfy the saved path`() {
        val first = cache.resolve("9.9/transforms/first/transformed/lib.jar")
        val second = cache.resolve("9.9/transforms/second/transformed/lib.jar")
        Files.createDirectories(first.parent)
        Files.createDirectories(second.parent)
        Files.createFile(first)
        val _ = dependency(first)
        assertEquals(ManagedImportReuse.CURRENT, libraryReuse(project, cache, checkout))

        Files.move(first, second)
        assertEquals(ManagedImportReuse.CACHED_LIBRARY_UNAVAILABLE, libraryReuse(project, cache, checkout))
    }

    @Test
    fun `an evicted module dependency requires an import even when its sources remain`() {
        val jar = cache.resolve("modules-2/files-2.1/example/lib/1/hash/lib.jar")
        Files.createDirectories(jar.parent)
        val source = Files.createFile(jar.resolveSibling("lib-sources.jar"))
        dependency(jar, LibraryLevel.MODULE).addPath(LibraryPathType.SOURCE, source.toString())

        assertEquals(ManagedImportReuse.CACHED_LIBRARY_UNAVAILABLE, libraryReuse(project, cache, checkout))
    }

    @Test
    fun `a multiplatform library that the import wrote into another checkout requires an import`() {
        val metadata = checkout.resolve(".kotlin/metadata/kotlinTransformedMetadataLibraries")
        val klib = metadata.resolve("org.jetbrains.kotlin-kotlin-stdlib-2.4.10-commonMain-pEpArg.klib")
        val _ = dependency(klib)
        assertEquals(ManagedImportReuse.CACHED_LIBRARY_UNAVAILABLE, libraryReuse(project, cache, checkout))

        Files.createDirectories(metadata)
        Files.createFile(klib)
        assertEquals(ManagedImportReuse.CURRENT, libraryReuse(project, cache, checkout))
    }

    @Test
    fun `an evicted klib of the Gradle cache requires an import`() {
        val _ = dependency(cache.resolve("modules-2/files-2.1/example/lib-js/1/hash/lib-js.klib"))
        assertEquals(ManagedImportReuse.CACHED_LIBRARY_UNAVAILABLE, libraryReuse(project, cache, checkout))
    }

    @Test
    fun `optional attachments and unbuilt project outputs do not force a Gradle import`() {
        val jar = cache.resolve("modules-2/files-2.1/example/lib/1/hash/lib.jar")
        Files.createDirectories(jar.parent)
        dependency(Files.createFile(jar)).apply {
            addPath(LibraryPathType.SOURCE, jar.resolveSibling("lib-sources.jar").toString())
            addPath(LibraryPathType.DOC, jar.resolveSibling("lib-javadoc.jar").toString())
        }
        val _ = dependency(checkout.resolve("build/libs/output.jar"))
        val _ = dependency(directory.resolve("caches-other/output.jar"))

        assertEquals(ManagedImportReuse.CURRENT, libraryReuse(project, cache, checkout))
    }

    @Test
    fun `a scan for recreated libraries must settle before the project opens`() = runTest {
        for (result in
            listOf(
                IdeLifecycleResult.Synced(target),
                IdeLifecycleResult.Blocked(IdeLifecycleFailure.MODEL_RELOAD_REQUIRED),
            )) {
            val events = mutableListOf<String>()
            val opened =
                openedAfterImport(
                    result,
                    {
                        events.add("refresh")
                        GradleLibraryRefresh.REFRESHED
                    },
                ) {
                    events.add("ready")
                    IdeLifecycleResult.Opened(target)
                }
            assertEquals(IdeLifecycleResult.Opened(target), opened)
            assertEquals(listOf("refresh", "ready"), events)
        }
    }

    @Test
    fun `a failed import never refreshes libraries or grants readiness`() = runTest {
        val failure = IdeLifecycleResult.Blocked(IdeLifecycleFailure.IMPORT_FAILED)
        assertEquals(
            failure,
            openedAfterImport(failure, { error("No model to refresh") }) { error("No model to admit") },
        )
    }

    private fun libraryReuse(structure: DataNode<ProjectData>, cache: Path, checkout: Path) =
        importedLibraryReuse(structure, ImportedLibraryPlaces(cache = cache, checkout = checkout))

    private fun dependency(jar: Path, level: LibraryLevel = LibraryLevel.PROJECT): LibraryData {
        val library = LibraryData(gradle, jar.fileName.toString())
        library.addPath(LibraryPathType.BINARY, jar.toString())
        if (level == LibraryLevel.PROJECT) project.createChild(ProjectKeys.LIBRARY, library)
        module.createChild(ProjectKeys.LIBRARY_DEPENDENCY, LibraryDependencyData(module.data, library, level))
        return library
    }
}
