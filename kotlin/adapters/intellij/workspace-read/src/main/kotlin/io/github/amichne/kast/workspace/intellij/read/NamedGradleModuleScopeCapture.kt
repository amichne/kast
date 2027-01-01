package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.SourceFolder
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import org.jetbrains.kotlin.idea.gradle.configuration.KotlinSourceSetData
import org.jetbrains.plugins.gradle.model.ExternalSourceSet

/** One selected Gradle-build authority and its bounded module capture. */
internal class NamedGradleModuleScopeCapture(
    private val index: GradleBuildProjectIndex,
    private val observation: IntellijReadObservation = IntellijReadObservation.None,
    private val limits: ReadLimits = ReadLimits.Default,
) {
    fun capture(
        modules: List<Module>,
        sourceSetsFor: (Module) -> Map<String, ExternalSourceSet>,
        sourceFolders: (Module) -> List<SourceFolder> = { module ->
            ModuleRootManager.getInstance(module).contentEntries.flatMap { it.sourceFolders.toList() }
        },
        kotlinSourceSetNode: (Module) -> DataNode<out ModuleData>? = { null },
    ): Refinement<NamedGradleSourceScope, NamedGradleSourceScopeFailure> {
        if (modules.isEmpty()) return rejected(NamedGradleSourceScopeFailure.MODEL_UNAVAILABLE)
        val read = ArrayList<CapturedSelectedGradleModuleRoots>()
        val sourceModels = HashMap<GradleProjectDirectory, GradleProjectSourceModel>()
        val imported = ArrayList<ImportedProjectRoots>()
        for (module in modules) {
            ProgressManager.checkCanceled()
            val admitted =
                when (val admission = AdmittedSelectedBuildModule.admit(module, index, limits)) {
                    is Refinement.Rejected -> return rejected(admission.failure)
                    is Refinement.Refined ->
                        when (val value = admission.value) {
                            SelectedGradleModuleAdmission.ForeignBuild -> {
                                observation.count(IntellijReadCounter.FOREIGN_GRADLE_MODULES)
                                continue
                            }
                            is SelectedGradleModuleAdmission.SelectedBuild -> value.module
                        }
                }
            observation.count(IntellijReadCounter.SELECTED_GRADLE_MODULES)
            val node = kotlinSourceSetNode(module)
            val captured =
                when (
                    val result =
                        LiveSelectedGradleModuleRoots(admitted, observation, limits).capture(
                            sourceSetsFor,
                            sourceFolders,
                        ) {
                            node
                        }
                ) {
                    is Refinement.Rejected -> return result
                    is Refinement.Refined -> result.value
                }
            read += captured
            imported += ImportedProjectRoots.of(admitted.owner, captured)
            if (captured.entries.isNotEmpty() || captured.vacantRoots.isNotEmpty())
                sourceModels.merge(admitted.owner.directory, node.sourceModel(), ::maxOf)
        }
        val projects = index.selectedProjects()
        val unread = projects.unreadDirectories(sourceModels, imported)
        return NamedGradleSourceScope.admit(
            root = index.root,
            observation = read.observed(unread, absentSubmodules(index.root, projects, imported)),
            ideRoots = read.flatMap(CapturedSelectedGradleModuleRoots::ideRoots),
            diagnostics = observation,
        )
    }

    private fun List<CachedGradleProject>.unreadDirectories(
        read: Map<GradleProjectDirectory, GradleProjectSourceModel>,
        imported: List<ImportedProjectRoots>,
    ): List<WorkspaceSourceRootBoundary> =
        declaredGradleSourceDirectories(this) +
            unreadGradleSourceDirectories(this, read) +
            removedTargetDirectories(this, read, imported)

    /** The roots of all selected modules, the directories of [unread], and the submodules of [absent]. */
    private fun List<CapturedSelectedGradleModuleRoots>.observed(
        unread: List<WorkspaceSourceRootBoundary>,
        absent: AbsentSubmodules,
    ): NamedGradleModelObservation =
        NamedGradleModelObservation.Captured(
            roots = flatMap(CapturedSelectedGradleModuleRoots::entries),
            excludedRoots = flatMapTo(linkedSetOf(), CapturedSelectedGradleModuleRoots::excludedRoots),
            unownedGeneratedRoots = flatMap(CapturedSelectedGradleModuleRoots::unownedGeneratedRoots),
            vacantRoots = flatMap(CapturedSelectedGradleModuleRoots::vacantRoots),
            unreadRoots = unread,
            absentSubmodules = absent,
        )

    /** Only the multiplatform import keeps its own source-set data below the module. */
    private fun DataNode<out ModuleData>?.sourceModel(): GradleProjectSourceModel =
        if (this == null || ExternalSystemApiUtil.getChildren(this, KotlinSourceSetData.KEY).isEmpty())
            GradleProjectSourceModel.WHOLE
        else GradleProjectSourceModel.MULTIPLATFORM

    private fun rejected(failure: NamedGradleSourceScopeFailure) = Refinement.Rejected(failure)
}
