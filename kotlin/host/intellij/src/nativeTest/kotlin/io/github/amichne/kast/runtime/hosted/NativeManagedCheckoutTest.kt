package io.github.amichne.kast.runtime.hosted

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.LibraryData
import com.intellij.openapi.externalSystem.model.project.LibraryDependencyData
import com.intellij.openapi.externalSystem.model.project.LibraryLevel
import com.intellij.openapi.externalSystem.model.project.LibraryPathType
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.vfs.LocalFileSystem
import io.github.amichne.kast.distribution.contract.gradle.CheckoutEvidence
import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.distribution.contract.gradle.SavedGradleImport
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.lifecycle.BeforeImport
import io.github.amichne.kast.runtime.hosted.lifecycle.BuildLogicBeforeImport
import io.github.amichne.kast.runtime.hosted.lifecycle.CheckoutBeforeImport
import io.github.amichne.kast.runtime.hosted.lifecycle.ImportedLibraryPlaces
import io.github.amichne.kast.runtime.hosted.lifecycle.ModelOrigin
import io.github.amichne.kast.runtime.hosted.lifecycle.TransformedLibraryFiles
import io.github.amichne.kast.runtime.hosted.lifecycle.adoptArchivedModel
import io.github.amichne.kast.runtime.hosted.lifecycle.modelLibraryReuse
import io.github.amichne.kast.runtime.hosted.lifecycle.modelOrigin
import io.github.amichne.kast.runtime.hosted.lifecycle.originReuse
import io.github.amichne.kast.runtime.hosted.lifecycle.recordImportedCheckout
import io.github.amichne.kast.runtime.hosted.workspace.CheckoutFailure
import io.github.amichne.kast.runtime.hosted.workspace.ImportedCheckout
import io.github.amichne.kast.runtime.hosted.workspace.IntellijWorkspaceRefreshPort
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlinx.serialization.json.Json

/** What the project saves about the checkout of its model, from the import through an archive to another machine. */
class NativeManagedCheckoutTest : NativeSmartModeFixtureTest() {
    private lateinit var root: Path

    private val libraries
        get() = TransformedLibraryFiles(checkout = root, kept = root.resolveSibling("${root.fileName}-kept"))

    private val extracted
        get() = root.resolve(".kotlin/metadata/kotlinTransformedMetadataLibraries/lib-commonMain.klib")

    private val saved
        get() = PropertiesComponent.getInstance(project)

    override fun setUp() {
        super.setUp()
        root = Files.createDirectories(Path.of(checkNotNull(project.basePath))).toRealPath()
        Files.writeString(root.resolve("modules.txt"), "app")
        Files.createDirectories(extracted.parent)
        Files.writeString(extracted, "library")
    }

    private fun import(checkout: CheckoutBeforeImport) =
        recordImportedCheckout(
            project = project,
            checkout = ImportedCheckout(root, builds = setOf(root)),
            before = BeforeImport(BuildLogicBeforeImport.Unknown(FileTime.fromMillis(0)), checkout),
            keeps = { libraries.keep(sequenceOf(extracted)) },
        )

    /** The model of the fixture names the one library that its import extracted. */
    private fun libraryReuse(): ManagedImportReuse {
        val gradle = IntellijWorkspaceRefreshPort.GRADLE
        val path = root.toString()
        val structure = DataNode(ProjectKeys.PROJECT, ProjectData(gradle, "fixture", path, path), null)
        val module = ModuleData(":", gradle, "JAVA_MODULE", "fixture", path, path)
        val library = LibraryData(gradle, "lib").apply { addPath(LibraryPathType.BINARY, extracted.toString()) }
        structure
            .createChild(ProjectKeys.MODULE, module)
            .createChild(ProjectKeys.LIBRARY_DEPENDENCY, LibraryDependencyData(module, library, LibraryLevel.MODULE))
        return modelLibraryReuse(
            project = project,
            structure = structure,
            places = ImportedLibraryPlaces(cache = root.resolveSibling("caches"), checkout = root, top = root),
            files = libraries,
        )
    }

    private fun evidence(): CheckoutEvidence? =
        saved.getValue(SavedGradleImport.CHECKOUT)?.let { Json.decodeFromString<CheckoutEvidence>(it) }

    private fun observed() = CheckoutBeforeImport.Observed(ImportedCheckout(root).read())

    fun testOnlyARepositoryThatAsksPaysForTheRecord() {
        import(CheckoutBeforeImport.NotAsked)
        assertNull(evidence())
        import(observed())
        assertTrue(evidence() is CheckoutEvidence.Known)
    }

    fun testAnEditDuringTheImportRecordsAnUnknownCheckout() {
        val before = observed()
        Files.writeString(root.resolve("modules.txt"), "app, web")
        import(before)
        assertEquals(CheckoutEvidence.Unknown, evidence())
    }

    fun testAnArchivedModelIsComparedUntilThisCheckoutOwnsIt() {
        import(observed())
        val imported = checkNotNull(evidence())
        assertEquals(ModelOrigin.Local, modelOrigin(project))
        saved.setValue(SavedGradleImport.ARCHIVED, Json.encodeToString<CheckoutEvidence>(imported))
        saved.setValue(SavedGradleImport.CHECKOUT, null)
        assertEquals(ModelOrigin.Archive(imported), modelOrigin(project))
        adoptArchivedModel(project)
        assertEquals(ModelOrigin.Local, modelOrigin(project))
        assertEquals(imported, evidence())
        saved.setValue(SavedGradleImport.ARCHIVED, "damaged")
        assertEquals(ModelOrigin.Archive(CheckoutEvidence.Unknown), modelOrigin(project))
    }

    /** The import before the policy did not read the checkout, so a producer would refuse its model at each attempt. */
    fun testAPolicyThatStartsToAskLeadsToOneImport() {
        val checkout = ImportedCheckout(root)
        import(CheckoutBeforeImport.NotAsked)
        assertEquals(ManagedImportReuse.CURRENT, originReuse(project, checkout, asked = false))
        assertEquals(ManagedImportReuse.CHECKOUT_NOT_RECORDED, originReuse(project, checkout, asked = true))
        import(CheckoutBeforeImport.Observed(Refinement.Rejected(CheckoutFailure.TOO_LARGE)))
        assertEquals(CheckoutEvidence.Unknown, evidence())
        assertEquals(ManagedImportReuse.CURRENT, originReuse(project, checkout, asked = true))
    }

    fun testATrustedArchiveBringsTheLibrariesOfItsImport() {
        import(observed())
        val imported = checkNotNull(evidence())
        val time = Files.getLastModifiedTime(extracted)
        Files.delete(extracted)
        // This checkout made its model, so an import restores what someone deleted.
        assertEquals(ManagedImportReuse.CACHED_LIBRARY_UNAVAILABLE, libraryReuse())
        assertTrue(Files.notExists(extracted))
        saved.setValue(SavedGradleImport.ARCHIVED, Json.encodeToString<CheckoutEvidence>(imported))
        assertEquals(ManagedImportReuse.CURRENT, libraryReuse())
        assertEquals("library", Files.readString(extracted))
        assertEquals(time.toMillis(), Files.getLastModifiedTime(extracted).toMillis())
        assertNotNull(LocalFileSystem.getInstance().findFileByNioFile(extracted))
        Files.writeString(extracted, "other")
        assertEquals(ManagedImportReuse.ARCHIVED_LIBRARIES_UNFIT, libraryReuse())
        assertEquals("other", Files.readString(extracted))
    }
}
