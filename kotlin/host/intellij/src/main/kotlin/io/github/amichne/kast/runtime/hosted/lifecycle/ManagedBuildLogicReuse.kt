package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.distribution.contract.gradle.SavedGradleImport
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.workspace.BuildLogicFailure
import io.github.amichne.kast.runtime.hosted.workspace.BuildLogicReading
import io.github.amichne.kast.runtime.hosted.workspace.BuildLogicSettings
import io.github.amichne.kast.runtime.hosted.workspace.ImportedBuildLogic
import io.github.amichne.kast.runtime.hosted.workspace.ObservedReads
import io.github.amichne.kast.runtime.hosted.workspace.PlacesAfterImport
import io.github.amichne.kast.runtime.hosted.workspace.RefreshSessionRoots
import io.github.amichne.kast.runtime.hosted.workspace.loadCoveredChildren
import io.github.amichne.kast.runtime.hosted.workspace.refreshModelInputs
import io.github.amichne.kast.runtime.hosted.workspace.watchedBuildSettings
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/** What was on the disk at [time], before an import. */
internal sealed interface BuildLogicBeforeImport {
    val time: FileTime

    data class Known(override val time: FileTime, val reading: BuildLogicReading) : BuildLogicBeforeImport

    data class Unknown(override val time: FileTime) : BuildLogicBeforeImport
}

/** Reads the disk, so it does not belong on the EDT. */
internal fun buildLogicBeforeImport(project: Project, root: CanonicalWorkspaceRoot): BuildLogicBeforeImport =
    gradleHome(project)
        .let { ImportedBuildLogic.of(project, root, it) ?: ImportedBuildLogic.withoutModel(root, it) }
        .before(FileTime.fromMillis(System.currentTimeMillis()))

internal fun ImportedBuildLogic.before(time: FileTime): BuildLogicBeforeImport =
    when (val found = read()) {
        is Refinement.Rejected -> BuildLogicBeforeImport.Unknown(time)
        is Refinement.Refined -> BuildLogicBeforeImport.Known(time, found.value)
    }

/** What is known about the build logic that an import read. */
internal enum class ImportedBuildLogicEvidence {
    RECORDED,

    /** The import can have read the old or the new content, and the IDE need not report the change. */
    CHANGED_DURING_IMPORT,
    UNKNOWN,
}

/**
 * Records the build logic that the import after [before] read, or that nothing is known about it. An edit that is made
 * and undone during one import looks like a build that writes the same text, so it stays unseen.
 */
internal fun recordImportedBuildLogic(
    project: Project,
    logic: ImportedBuildLogic,
    before: BuildLogicBeforeImport,
    observed: ObservedReads,
): ImportedBuildLogicEvidence {
    // The IDE must know the files before they are read here: it reports only a change of what it knows.
    watch(project, logic, logic.sourceDirectories)
    val saved = PropertiesComponent.getInstance(project)
    return when (val logicRead = logic.read()) {
        is Refinement.Refined -> {
            val imported = before.unchangedIn(logicRead.value, logic, observed)
            saved.setValue(SavedGradleImport.BUILD_LOGIC, logicRead.value.digest.sha256.takeIf { imported })
            if (imported) ImportedBuildLogicEvidence.RECORDED
            else ImportedBuildLogicEvidence.CHANGED_DURING_IMPORT.also { observe("import=$it") }
        }
        is Refinement.Rejected -> {
            observe("import=UNKNOWN failure=${logicRead.failure}")
            saved.setValue(SavedGradleImport.BUILD_LOGIC, null)
            when (logicRead.failure) {
                BuildLogicFailure.CHANGED_DURING_READ -> ImportedBuildLogicEvidence.CHANGED_DURING_IMPORT
                BuildLogicFailure.UNREADABLE -> ImportedBuildLogicEvidence.UNKNOWN
            }
        }
    }
}

private fun BuildLogicBeforeImport.unchangedIn(
    after: BuildLogicReading,
    logic: ImportedBuildLogic,
    observed: ObservedReads,
): Boolean {
    // A build can write these files itself while Gradle configures it, mostly with the same text.
    val same =
        when (this) {
            is BuildLogicBeforeImport.Known -> after.digest == reading.digest
            is BuildLogicBeforeImport.Unknown -> false
        }
    val untouched =
        when (this) {
            is BuildLogicBeforeImport.Known -> after.lastChange < time && !logic.lostOne(reading.files)
            is BuildLogicBeforeImport.Unknown -> after.lastChange < time
        }
    return when (logic.afterImport(observed)) {
        PlacesAfterImport.AS_FOUND -> same || untouched
        PlacesAfterImport.VARIED -> same
        PlacesAfterImport.OTHER -> false
    }
}

/** The model is current only when the build logic on the disk is the one that its import read. */
internal fun buildLogicReuse(project: Project, logic: ImportedBuildLogic): ManagedImportReuse =
    when (val current = logic.read()) {
        is Refinement.Refined ->
            if (
                current.value.digest.sha256 ==
                    PropertiesComponent.getInstance(project).getValue(SavedGradleImport.BUILD_LOGIC)
            )
                ManagedImportReuse.CURRENT
            else ManagedImportReuse.BUILD_LOGIC_CHANGED
        is Refinement.Rejected -> {
            observe("comparison=UNKNOWN failure=${current.failure}")
            ManagedImportReuse.BUILD_LOGIC_CHANGED
        }
    }

/** Loads the build logic that the refresh of the sources does not reach, so that the IDE reports its next change. */
internal fun watchBuildLogic(project: Project, root: CanonicalWorkspaceRoot, gradleHome: Path) {
    ImportedBuildLogic.of(project, root, gradleHome)?.let { watch(project, it, sources = emptySet()) }
}

private fun watch(project: Project, logic: ImportedBuildLogic, sources: Set<Path>) {
    val settings =
        when (val found = logic.settings()) {
            is Refinement.Refined -> found.value
            is Refinement.Rejected -> {
                observe("watch=UNKNOWN failure=${found.failure}")
                BuildLogicSettings()
            }
        }
    // A directory that is absent now, such as `init.d`, is not among those that the look at the disk found.
    val directories = settings.directories + logic.settingsDirectories
    project.watchedBuildSettings = settings.copy(directories = directories)
    // The IDE does not know a directory that was created while no Host ran, until a refresh reaches it.
    refreshModelInputs(directories)
    // It reports a new file only in a directory whose children it knows.
    val find = LocalFileSystem.getInstance()::findFileByNioFile
    loadCoveredChildren(RefreshSessionRoots(recursive = false, directories.mapNotNull(find)))
    loadCoveredChildren(RefreshSessionRoots(recursive = true, sources.mapNotNull(find)))
    refreshModelInputs(directories + settings.files)
}

private fun observe(event: String) =
    Logger.getInstance(ImportedBuildLogic::class.java).info("kast_managed_import_build_logic $event")
