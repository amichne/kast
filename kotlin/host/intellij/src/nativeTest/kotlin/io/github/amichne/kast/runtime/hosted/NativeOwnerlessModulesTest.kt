package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.externalSystem.ExternalSystemModulePropertyManager
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.testFramework.runInEdtAndWait
import io.github.amichne.kast.runtime.hosted.lifecycle.removeOwnerlessModules
import io.github.amichne.kast.runtime.hosted.workspace.IntellijWorkspaceRefreshPort
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/** The IDE restores a module of a crashed Host as a name alone, when its file is gone and the module list is not. */
class NativeOwnerlessModulesTest : NativeSmartModeFixtureTest() {
    override fun setUpModule() = Unit

    fun testOnlyAModuleWithoutGradleProjectAndContentRootIsRemoved() = runBlocking {
        runInEdtAndWait {
            val _ = newModule("restored-name")
            linkToGradle(newModule("gradle-without-content"))
            ModuleRootModificationUtil.addContentRoot(newModule("content-without-gradle"), directory("content"))
        }

        runInEdtAndWait { removeOwnerlessModules(project) }

        val remaining = readAction { ModuleManager.getInstance(project).modules.map(Module::getName) }
        assertEquals(setOf("gradle-without-content", "content-without-gradle"), remaining.toSet())
    }

    private fun newModule(name: String): Module =
        WriteAction.compute<Module, RuntimeException> {
            val file = Path.of(checkNotNull(project.basePath), "$name.iml")
            ModuleManager.getInstance(project).newModule(file, JavaModuleType.getModuleType().id)
        }

    private fun linkToGradle(module: Module) {
        val gradle = IntellijWorkspaceRefreshPort.GRADLE
        val path = directory(module.name)
        val type = JavaModuleType.getModuleType().id
        ExternalSystemModulePropertyManager.getInstance(module)
            .setExternalOptions(
                gradle,
                ModuleData(module.name, gradle, type, module.name, path, path),
                ProjectData(gradle, module.name, path, path),
            )
    }

    private fun directory(name: String): String =
        Files.createDirectories(Path.of(checkNotNull(project.basePath), name)).toRealPath().toString()
}
