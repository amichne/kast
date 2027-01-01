package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ModuleSdkData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.workspace.PrivateGradleJvmDeclaration
import io.github.amichne.kast.runtime.hosted.workspace.privateGradleJvmDeclaration
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.IntellijModuleJdkBindings
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkBinding
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkFailure
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkObservation
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkSource
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkStage
import io.github.amichne.kast.workspace.intellij.read.classifyModuleJdk
import java.nio.file.FileSystem
import java.nio.file.InvalidPathException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.gradle.model.ExternalSourceSet
import org.jetbrains.plugins.gradle.model.data.GradleSourceSetData
import org.jetbrains.plugins.gradle.service.project.GradleModuleDataIndex
import org.jetbrains.plugins.gradle.service.project.data.ExternalProjectDataCache

/** Facts from the IDE module and the corresponding source set of the previously verified Gradle model. */
internal class SavedModuleToolchain(
    val declared: String,
    private val node: DataNode<out ModuleData>,
    private val sources: Collection<ExternalSourceSet>,
) {
    fun mismatch(name: String, home: String): ToolchainFailure? {
        val sdk = ExternalSystemApiUtil.getChildren(node, ModuleSdkData.KEY).singleOrNull()
        if (node.key != GradleSourceSetData.KEY || declared != name || sdk?.data?.sdkName != name)
            return ToolchainFailure.SDK_MISMATCH
        if (sources.isEmpty() || sources.any { it.javaToolchainHome?.path != home })
            return ToolchainFailure.HOME_MISMATCH
        return null
    }
}

internal enum class ToolchainFailure {
    NO_DECLARATION,
    MODEL_UNAVAILABLE,
    SDK_MISMATCH,
    HOME_MISMATCH,
    INVALID_HOME,
    REGISTRATION_CONFLICT,
}

/**
 * A new private profile has no toolchain SDKs. A missing name cannot select a JDK. Only the current checkout's explicit
 * Gradle home is eligible, and every affected module must agree on that home and its imported name.
 */
internal class ManagedGradleToolchain private constructor(val name: String, val home: String) {
    companion object {
        fun admit(
            declaration: PrivateGradleJvmDeclaration,
            modules: List<SavedModuleToolchain>,
            fileSystem: FileSystem,
        ): Refinement<ManagedGradleToolchain, ToolchainFailure> {
            val home =
                when (declaration) {
                    is PrivateGradleJvmDeclaration.GradleProperty -> declaration.home
                    is PrivateGradleJvmDeclaration.LocalProperty -> declaration.home
                    PrivateGradleJvmDeclaration.Unspecified ->
                        return Refinement.Rejected(ToolchainFailure.NO_DECLARATION)
                }
            if (!absoluteHome(home, fileSystem)) return Refinement.Rejected(ToolchainFailure.INVALID_HOME)
            if (modules.isEmpty()) return Refinement.Rejected(ToolchainFailure.MODEL_UNAVAILABLE)
            val name = modules.first().declared
            if (name.isBlank()) return Refinement.Rejected(ToolchainFailure.SDK_MISMATCH)
            val mismatch = modules.firstNotNullOfOrNull { it.mismatch(name, home) }
            if (mismatch != null) return Refinement.Rejected(mismatch)
            return Refinement.Refined(ManagedGradleToolchain(name, home))
        }

        private fun absoluteHome(home: String, fileSystem: FileSystem): Boolean =
            try {
                val path = fileSystem.getPath(home)
                path.isAbsolute && path == path.normalize()
            } catch (_: InvalidPathException) {
                false
            }
    }

    /** Never replace a registration or create an alias for an existing home. Only the private SDK table changes. */
    fun register(): Refinement<Unit, ToolchainFailure> {
        val java = JavaSdk.getInstance()
        val table = ProjectJdkTable.getInstance()
        if (table.findJdk(name) != null || table.allJdks.any { it.homePath == home })
            return Refinement.Rejected(ToolchainFailure.REGISTRATION_CONFLICT)
        if (!java.isValidSdkHome(home)) return Refinement.Rejected(ToolchainFailure.INVALID_HOME)
        if (java.suggestSdkName(null, home) != name) return Refinement.Rejected(ToolchainFailure.SDK_MISMATCH)
        val sdk = java.createJdk(name, home, false)
        WriteAction.run<RuntimeException> { table.addJdk(sdk) }
        return Refinement.Refined(Unit)
    }
}

private fun savedToolchain(
    project: Project,
    root: CanonicalWorkspaceRoot,
): Refinement<ManagedGradleToolchain, ToolchainFailure> {
    val cache = ExternalProjectDataCache.getInstance(project)
    val imported = cache.getRootExternalProject(root.value)
    val unavailable = Refinement.Rejected(ToolchainFailure.MODEL_UNAVAILABLE)
    if (imported == null) return unavailable
    val affected = mutableListOf<SavedModuleToolchain>()
    for (module in ModuleManager.getInstance(project).modules) {
        val observation = IntellijModuleJdkBindings.observation(module)
        val binding = classifyModuleJdk(observation)
        if (!binding.unregistered()) continue
        val name = observation.declaredName
        val node = GradleModuleDataIndex.findModuleNode(module)
        if (observation.source != ModuleJdkSource.MODULE || name == null || node == null) return unavailable
        if (node.data.id != ExternalSystemApiUtil.getExternalProjectId(module)) return unavailable
        affected.add(SavedModuleToolchain(name, node, cache.findExternalProject(imported, module).values))
    }
    val fileSystem = ManagedHeadlessHost.current()?.environment?.state?.fileSystem ?: return unavailable
    val workspace = fileSystem.getPath(root.value)
    return ManagedGradleToolchain.admit(privateGradleJvmDeclaration(project, workspace), affected, fileSystem)
}

/** After the import identity, settings and cache have matched, try one exact registration before a full import. */
private suspend fun restoreManagedGradleToolchain(
    project: Project,
    root: CanonicalWorkspaceRoot,
): Refinement<Unit, ToolchainFailure> {
    val result =
        when (val selected = readAction { savedToolchain(project, root) }) {
            is Refinement.Rejected -> selected
            is Refinement.Refined -> withContext(Dispatchers.EDT) { selected.value.register() }
        }
    val log = Logger.getInstance(ManagedGradleToolchain::class.java)
    when (result) {
        is Refinement.Refined -> log.info("kast_gradle_toolchain outcome=REGISTERED")
        is Refinement.Rejected -> log.info("kast_gradle_toolchain outcome=REJECTED failure=${result.failure}")
    }
    return result
}

/** Only an unregistered SDK calls for import. The diagnostic boundary qualifies pre-existing, unrelated failures. */
internal suspend fun moduleJdkReuse(project: Project, root: CanonicalWorkspaceRoot): ManagedImportReuse {
    suspend fun observations() = readAction {
        ModuleManager.getInstance(project).modules.map(IntellijModuleJdkBindings::observation)
    }
    val initial = observations()
    val bindings = initial.map(::classifyModuleJdk)
    if (bindings.none { it.unregistered() }) {
        IntellijModuleJdkBindings.log(ModuleJdkStage.IMPORT_REUSE, bindings)
        return ManagedImportReuse.CURRENT
    }
    if (restoreManagedGradleToolchain(project, root) is Refinement.Rejected) {
        IntellijModuleJdkBindings.log(ModuleJdkStage.IMPORT_REUSE, bindings)
        return ManagedImportReuse.MODULE_JDK_UNRESOLVED
    }
    val current = observations()
    IntellijModuleJdkBindings.log(ModuleJdkStage.IMPORT_REUSE, current.map(::classifyModuleJdk))
    return if (toolchainBindingsRestored(initial, current)) ManagedImportReuse.CURRENT
    else ManagedImportReuse.MODULE_JDK_UNRESOLVED
}

/** Module names in diagnostic records can be clipped. Compare the complete names and classpaths from the IDE. */
internal fun toolchainBindingsRestored(
    initial: List<ModuleJdkObservation>,
    current: List<ModuleJdkObservation>,
): Boolean {
    val byName = current.associateBy { it.module }
    if (current.any { classifyModuleJdk(it).unregistered() }) return false
    return initial
        .filter { classifyModuleJdk(it).unregistered() }
        .all { original ->
            val now = byName[original.module] ?: return@all false
            if (now.declaredName != original.declaredName) return@all false
            now.source == ModuleJdkSource.MODULE &&
                now.bound?.name == original.declaredName &&
                classifyModuleJdk(now) is ModuleJdkBinding.Resolved
        }
}

private fun ModuleJdkBinding.unregistered(): Boolean =
    when (this) {
        is ModuleJdkBinding.Resolved,
        is ModuleJdkBinding.NotRequired -> false
        is ModuleJdkBinding.Unresolved ->
            when (failure) {
                is ModuleJdkFailure.Unregistered -> true
                ModuleJdkFailure.Undeclared,
                is ModuleJdkFailure.NotJava,
                is ModuleJdkFailure.WithoutClasses -> false
            }
    }
