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
import java.nio.file.Path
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
        val entries = ArrayList<WorkspaceSourceRootBoundary>()
        val ideRoots = ArrayList<IdeCodeSourceRoot>()
        val excludedRoots = linkedSetOf<Path>()
        val unownedGeneratedRoots = ArrayList<UnownedGeneratedIdeRoot>()
        val vacantRoots = ArrayList<WorkspaceSourceRootBoundary>()
        val unreadRoots = ArrayList<WorkspaceSourceRootBoundary>()
        val sourceModels = HashMap<GradleProjectDirectory, GradleProjectSourceModel>()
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
            entries += captured.entries
            ideRoots += captured.ideRoots
            excludedRoots += captured.excludedRoots
            unownedGeneratedRoots += captured.unownedGeneratedRoots
            vacantRoots += captured.vacantRoots
            unreadRoots += captured.unreadRoots
            if (captured.entries.isNotEmpty() || captured.vacantRoots.isNotEmpty())
                sourceModels.merge(admitted.owner.directory, node.sourceModel(), ::maxOf)
        }
        unreadRoots += unreadGradleSourceDirectories(index.selectedProjects(), sourceModels)
        return NamedGradleSourceScope.admit(
            index.root,
            NamedGradleModelObservation.Captured(entries, excludedRoots, unownedGeneratedRoots, vacantRoots, unreadRoots),
            ideRoots,
            observation,
        )
    }

    /** Only the multiplatform import keeps its own source-set data below the module. */
    private fun DataNode<out ModuleData>?.sourceModel(): GradleProjectSourceModel =
        if (this == null || ExternalSystemApiUtil.getChildren(this, KotlinSourceSetData.KEY).isEmpty())
            GradleProjectSourceModel.WHOLE
        else GradleProjectSourceModel.MULTIPLATFORM

    private fun rejected(failure: NamedGradleSourceScopeFailure) = Refinement.Rejected(failure)
}
