package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.ExternalSystemModulePropertyManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock

/**
 * The modules that have neither a Gradle project nor a content root.
 *
 * An import that drops a module moves its file away at once, but the IDE saves the list of modules later. After a crash
 * between the two, the list names a module that has no file, and the IDE restores the name alone. The Gradle import
 * neither recognizes nor removes such a module. It adds a second one with a longer name, and the first one makes the
 * source model inadmissible in every later Host.
 */
@RequiresReadLock
private fun ownerlessModules(project: Project): List<Module> =
    ModuleManager.getInstance(project).modules.filter { module ->
        ExternalSystemModulePropertyManager.getInstance(module).getExternalSystemId() == null &&
            ModuleRootManager.getInstance(module).contentRootUrls.isEmpty()
    }

/**
 * Gives the next import the names of the modules that a crash left behind. Only the private project store of a managed
 * Host permits this: all of its modules come from Gradle, while a visible IDE can hold an empty module of the user.
 */
@RequiresEdt
internal fun removeModulesLeftByACrash(project: Project) {
    if (ManagedHeadlessHost.current() != null) removeOwnerlessModules(project)
}

@RequiresEdt
internal fun removeOwnerlessModules(project: Project) {
    val ownerless = ownerlessModules(project)
    if (ownerless.isEmpty()) return
    val modules = ModuleManager.getInstance(project).getModifiableModel()
    ownerless.forEach(modules::disposeModule)
    WriteAction.run<RuntimeException> { modules.commit() }
    Logger.getInstance(IdeLifecycleNative::class.java).info("kast_ownerless_modules removed=${ownerless.size}")
}
