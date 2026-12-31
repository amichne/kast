package io.github.amichne.kast.runtime.hosted

import com.intellij.ide.util.PropertiesComponent
import io.github.amichne.kast.distribution.contract.gradle.CheckoutEvidence
import io.github.amichne.kast.distribution.contract.gradle.SavedGradleImport
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.lifecycle.BeforeImport
import io.github.amichne.kast.runtime.hosted.lifecycle.BuildLogicBeforeImport
import io.github.amichne.kast.runtime.hosted.lifecycle.CheckoutBeforeImport
import io.github.amichne.kast.runtime.hosted.lifecycle.ManagedImportReuse
import io.github.amichne.kast.runtime.hosted.lifecycle.ModelOrigin
import io.github.amichne.kast.runtime.hosted.lifecycle.adoptArchivedModel
import io.github.amichne.kast.runtime.hosted.lifecycle.modelOrigin
import io.github.amichne.kast.runtime.hosted.lifecycle.originReuse
import io.github.amichne.kast.runtime.hosted.lifecycle.recordImportedCheckout
import io.github.amichne.kast.runtime.hosted.workspace.CheckoutFailure
import io.github.amichne.kast.runtime.hosted.workspace.ImportedCheckout
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlinx.serialization.json.Json

/** What the project saves about the checkout of its model, from the import through an archive to another machine. */
class NativeManagedCheckoutTest : NativeSmartModeFixtureTest() {
    private lateinit var root: Path

    private val saved
        get() = PropertiesComponent.getInstance(project)

    override fun setUp() {
        super.setUp()
        root = Files.createDirectories(Path.of(checkNotNull(project.basePath))).toRealPath()
        Files.writeString(root.resolve("modules.txt"), "app")
    }

    private fun import(checkout: CheckoutBeforeImport) =
        recordImportedCheckout(
            project,
            ImportedCheckout(root, builds = setOf(root)),
            BeforeImport(BuildLogicBeforeImport.Unknown(FileTime.fromMillis(0)), checkout),
        )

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
}
