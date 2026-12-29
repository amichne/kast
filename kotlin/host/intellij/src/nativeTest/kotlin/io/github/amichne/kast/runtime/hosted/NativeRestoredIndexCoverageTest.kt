package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.impl.cache.CacheManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.UsageSearchContext
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import io.github.amichne.kast.runtime.hosted.workspace.LibraryFiles
import io.github.amichne.kast.runtime.hosted.workspace.RefreshSessionRoots
import io.github.amichne.kast.runtime.hosted.workspace.RestoredIndexCoverage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

private const val WORD = "createdWhileNoHostRan"

/**
 * A Host restores its file records and skips the IDE's startup scan. A registered source root that was created while no
 * Host ran then enters the records through a plain listing, which delivers no event, so nothing indexes its files. One
 * process cannot restart, and a root that was registered while absent stays outside its index, so these cases prove the
 * unsearched state and the one rescan. The installed lifecycle probe proves the repaired answer across a real restart.
 */
class NativeRestoredIndexCoverageTest : NativeSmartModeFixtureTest() {
    fun testNewJavaRootRequestsOneRescan() = assertOneRescan("java", "N.java", "class N { int $WORD; }")

    fun testNewKotlinRootRequestsOneRescan() = assertOneRescan("kotlin", "N.kt", "val $WORD = 1")

    fun testNewStorageKeepsTheScanOfTheIde() {
        val root = silentlyCreatedRoot("java", "N.java", "class N { int $WORD; }")
        val rescans = rescans()
        load(RestoredIndexCoverage(project) { false }, root)
        assertEquals(0, rescans.get())
    }

    fun testRecordedDirectoriesRequestNoRescan() {
        val root = silentlyCreatedRoot("java", "N.java", "class N { int $WORD; }")
        runInEdtAndWait { root.children }
        val rescans = rescans()
        load(RestoredIndexCoverage(project) { true }, root)
        assertEquals(0, rescans.get())
    }

    fun testNewLibraryArchiveRequestsOneRescan() {
        val archive = Files.createTempDirectory("new-library").toRealPath().resolve("new.jar")
        JarOutputStream(Files.newOutputStream(archive)).use { it.putNextEntry(JarEntry("acme/New.class")) }
        val root = checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByUrl("jar://$archive!/"))
        val libraries =
            LibraryFiles(
                outsideArchives = emptyList(),
                outsideDirectories = emptyList(),
                classArchiveRoots = listOf(root),
                sourceArchiveRoots = emptyList(),
                absent = emptyList(),
            )
        val rescans = rescans()
        runInEdtAndWait { RestoredIndexCoverage(project) { true }.load(emptyList(), libraries) }
        assertEquals(1, rescans.get())

        // Control: the IDE lists an archive when it indexes it, so an archive with listed entries asks for nothing.
        assertEquals(listOf("acme"), root.children.map { it.name })
        runInEdtAndWait { RestoredIndexCoverage(project) { true }.load(emptyList(), libraries) }
        assertEquals(1, rescans.get())
    }

    private fun assertOneRescan(language: String, name: String, text: String) {
        val root = silentlyCreatedRoot(language, name, text)
        val rescans = rescans()
        val coverage = RestoredIndexCoverage(project) { true }
        load(coverage, root)
        assertEquals(1, rescans.get())

        // Control: a later directory of the same Host arrives as an event, so an unrecorded one asks for nothing.
        load(coverage, silentlyCreatedRoot(language, name, text, sourceSet = "later"))
        assertEquals(1, rescans.get())
    }

    private fun load(coverage: RestoredIndexCoverage, root: VirtualFile) {
        runInEdtAndWait {
            coverage.load(listOf(RefreshSessionRoots(recursive = true, listOf(root))), LibraryFiles.NONE)
        }
    }

    private fun rescans(): AtomicInteger {
        val requested = AtomicInteger()
        val processor =
            object : ModuleRootListener {
                override fun rootsChanged(event: ModuleRootEvent) {
                    if (!event.isCausedByWorkspaceModelChangesOnly) requested.incrementAndGet()
                }
            }
        project.messageBus.connect(testRootDisposable).subscribe(ModuleRootListener.TOPIC, processor)
        return requested
    }

    /** The files that an index search finds, once the IDE has nothing left to index. */
    private fun searched(): List<String> {
        val dumb = DumbService.getInstance(project)
        dumb.waitForSmartMode()
        return ReadAction.compute<List<String>, RuntimeException> {
            CacheManager.getInstance(project)
                .getFilesWithWord(WORD, UsageSearchContext.ANY, GlobalSearchScope.projectScope(project), true)
                .map { it.name }
        }
    }

    /** Registers the root while it is absent, then creates it on disk and lists its parent without a refresh. */
    private fun silentlyCreatedRoot(
        language: String,
        name: String,
        text: String,
        sourceSet: String = "main",
    ): VirtualFile {
        val base = Files.createDirectories(Path.of(checkNotNull(project.basePath))).toRealPath()
        val parent = Files.createDirectories(base.resolve("src/$sourceSet"))
        val root = parent.resolve(language)
        val files = LocalFileSystem.getInstance()
        runInEdtAndWait {
            checkNotNull(files.refreshAndFindFileByNioFile(parent))
            ModuleRootModificationUtil.updateModel(module) { model ->
                // Only the root is content, so no scan lists its parent, as in a Host that has just started.
                val url = VfsUtilCore.pathToUrl(root.toString())
                model.addContentEntry(url).addSourceFolder(url, false)
            }
        }
        assertEquals(emptyList<String>(), searched())
        Files.writeString(Files.createDirectories(root).resolve(name), text)
        val found = runInEdtAndGet {
            checkNotNull(files.findFileByNioFile(parent)).children.single { it.name == language }
        }
        // Control: the root is readable, yet no search reaches it.
        assertEquals(emptyList<String>(), searched())
        return found
    }
}
