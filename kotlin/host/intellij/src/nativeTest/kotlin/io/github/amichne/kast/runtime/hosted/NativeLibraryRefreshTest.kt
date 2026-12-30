package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.VfsImplUtil
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.testFramework.runInEdtAndWait
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.workspace.ChangedArchiveListener
import io.github.amichne.kast.runtime.hosted.workspace.IntellijWorkspaceRefreshPort
import io.github.amichne.kast.runtime.hosted.workspace.LibraryFiles
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceRefreshEffectResult
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceRefreshModelBoundary
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceRefreshSettlement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryService
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** A build can replace a library in place, inside or outside the workspace. The next read must see its new content. */
class NativeLibraryRefreshTest : NativeSmartModeFixtureTest() {
    fun testAReadSeesTheNewContentOfEachReplacedLibrary() = withLibraries { libraries ->
        libraries.write("First" to 0)
        libraries.declare()
        libraries.read()
        assertEquals(List(LIBRARIES) { listOf("First.class") }, libraryClasses())

        // The IDE lists a changed archive again on its own only if this process has opened it.
        libraries.archives.forEach { VfsImplUtil.releaseHandler(it.toString()) }
        libraries.write("First" to 0, "Second" to 0)
        libraries.read()
        assertEquals(List(LIBRARIES) { listOf("First.class", "Second.class") }, libraryClasses())
    }

    fun testAReadSeesAnEntryThatChangedWithoutAChangeOfItsTimeOrLength() = withLibraries { libraries ->
        libraries.write("First" to 1)
        libraries.declare()
        libraries.read()
        assertEquals(List(LIBRARIES) { listOf(1) }, firstBytes())

        libraries.archives.forEach { VfsImplUtil.releaseHandler(it.toString()) }
        libraries.write("First" to 2)
        val changed = mutableListOf<String>()
        project.messageBus
            .connect(testRootDisposable)
            .subscribe(
                VirtualFileManager.VFS_CHANGES,
                object : BulkFileListener {
                    override fun after(events: List<VFileEvent>) {
                        events.filterIsInstance<VFileContentChangeEvent>().mapTo(changed) { it.path }
                    }
                },
            )
        libraries.read()
        assertEquals(List(LIBRARIES) { listOf(2) }, firstBytes())
        for (archive in libraries.archives) assertTrue("$changed", "$archive!/acme/First.class" in changed)

        changed.clear()
        libraries.read()
        assertEquals(emptyList<String>(), changed)
    }

    fun testAReadSeesALibraryThatABuildRemovesAndCreatesAgain() = withLibraries { libraries ->
        libraries.write("First" to 0)
        libraries.declare()
        libraries.read()
        libraries.archives.forEach { VfsImplUtil.releaseHandler(it.toString()) }
        libraries.remove()
        libraries.read()
        assertEquals(emptyList<List<String>>(), libraryClasses())

        libraries.write("Second" to 0)
        libraries.read()
        assertEquals(List(LIBRARIES) { listOf("Second.class") }, libraryClasses())
    }

    fun testAReadSeesALinkedLibraryWhoseTargetABuildCreatesLater() = withLibraries { libraries ->
        val targets = libraries.archives.map { it.resolveSibling("target-${it.fileName}") }
        targets.zip(libraries.archives).forEach { (target, link) -> Files.createSymbolicLink(link, target) }
        libraries.writeDirectories("First" to 0)
        libraries.declare()
        libraries.read()
        assertEquals(DIRECTORIES, libraryClasses().count { it.isNotEmpty() })
        // The watcher of the IDE reports a change at the path of the target, so each read must look at the link.
        val watchedByRead =
            ReadAction.compute<LibraryFiles, RuntimeException> { LibraryFiles.of(project, libraries.root) }
        assertEquals(libraries.archives.map(Path::toString), watchedByRead.outsideArchives.map(VirtualFile::getPath))

        libraries.write("First" to 0)
        libraries.read()
        assertEquals(List(LIBRARIES) { listOf("First.class") }, libraryClasses())

        targets.forEach(Files::delete)
        libraries.read()
        assertEquals(DIRECTORIES, libraryClasses().count { it.isNotEmpty() })
    }

    /** Runs [test] with one archive and one directory of class files in the workspace, and one of each outside. */
    private fun withLibraries(test: suspend (Libraries) -> Unit) = runBlocking {
        ApplicationManager.getApplication()
            .messageBus
            .connect(testRootDisposable)
            .subscribe(VirtualFileManager.VFS_CHANGES, ChangedArchiveListener())
        val base = Files.createDirectories(Path.of(checkNotNull(project.basePath))).toRealPath()
        val outside = Files.createTempDirectory("replaced-library").toRealPath()
        val owner = SupervisorJob(coroutineContext[Job])
        val query = HostedQueryService(project, CoroutineScope(coroutineContext + owner))
        try {
            val root =
                when (val parsed = CanonicalWorkspaceRoot.fromCanonicalPath(base)) {
                    is Refinement.Refined -> parsed.value
                    is Refinement.Rejected -> error("$base is not a workspace root: ${parsed.failure}")
                }
            val port =
                IntellijWorkspaceRefreshPort(
                    project = project,
                    root = root,
                    query = query,
                    modelInputs = WorkspaceRefreshModelBoundary(HostedGradleRevision()),
                )
            test(Libraries(port, root, base, outside))
        } finally {
            Disposer.dispose(query)
            owner.cancelAndJoin()
        }
    }

    private inner class Libraries(
        private val port: IntellijWorkspaceRefreshPort,
        val root: CanonicalWorkspaceRoot,
        private val base: Path,
        outside: Path,
    ) {
        val archives = listOf(base.resolve("inside.jar"), outside.resolve("outside.jar"))
        private val directories = listOf(base.resolve("inside"), outside.resolve("outside"))

        suspend fun read() {
            val completed = CompletableDeferred<WorkspaceRefreshSettlement>()
            port.startIncremental { completed.complete(it) }
            assertEquals(WorkspaceRefreshEffectResult.SUCCEEDED, withTimeout(15.seconds) { completed.await() })
        }

        /** Writes each class file as one byte. Every archive entry has the same fixed time, as Gradle writes it. */
        fun write(vararg classes: Pair<String, Int>) {
            for (archive in archives) {
                JarOutputStream(Files.newOutputStream(archive)).use { jar ->
                    for ((name, content) in classes) {
                        jar.putNextEntry(JarEntry("acme/$name.class").apply { timeLocal = ENTRY_TIME })
                        jar.write(content)
                        jar.closeEntry()
                    }
                }
            }
            writeDirectories(*classes)
        }

        fun writeDirectories(vararg classes: Pair<String, Int>) {
            for (directory in directories) {
                val holder = Files.createDirectories(directory.resolve("acme"))
                for ((name, content) in classes) Files.write(
                    holder.resolve("$name.class"),
                    byteArrayOf(content.toByte()),
                )
            }
        }

        fun remove() {
            archives.forEach(Files::delete)
            directories.forEach { it.toFile().deleteRecursively() }
        }

        fun declare() = runInEdtAndWait {
            val sources = Files.createDirectories(base.resolve("src/main/kotlin"))
            val content = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(base))
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.addContentEntry(content).addSourceFolder(VfsUtilCore.pathToUrl(sources.toString()), false)
            }
            for (root in archives.map { "jar://$it!/" } + directories.map { "file://$it" }) {
                checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByUrl(root)).children
                ModuleRootModificationUtil.addModuleLibrary(module, root, listOf(root), emptyList())
            }
        }
    }

    /** The class files that the IDE knows in each library, in the order of the libraries. */
    private fun libraryClasses(): List<List<String>> = classFiles { it.name }

    private fun firstBytes(): List<List<Int>> = classFiles { it.contentsToByteArray().first().toInt() }

    private fun <T> classFiles(describe: (VirtualFile) -> T): List<List<T>> =
        ReadAction.compute<List<List<T>>, RuntimeException> {
            OrderEnumerator.orderEntries(module).withoutSdk().librariesOnly().classes().roots.map { root ->
                classes(root).sortedBy(VirtualFile::getName).map(describe)
            }
        }

    private fun classes(root: VirtualFile): List<VirtualFile> = buildList {
        VfsUtilCore.visitChildrenRecursively(
            root,
            object : VirtualFileVisitor<Unit>() {
                override fun visitFile(file: VirtualFile): Boolean {
                    if (!file.isDirectory) add(file)
                    return true
                }
            },
        )
    }

    private companion object {
        const val DIRECTORIES = 2
        const val LIBRARIES = 2 + DIRECTORIES
        val ENTRY_TIME: LocalDateTime = LocalDateTime.of(1980, 2, 1, 0, 0)
    }
}
