package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.project.Project
import io.github.amichne.kast.distribution.contract.gradle.CheckoutEvidence
import io.github.amichne.kast.distribution.contract.gradle.ImportedCheckoutRecord
import io.github.amichne.kast.distribution.contract.gradle.ImportedLibrary
import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.distribution.contract.gradle.SavedGradleImport
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.workspace.BaselinePolicyFile
import io.github.amichne.kast.runtime.hosted.workspace.BuildReadObserver
import io.github.amichne.kast.runtime.hosted.workspace.CheckoutFailure
import io.github.amichne.kast.runtime.hosted.workspace.CheckoutReading
import io.github.amichne.kast.runtime.hosted.workspace.ImportedCheckout
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** What was on the disk before an import. */
internal class BeforeImport(
    val buildLogic: BuildLogicBeforeImport,
    val checkout: CheckoutBeforeImport,
    val observer: BuildReadObserver = BuildReadObserver.Absent,
)

internal sealed interface CheckoutBeforeImport {
    /** The model stays on this machine, so no import has to pay for a second reading of the checkout. */
    data object NotAsked : CheckoutBeforeImport

    data class Observed(val reading: Refinement<CheckoutReading, CheckoutFailure>) : CheckoutBeforeImport
}

/** Reads the disk, so it does not belong on the EDT. */
internal fun beforeImport(project: Project, root: CanonicalWorkspaceRoot): BeforeImport {
    val logic = buildLogicBeforeImport(project, root)
    val checkout = gradleHome(project).fileSystem.getPath(root.value)
    return BeforeImport(
        logic,
        if (BaselinePolicyFile(checkout).asksForPortableModel())
            CheckoutBeforeImport.Observed(ImportedCheckout(checkout).read())
        else CheckoutBeforeImport.NotAsked,
        if (ManagedHeadlessHost.current() == null) BuildReadObserver.Absent
        else BuildReadObserver.start(PathManager.getSystemDir().resolve("kast-build-reads")),
    )
}

/** Records the checkout that an import read, for a model that leaves this machine, and [keeps] what it wrote there. */
internal fun recordImportedCheckout(
    project: Project,
    checkout: ImportedCheckout,
    before: BeforeImport,
    keeps: () -> Refinement<List<ImportedLibrary>, CheckoutFailure>,
) {
    val saved = PropertiesComponent.getInstance(project)
    val evidence =
        when (val seen = before.checkout) {
            CheckoutBeforeImport.NotAsked -> null
            is CheckoutBeforeImport.Observed ->
                when (val imported = imported(checkout, seen.reading, keeps)) {
                    is Refinement.Refined -> CheckoutEvidence.Known(imported.value)
                    is Refinement.Rejected -> {
                        observe("import=UNKNOWN failure=${imported.failure}")
                        CheckoutEvidence.Unknown
                    }
                }
        }
    saved.setValue(SavedGradleImport.CHECKOUT, evidence?.let { Json.encodeToString<CheckoutEvidence>(it) })
}

private fun imported(
    checkout: ImportedCheckout,
    before: Refinement<CheckoutReading, CheckoutFailure>,
    keeps: () -> Refinement<List<ImportedLibrary>, CheckoutFailure>,
): Refinement<ImportedCheckoutRecord, CheckoutFailure> {
    val found =
        when (before) {
            is Refinement.Refined -> before.value
            is Refinement.Rejected -> return before
        }
    val after =
        when (val read = checkout.read()) {
            is Refinement.Refined -> read.value
            is Refinement.Rejected -> return read
        }
    val generated =
        when (val sources = checkout.generatedSources()) {
            is Refinement.Refined -> sources.value
            is Refinement.Rejected -> return sources
        }
    if (!checkout.unchanged(found, after)) return Refinement.Rejected(CheckoutFailure.CHANGED_DURING_READ)
    return when (val libraries = keeps()) {
        is Refinement.Refined ->
            Refinement.Refined(
                ImportedCheckoutRecord(
                    digest = after.digest,
                    generatedSources = generated,
                    privateContent = checkout.privateContent,
                    libraries = libraries.value,
                )
            )
        is Refinement.Rejected -> libraries
    }
}

/** Whether the model comes from an archive, and for which checkout. */
internal sealed interface ModelOrigin {
    /** This machine imported it, or compared it with this checkout before. */
    data object Local : ModelOrigin

    data class Archive(val checkout: CheckoutEvidence) : ModelOrigin
}

internal fun modelOrigin(project: Project): ModelOrigin =
    when (val saved = PropertiesComponent.getInstance(project).getValue(SavedGradleImport.ARCHIVED)) {
        null -> ModelOrigin.Local
        else ->
            ModelOrigin.Archive(
                try {
                    Json.decodeFromString<CheckoutEvidence>(saved)
                } catch (_: SerializationException) {
                    CheckoutEvidence.Unknown
                }
            )
    }

/** Whether the checkout of this model permits its use. [asked] tells that the policy wants the model to travel. */
internal fun originReuse(project: Project, checkout: ImportedCheckout, asked: Boolean): ManagedImportReuse =
    when (val origin = modelOrigin(project)) {
        ModelOrigin.Local ->
            if (asked && PropertiesComponent.getInstance(project).getValue(SavedGradleImport.CHECKOUT) == null)
                ManagedImportReuse.CHECKOUT_NOT_RECORDED
            else ManagedImportReuse.CURRENT
        is ModelOrigin.Archive -> archivedModelReuse(origin.checkout, checkout)
    }

/** Reads the disk. A model of an archive is current only for the files that its import read. */
internal fun archivedModelReuse(archived: CheckoutEvidence, checkout: ImportedCheckout): ManagedImportReuse =
    when (archived) {
        CheckoutEvidence.Unknown -> ManagedImportReuse.ARCHIVED_CHECKOUT_UNKNOWN
        is CheckoutEvidence.Known -> {
            val generated = checkout.generatedSources()
            when (val current = checkout.read()) {
                is Refinement.Rejected -> {
                    observe("comparison=UNKNOWN failure=${current.failure}")
                    ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS
                }
                is Refinement.Refined ->
                    when {
                        current.value.digest != archived.imported.digest -> ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS
                        generated !is Refinement.Refined ||
                            !generated.value.containsAll(archived.imported.generatedSources) ->
                            ManagedImportReuse.GENERATED_SOURCES_ABSENT
                        else -> ManagedImportReuse.CURRENT
                    }
            }
        }
    }

/**
 * Whether this machine has the libraries of the model. For an archived model this writes those of its import into the
 * checkout, so [savedModelReuse] asks it last.
 */
internal fun modelLibraryReuse(
    project: Project,
    structure: DataNode<ProjectData>,
    places: ImportedLibraryPlaces,
    files: TransformedLibraryFiles,
): ManagedImportReuse =
    when (val origin = modelOrigin(project)) {
        ModelOrigin.Local -> importedLibraryReuse(structure, places)
        is ModelOrigin.Archive ->
            when (val checkout = origin.checkout) {
                CheckoutEvidence.Unknown -> ManagedImportReuse.ARCHIVED_CHECKOUT_UNKNOWN
                is CheckoutEvidence.Known ->
                    when (val restored = files.restore(checkout.imported.libraries, places.model(structure))) {
                        is Refinement.Refined -> {
                            val refresh = refreshRecreatedLibraries(restored.value.asSequence())
                            observe("libraries=RESTORED files=${restored.value.size} refresh=$refresh")
                            ManagedImportReuse.CURRENT
                        }
                        is Refinement.Rejected -> {
                            observe("libraries=UNFIT failure=${restored.failure}")
                            ManagedImportReuse.ARCHIVED_LIBRARIES_UNFIT
                        }
                    }
            }
    }

/** After one comparison the model belongs to this checkout, and only the usual inputs decide about it. */
internal fun adoptArchivedModel(project: Project) {
    when (val origin = modelOrigin(project)) {
        ModelOrigin.Local -> Unit
        is ModelOrigin.Archive ->
            when (val checkout = origin.checkout) {
                CheckoutEvidence.Unknown -> Unit
                is CheckoutEvidence.Known -> {
                    val saved = PropertiesComponent.getInstance(project)
                    saved.setValue(SavedGradleImport.CHECKOUT, Json.encodeToString<CheckoutEvidence>(checkout))
                    saved.setValue(SavedGradleImport.ARCHIVED, null)
                    observe("archive=ADOPTED")
                }
            }
    }
}

private fun observe(event: String) =
    Logger.getInstance(ImportedCheckout::class.java).info("kast_managed_import_checkout $event")
