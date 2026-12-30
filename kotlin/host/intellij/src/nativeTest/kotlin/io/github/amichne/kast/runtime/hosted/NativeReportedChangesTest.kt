package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.openapi.vfs.impl.local.LocalFileSystemImpl
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.testFramework.runInEdtAndGet
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchReport
import io.github.amichne.kast.runtime.hosted.workspace.RefreshSessionRoots
import io.github.amichne.kast.runtime.hosted.workspace.markReportedChanges
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * No watcher runs here. A recursive session then compares every file, and a flat one compares only marked files. So
 * each case uses flat sessions, and the IDE learns of a change only from the reports that the refresh applies.
 */
class NativeReportedChangesTest : NativeSmartModeFixtureTest() {
    private lateinit var base: Path

    private val build: Path
        get() = base.resolve("build.gradle.kts")

    private val source: Path
        get() = base.resolve("src/main/p/A.kt")

    override fun setUp() {
        super.setUp()
        base = Files.createDirectories(Path.of(checkNotNull(project.basePath))).toRealPath()
        Files.writeString(build, BEFORE)
        Files.createDirectories(source.parent)
        Files.writeString(source, BEFORE)
        load(base)
        // The IDE keeps a content that it read. A first read gives the content on disk, whatever the IDE knows.
        assertEquals(listOf(BEFORE, BEFORE), listOf(content(build), content(source)))
    }

    fun testAFlatSessionDeliversAReportedBuildFile() {
        Files.writeString(build, AFTER)
        refresh(base)
        assertEquals("control: no report, no change", BEFORE, content(build))
        refresh(base, NativeWatchReport.Changed(build.toString()))
        assertEquals(AFTER, content(build))
    }

    fun testEachKindOfReportDeliversTheChange() {
        val reports =
            listOf(
                NativeWatchReport.Changed(source.toString()),
                NativeWatchReport.CreatedOrDeleted(source.toString()),
                NativeWatchReport.Directory(source.parent.toString()),
                NativeWatchReport.Tree(base.resolve("src").toString()),
                NativeWatchReport.Everything,
            )
        for ((index, report) in reports.withIndex()) {
            val before = content(source)
            val after = "// after change $index\n"
            Files.writeString(source, after)
            refresh(source.parent)
            assertEquals("control: $report", before, content(source))
            refresh(source.parent, report)
            assertEquals("$report", after, content(source))
        }
    }

    /** A session lists the names of its own roots again, so this case looks at the marks. */
    fun testAReportOfANewOrDeletedFileMarksTheNearestDirectoryThatTheIdeKnows() {
        val main = known(base.resolve("src/main"))
        val directory = known(source.parent)
        assertEquals("control", listOf(false, false), listOf(main, directory).map(NewVirtualFile::isDirty))
        val added = base.resolve("src/main/q/deep/B.kt")
        mark(base, NativeWatchReport.CreatedOrDeleted(added.toString()))
        assertEquals(listOf(true, false), listOf(main, directory).map(NewVirtualFile::isDirty))
        mark(base, NativeWatchReport.CreatedOrDeleted(source.toString()))
        assertEquals(listOf(true, true), listOf(main, directory).map(NewVirtualFile::isDirty))
    }

    fun testAReportOfTheRealPathReachesARootBehindALink() {
        val link = Files.createSymbolicLink(base.resolve("linked"), source.parent)
        val linked = link.resolve("A.kt")
        load(link)
        assertEquals(BEFORE, content(linked))
        for (report in listOf(source, source.parent.parent).map { NativeWatchReport.Tree(it.toString()) }) {
            val before = content(linked)
            val after = "// after $report\n"
            Files.writeString(source, after)
            refresh(link)
            assertEquals("control: $report", before, content(linked))
            refresh(link, report)
            assertEquals("$report", after, content(linked))
        }
    }

    /** The platform's own watcher runs here, because only its copy of the reports knows a link that is no root. */
    fun testAFlatSessionDeliversAChangeOfALinkedBuildFile() {
        val real = base.resolve("shared/real.gradle.kts")
        Files.createDirectories(real.parent)
        Files.writeString(real, BEFORE)
        Files.delete(build)
        Files.createSymbolicLink(build, real)
        load(base)
        assertEquals(BEFORE, content(build))
        val files = LocalFileSystem.getInstance()
        val watcher = checkNotNull(files as? LocalFileSystemImpl).fileWatcher
        val reported = LinkedBlockingQueue<String>()
        watcher.startup(reported::add)
        try {
            val root = checkNotNull(files.addRootToWatch(base.toString(), true))
            waitUntil { watcher.isOperational && !watcher.isSettingRoots }
            // A new watch root is dirty as a whole.
            load(base)
            Files.writeString(real, AFTER)
            waitUntil { reported.poll() == real.toString() }
            // The platform's task can hold the report for a moment when the first refresh starts.
            repeat(2) { refresh(base) }
            files.removeWatchedRoot(root)
        } finally {
            watcher.shutdown()
        }
        assertEquals(AFTER, content(build))
    }

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WATCHER_SECONDS)
        while (!condition()) {
            check(System.nanoTime() < end) { "the watcher did not answer" }
            Thread.sleep(WATCHER_POLL_MILLIS)
        }
    }

    /** A mark that comes while a refresh compares the parent leaves a dirty file below a clean parent. */
    fun testAReportMarksEachParentOfAFileThatIsDirtyAlready() {
        val file = known(source)
        file.markDirty()
        val parents = generateSequence(file.parent, NewVirtualFile::getParent).toList()
        parents.forEach(NewVirtualFile::markClean)
        mark(base, NativeWatchReport.Changed(source.toString()))
        assertEquals(emptyList<VirtualFile>(), parents.filterNot(NewVirtualFile::isDirty))
    }

    /** Makes the IDE know every file below [path], with no mark left. */
    private fun load(path: Path) {
        val root = runInEdtAndGet { checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)) }
        VfsUtilCore.visitChildrenRecursively(root, object : VirtualFileVisitor<Unit>() {})
        RefreshQueue.getInstance().refresh(async = false, recursive = true, finishRunnable = null, files = listOf(root))
    }

    /** The session order of a read: the marks of the reports first, then one flat session. */
    private fun refresh(directory: Path, vararg reports: NativeWatchReport) {
        val root = known(directory)
        mark(directory, *reports)
        RefreshQueue.getInstance()
            .refresh(async = false, recursive = false, finishRunnable = null, files = listOf(root))
    }

    private fun mark(directory: Path, vararg reports: NativeWatchReport) =
        markReportedChanges(
            reports.toList(),
            listOf(RefreshSessionRoots(recursive = false, listOf(known(directory)))),
        )

    private fun find(path: Path): VirtualFile? = LocalFileSystem.getInstance().findFileByPathIfCached(path.toString())

    private fun known(path: Path): NewVirtualFile = checkNotNull(find(path) as? NewVirtualFile)

    private fun content(path: Path): String = VfsUtilCore.loadText(known(path))

    private companion object {
        const val WATCHER_SECONDS = 20L
        const val WATCHER_POLL_MILLIS = 10L
        const val BEFORE = "// before\n"
        const val AFTER = "// after the change\n"
    }
}
