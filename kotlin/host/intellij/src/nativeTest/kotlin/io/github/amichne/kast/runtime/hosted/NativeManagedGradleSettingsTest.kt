package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.readAction
import com.intellij.openapi.externalSystem.util.calculateCrc
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.runInEdtAndGet
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.lifecycle.GradleLibraryRefresh
import io.github.amichne.kast.runtime.hosted.lifecycle.ManagedImportReuse
import io.github.amichne.kast.runtime.hosted.lifecycle.compareGradleSettings
import io.github.amichne.kast.runtime.hosted.lifecycle.refreshRecreatedJars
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
        assertEquals(GradleLibraryRefresh.REFRESHED, refreshRecreatedJars(sequenceOf(jar)))
        assertNotNull(local.findFileByNioFile(jar))
        assertEquals(GradleLibraryRefresh.UNCHANGED, refreshRecreatedJars(sequenceOf(jar)))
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

    fun testUserPropertiesWithoutANativeChecksumCannotAuthorizeReuse() = runBlocking {
        val inputs = inputs(withUserProperties = false)
        Files.createFile(inputs.properties)
        assertEquals(ManagedImportReuse.USER_PROPERTIES_UNAVAILABLE, inputs.compare())
    }

    fun testAnUntrackedUserPropertiesFileCannotAuthorizeReuse() = runBlocking {
        val inputs = inputs(withUserProperties = false)
        Files.writeString(inputs.properties, "flavor=gold\n")
        assertEquals(ManagedImportReuse.USER_PROPERTIES_UNAVAILABLE, inputs.compare(files = listOf(inputs.build)))
    }

    fun testSymlinkInPlaceOfUserPropertiesCannotAuthorizeReuse() = runBlocking {
        val inputs = inputs()
        val redirected = Files.move(inputs.properties, inputs.properties.resolveSibling("redirected"))
        Files.createSymbolicLink(inputs.properties, redirected)
        assertEquals(ManagedImportReuse.USER_PROPERTIES_UNAVAILABLE, inputs.compare())
    }

    fun testDirectoryInPlaceOfUserPropertiesCannotAuthorizeReuse() = runBlocking {
        val inputs = inputs()
        Files.delete(inputs.properties)
        Files.createDirectory(inputs.properties)
        assertEquals(ManagedImportReuse.USER_PROPERTIES_UNAVAILABLE, inputs.compare())
    }

    fun testAnotherHomesPropertiesCannotAuthorizeReuseEvenWithMatchingChecksums() = runBlocking {
        val inputs = inputs()
        val otherHome = inputs.properties.parent.resolveSibling("other")
        assertEquals(
            ManagedImportReuse.INPUTS_UNAVAILABLE,
            inputs.compare(userProperties = otherHome.resolve("gradle.properties")),
        )
    }

    fun testTraversalOutsideTheWorkspaceCannotAuthorizeReuse() = runBlocking {
        val inputs = inputs()
        val alias = inputs.build.parent.resolve("../shared/gradle.properties")
        val files = listOf(inputs.build, inputs.properties, alias)
        assertEquals(ManagedImportReuse.INPUTS_UNAVAILABLE, inputs.compare(files = files))
    }

    private data class Inputs(
        val root: CanonicalWorkspaceRoot,
        val build: Path,
        val properties: Path,
        val saved: Map<String, Long>,
    )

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
            paths.map { checkNotNull(local.refreshAndFindFileByNioFile(it)) }
        }
        val saved = readAction {
            files.associate { it.path to it.calculateCrc(project, IntellijWorkspaceRefreshPort.GRADLE) }
        }
        assertTrue(saved.values.all { it != 0L })
        return Inputs(root = root, build = build, properties = properties, saved = saved)
    }

    private suspend fun Inputs.compare(
        userProperties: Path = properties,
        files: List<Path> = listOf(build, properties),
    ): ManagedImportReuse =
        compareGradleSettings(
            project = project,
            root = root,
            files = files,
            userProperties = userProperties,
            savedChecksums = saved,
        )
}
