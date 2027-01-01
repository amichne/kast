package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.readAction
import com.intellij.openapi.externalSystem.util.calculateCrc
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.runInEdtAndGet
import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.lifecycle.GradleHomeFiles
import io.github.amichne.kast.runtime.hosted.lifecycle.GradleLibraryRefresh
import io.github.amichne.kast.runtime.hosted.lifecycle.compareGradleSettings
import io.github.amichne.kast.runtime.hosted.lifecycle.refreshRecreatedLibraries
import io.github.amichne.kast.runtime.hosted.workspace.GradleModelInputs
import io.github.amichne.kast.runtime.hosted.workspace.IntellijWorkspaceRefreshPort
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

class NativeManagedGradleSettingsTest : NativeSmartModeFixtureTest() {
    fun testLibraryRecreatedUnderAMissingDirectoryBecomesVisibleToIntelliJ() = runBlocking {
        val directory = Files.createDirectories(Path.of(checkNotNull(project.basePath))).toRealPath()
        val transforms = Files.createDirectory(directory.resolve("transforms"))
        val jar = transforms.resolve("key/transformed/lib.jar")
        val local = LocalFileSystem.getInstance()
        val parent = runInEdtAndGet { checkNotNull(local.refreshAndFindFileByNioFile(transforms)) }
        assertTrue(readAction { parent.children.isEmpty() })
        assertNull(local.findFileByNioFile(jar))

        Files.createDirectories(jar.parent)
        Files.createFile(jar)
        assertNull(local.findFileByNioFile(jar))
        assertEquals(GradleLibraryRefresh.REFRESHED, refreshRecreatedLibraries(sequenceOf(jar)))
        assertNotNull(local.findFileByNioFile(jar))
        assertEquals(GradleLibraryRefresh.UNCHANGED, refreshRecreatedLibraries(sequenceOf(jar)))
    }

    fun testUnchangedGradleUserPropertiesKeepTheImportedModel() = runBlocking {
        val inputs = inputs()
        assertEquals(ManagedImportReuse.CURRENT, inputs.compare())
    }

    fun testSameSizeChangeWithRestoredTimestampInvalidatesTheModel() = runBlocking {
        val inputs = inputs()
        val timestamp = Files.getLastModifiedTime(inputs.properties)
        Files.writeString(inputs.properties, "flavor=gold\n")
        Files.setLastModifiedTime(inputs.properties, timestamp)
        assertEquals(ManagedImportReuse.INPUTS_CHANGED, inputs.compare())
        // The next native import must also see the changed contents when it saves its checksums.
        val refreshed = readAction {
            val file = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(inputs.properties))
            file.contentsToByteArray().decodeToString()
        }
        assertEquals("flavor=gold\n", refreshed)
    }

    fun testRemovalOfGradleUserPropertiesInvalidatesTheModel() = runBlocking {
        val inputs = inputs()
        Files.delete(inputs.properties)
        assertEquals(ManagedImportReuse.INPUTS_CHANGED, inputs.compare())
    }

    fun testAbsentUserPropertiesKeepTheWorkspaceOnlyModel() = runBlocking {
        val inputs = inputs(withUserProperties = false)
        assertEquals(ManagedImportReuse.CURRENT, inputs.compare())
    }

    fun testAWorkspaceChangeStillInvalidatesTheModelWithUnchangedUserProperties() = runBlocking {
        val inputs = inputs()
        Files.delete(inputs.build)
        assertEquals(ManagedImportReuse.INPUTS_CHANGED, inputs.compare())
    }

    fun testNewGradleUserPropertiesInvalidateTheModel() = runBlocking {
        val inputs = inputs(withUserProperties = false)
        Files.writeString(inputs.properties, "flavor=gold\n")
        assertEquals(ManagedImportReuse.INPUTS_CHANGED, inputs.compare())
    }

    fun testUserPropertiesThatAppearAfterTheirRefreshInvalidateTheModel() = runBlocking {
        val inputs = inputs(withUserProperties = false)
        val gradleHome = GradleHomeFiles.refreshed(inputs.home)
        Files.writeString(inputs.properties, "flavor=gold\n")
        assertEquals(ManagedImportReuse.INPUTS_CHANGED, inputs.compare(gradleHome))
    }

    fun testAnInitScriptOfTheGradleHomeIsComparedLikeTheUserProperties() = runBlocking {
        val inputs = inputs()
        Files.writeString(inputs.initScript, "val flavor = 1\n")
        assertEquals(ManagedImportReuse.INPUTS_CHANGED, inputs.compare())
        val imported = inputs.copy(saved = inputs.saved + checksum(inputs.initScript))
        assertEquals(ManagedImportReuse.CURRENT, imported.compare())
        Files.writeString(inputs.initScript, "val flavor = 2\n")
        assertEquals(ManagedImportReuse.INPUTS_CHANGED, imported.compare())
        Files.delete(inputs.initScript)
        assertEquals(ManagedImportReuse.INPUTS_CHANGED, imported.compare())
    }

    private suspend fun checksum(path: Path): Pair<String, Long> = readAction {
        val file = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(path))
        file.path to file.calculateCrc(project, IntellijWorkspaceRefreshPort.GRADLE)
    }

    fun testUserPropertiesWithoutANativeChecksumCannotAuthorizeReuse() = runBlocking {
        val inputs = inputs(withUserProperties = false)
        Files.createFile(inputs.properties)
        assertEquals(ManagedImportReuse.GRADLE_HOME_FILE_UNAVAILABLE, inputs.compare())
    }

    fun testAnUntrackedUserPropertiesFileCannotAuthorizeReuse() = runBlocking {
        val inputs = inputs(withUserProperties = false)
        Files.writeString(inputs.properties, "flavor=gold\n")
        assertEquals(ManagedImportReuse.GRADLE_HOME_FILE_UNAVAILABLE, inputs.compare(files = listOf(inputs.build)))
    }

    fun testSymlinkInPlaceOfUserPropertiesCannotAuthorizeReuse() = runBlocking {
        val inputs = inputs()
        val redirected = Files.move(inputs.properties, inputs.properties.resolveSibling("redirected"))
        Files.createSymbolicLink(inputs.properties, redirected)
        assertEquals(ManagedImportReuse.GRADLE_HOME_FILE_UNAVAILABLE, inputs.compare())
    }

    fun testDirectoryInPlaceOfUserPropertiesCannotAuthorizeReuse() = runBlocking {
        val inputs = inputs()
        Files.delete(inputs.properties)
        Files.createDirectory(inputs.properties)
        assertEquals(ManagedImportReuse.GRADLE_HOME_FILE_UNAVAILABLE, inputs.compare())
    }

    fun testAnotherHomesPropertiesCannotAuthorizeReuseEvenWithMatchingChecksums() = runBlocking {
        val inputs = inputs()
        val otherHome = inputs.properties.parent.resolveSibling("other")
        assertEquals(
            ManagedImportReuse.INPUTS_UNAVAILABLE,
            inputs.compare(gradleHome = GradleHomeFiles.refreshed(otherHome)),
        )
    }

    fun testTraversalOutsideTheWorkspaceCannotAuthorizeReuse() = runBlocking {
        val inputs = inputs()
        val alias = inputs.build.parent.resolve("../shared/gradle.properties")
        val files = listOf(inputs.build, inputs.properties, alias)
        assertEquals(ManagedImportReuse.INPUTS_UNAVAILABLE, inputs.compare(files = files))
    }

    /** The IDE reports the refresh of the user properties as a change, also when their content is the same. */
    fun testAComparisonThatFindsNoChangeSettlesTheRefreshBeforeIt() = runBlocking {
        val inputs = inputs()
        val tracker = inputs.tracker()
        val gradleHome = GradleHomeFiles.refreshed(inputs.home)
        assertTrue(tracker.revision.pending())
        val comparison = tracker.revision.beginInputComparison()
        assertEquals(ManagedImportReuse.CURRENT, inputs.compare(gradleHome))
        comparison.matched()
        assertFalse(tracker.revision.pending())
    }

    fun testAnInputThatAppearsDuringTheComparisonStaysPending() = runBlocking {
        val inputs = inputs()
        val tracker = inputs.tracker()
        val gradleHome = GradleHomeFiles.refreshed(inputs.home)
        val comparison = tracker.revision.beginInputComparison()
        val reuse = inputs.compare(gradleHome)
        Files.writeString(inputs.local, "sdk.dir=/sdk\n")
        runInEdtAndGet { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(inputs.local) }
        assertEquals(ManagedImportReuse.CURRENT, reuse)
        comparison.matched()
        assertTrue(tracker.revision.pending())
        assertEquals(ManagedImportReuse.INPUTS_CHANGED, inputs.compare(gradleHome))
    }

    private fun Inputs.tracker(): HostedGradleChangeTracker =
        HostedGradleChangeTracker(project, root) { GradleModelInputs(listOf(build, local, properties)) }
            .also { Disposer.register(testRootDisposable, it) }

    private data class Inputs(
        val root: CanonicalWorkspaceRoot,
        val build: Path,
        val properties: Path,
        val saved: Map<String, Long>,
    ) {
        val local: Path = build.resolveSibling("local.properties")
        val home: Path = properties.parent
        val initScript: Path = home.resolve("init.gradle.kts")
    }

    private suspend fun inputs(withUserProperties: Boolean = true): Inputs {
        val directory = Files.createDirectories(Path.of(checkNotNull(project.basePath))).toRealPath()
        val checkout = Files.createDirectory(directory.resolve("checkout"))
        val root = (CanonicalWorkspaceRoot.fromCanonicalPath(checkout) as Refinement.Refined).value
        val build = Files.writeString(checkout.resolve("gradle.properties"), "feature=true\n")
        val home = Files.createDirectory(directory.resolve("shared"))
        val properties = home.resolve("gradle.properties")
        val paths =
            if (withUserProperties) listOf(build, Files.writeString(properties, "flavor=blue\n")) else listOf(build)
        val files = runInEdtAndGet {
            val local = LocalFileSystem.getInstance()
            // The IDE reports a new file only in a directory whose children it knows.
            checkNotNull(local.refreshAndFindFileByNioFile(checkout)).children
            paths.map { checkNotNull(local.refreshAndFindFileByNioFile(it)) }
        }
        val saved = readAction {
            files.associate { it.path to it.calculateCrc(project, IntellijWorkspaceRefreshPort.GRADLE) }
        }
        assertTrue(saved.values.all { it != 0L })
        return Inputs(root = root, build = build, properties = properties, saved = saved)
    }

    private suspend fun Inputs.compare(
        gradleHome: GradleHomeFiles = GradleHomeFiles.refreshed(home),
        files: List<Path> = listOf(build, local, properties, initScript),
    ): ManagedImportReuse =
        compareGradleSettings(
            project = project,
            root = root,
            files = files,
            gradleHome = gradleHome,
            savedChecksums = saved,
        )
}
