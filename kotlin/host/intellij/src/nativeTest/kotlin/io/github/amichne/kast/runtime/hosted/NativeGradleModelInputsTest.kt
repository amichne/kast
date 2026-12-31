package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import io.github.amichne.kast.runtime.hosted.workspace.GradleModelInputs
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceRefreshEffectResult
import io.github.amichne.kast.runtime.hosted.workspace.refreshModelInputs
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/** Each change of a Gradle input must leave the imported model pending until the next import. */
class NativeGradleModelInputsTest : NativeSmartModeFixtureTest() {
    private lateinit var checkout: Path
    private lateinit var userProperties: Path
    private var editedAt = 0L
    private lateinit var tracker: HostedGradleChangeTracker

    override fun setUp() {
        super.setUp()
        val directory = Files.createDirectories(Path.of(checkNotNull(project.basePath))).toRealPath()
        checkout = Files.createDirectory(directory.resolve("checkout"))
        userProperties = Files.createDirectory(directory.resolve("home")).resolve("gradle.properties")
        listOf(checkout, userProperties.parent).forEach { list(it) }
        val root = root()
        val catalog = checkout.resolve("gradle/libs.versions.toml")
        val inputs = GradleModelInputs(listOf(catalog, checkout.resolve(JAVA_HOME_SETTING), userProperties))
        tracker = HostedGradleChangeTracker(project, root) { inputs }
        Disposer.register(testRootDisposable, tracker)
    }

    private fun root(): CanonicalWorkspaceRoot = CanonicalWorkspaceRoot.fromCanonicalPath(checkout).packetQueryRefined()

    fun testACreatedChangedOrDeletedFileOutsideTheWorkspaceIsAChange() {
        refreshModelInputs(listOf(userProperties))
        assertFalse(tracker.revision.pending())
        for (change in
            listOf<() -> Any>(
                { Files.writeString(userProperties, "flavor=blue\n") },
                { Files.writeString(userProperties, "flavor=green\n") },
                { Files.delete(userProperties) },
            )) {
            val _ = change()
            refreshModelInputs(listOf(userProperties))
            assertTrue(tracker.revision.pending())
            tracker.revision.beginOwnedImport().settled(WorkspaceRefreshEffectResult.SUCCEEDED)
            refreshModelInputs(listOf(userProperties))
            assertFalse(tracker.revision.pending())
        }
    }

    fun testAnEditDuringAnImportStaysPending() {
        import { edit("flavor=blue\n") }
        assertTrue(tracker.revision.pending())
        import {}
        assertFalse(tracker.revision.pending())
    }

    /** The last text can equal the text of the import's begin, but the import can have read the text between them. */
    fun testAnEditDuringAnImportStaysPendingWhenItIsUndone() {
        edit("flavor=blue\n")
        import {
            edit("flavor=green\n")
            edit("flavor=blue\n")
        }
        assertTrue(tracker.revision.pending())
    }

    fun testTextThatTheBuildWritesAgainDuringAnImportIsNoChange() {
        import { edit("flavor=blue\n") }
        import { edit("flavor=blue\n") }
        assertFalse(tracker.revision.pending())
        import { edit("flavor=green\n") }
        assertTrue(tracker.revision.pending())
    }

    private fun import(duringImport: () -> Unit) {
        val ticket = runInEdtAndGet { tracker.revision.beginOwnedImport() }
        duringImport()
        ticket.settled(WorkspaceRefreshEffectResult.SUCCEEDED)
    }

    private fun edit(text: String) {
        Files.writeString(userProperties, text)
        Files.setLastModifiedTime(userProperties, FileTime.fromMillis(++editedAt * MILLIS_PER_SECOND))
        refreshModelInputs(listOf(userProperties))
    }

    fun testADirectoryThatAppearsWithACatalogIsAChange() {
        Files.createFile(Files.createDirectory(checkout.resolve("docs")).resolve("libs.versions.toml"))
        list(checkout)
        assertFalse(tracker.revision.pending())
        Files.createFile(Files.createDirectory(checkout.resolve("gradle")).resolve("libs.versions.toml"))
        list(checkout)
        assertTrue(tracker.revision.pending())
    }

    /** The IDE lists a file in the directory that the first import of a checkout makes. */
    fun testTheDirectoryOfGradleIsAChangeOnlyWithItsSetting() {
        val setting = checkout.resolve(JAVA_HOME_SETTING)
        Files.createDirectories(setting.resolveSibling("9.9.4"))
        list(checkout)
        assertFalse(tracker.revision.pending())
        list(setting.parent)
        Files.writeString(setting, "java.home=/jdk\n")
        list(setting.parent)
        assertTrue(tracker.revision.pending())
    }

    fun testTheDirectoryOfGradleThatAppearsWithItsSettingIsAChange() {
        Files.writeString(
            Files.createDirectory(checkout.resolve(".gradle")).resolve("config.properties"),
            "java.home=/jdk\n",
        )
        list(checkout)
        assertTrue(tracker.revision.pending())
    }

    /** As the refresh of a read does: one level, with the children known. */
    private fun list(directory: Path) {
        val file = runInEdtAndGet { checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory)) }
        runInEdtAndWait {
            file.children
            file.refresh(false, false)
        }
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1_000L
        const val JAVA_HOME_SETTING = ".gradle/config.properties"
    }
}
