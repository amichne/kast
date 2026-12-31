package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.compilingModules
import org.jetbrains.kotlin.idea.facet.KotlinFacet

/**
 * Where a call of [subject] can be in a search over [searched]: in a searched module that sees a module of the subject.
 * Without a known module graph, every searched file stays possible.
 */
internal fun IntellijReadObservation.conventionSiteScope(
    project: Project,
    subject: PsiElement,
    searched: CompiledRelationScope,
): GlobalSearchScope =
    when (val callers = subjectCallers(project, subject, searched)) {
        SubjectCallers.Unknown -> searched.nativeScope
        is SubjectCallers.Known -> searched.nativeScope.intersectWith(union(callers.modules))
    }

private fun union(modules: Set<Module>): GlobalSearchScope =
    // No searched module can call the subject, so no searched call site exists.
    if (modules.isEmpty()) GlobalSearchScope.EMPTY_SCOPE
    else GlobalSearchScope.union(modules.map(GlobalSearchScope::moduleScope))

/** The searched modules that can call one subject. */
private sealed interface SubjectCallers {
    /** Each searched module that sees a module that compiles the subject, directly or not. */
    data class Known(val modules: Set<Module>) : SubjectCallers

    /** The subject is compiled, or a module name on the way does not name exactly one live module. */
    data object Unknown : SubjectCallers
}

private fun IntellijReadObservation.subjectCallers(
    project: Project,
    subject: PsiElement,
    searched: CompiledRelationScope,
): SubjectCallers {
    val owners = call(IntellijReadCall.MODULE_FOR_ELEMENT) { subject.compilingModules() }
    if (owners.isEmpty() || owners.any(Module::isDisposed)) return SubjectCallers.Unknown
    val graph = ModuleVisibility(this, project)
    val callers = linkedSetOf<Module>()
    for (name in searched.sourceRoots.mapTo(linkedSetOf()) { it.module.value }) {
        when (val closure = graph.closure(name)) {
            ModuleClosure.Unmatched -> return SubjectCallers.Unknown
            is ModuleClosure.Known -> if (owners.any(closure.modules::contains)) callers += closure.start
        }
    }
    return SubjectCallers.Known(callers)
}

/** One module and every module that it sees, directly or not. */
private sealed interface ModuleClosure {
    /** [modules] holds [start] itself. */
    data class Known(val start: Module, val modules: Set<Module>) : ModuleClosure

    /** A module name on the way does not name exactly one live module. */
    data object Unmatched : ModuleClosure
}

/** Live modules by name and the modules that each one sees. Every read of one request goes through one instance. */
private class ModuleVisibility(private val observation: IntellijReadObservation, project: Project) {
    private val byName =
        observation
            .call(IntellijReadCall.MODULE_INVENTORY) { ModuleManager.getInstance(project).modules }
            .groupBy(Module::getName)
    private val visible = mutableMapOf<Module, ModuleClosure>()

    fun closure(name: String): ModuleClosure {
        val start = live(name) ?: return ModuleClosure.Unmatched
        val reached = linkedSetOf<Module>()
        val pending = ArrayDeque(listOf(start))
        while (pending.isNotEmpty()) {
            val module = pending.removeFirst()
            if (!reached.add(module)) continue
            when (val direct = visible.getOrPut(module) { direct(module) }) {
                ModuleClosure.Unmatched -> return direct
                is ModuleClosure.Known -> pending += direct.modules
            }
        }
        return ModuleClosure.Known(start, reached)
    }

    private fun live(name: String): Module? = byName[name]?.singleOrNull()?.takeUnless(Module::isDisposed)

    private fun direct(module: Module): ModuleClosure {
        val entries =
            observation.call(IntellijReadCall.MODULE_DEPENDENCIES) {
                ModuleRootManager.getInstance(module).getDependencies(true).toSet()
            }
        // A Kotlin facet can make more modules visible than the order entries name.
        val settings =
            observation.call(IntellijReadCall.KOTLIN_FACET) { KotlinFacet.get(module) }?.configuration?.settings
        val named = settings?.let {
            it.additionalVisibleModuleNames + it.dependsOnModuleNames + it.implementedModuleNames
        }
        val facets = named.orEmpty().map { live(it) ?: return ModuleClosure.Unmatched }
        return ModuleClosure.Known(module, entries + facets)
    }
}
