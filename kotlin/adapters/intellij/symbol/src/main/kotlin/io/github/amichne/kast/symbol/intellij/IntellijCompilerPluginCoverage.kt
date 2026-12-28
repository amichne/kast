package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.psi.PsiElement
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.call
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.fir.extensions.KotlinBundledFirCompilerPluginProvider

internal enum class CompilerPluginCoverage {
    /** The IDE applies each compiler plugin that the build gives to the module. */
    APPLIED,
    NOT_APPLIED,
}

/**
 * Whether the read sees the same compiler plugins as the build. K2 in the IDE replaces each plugin of the module with
 * the bundled one and drops a plugin that has no bundled replacement. A dropped plugin can open a class, and no read
 * shows that. The answer stays valid for one bound read authority, because a new model gives a new authority.
 */
internal class IntellijCompilerPluginCoverage(
    private val observation: IntellijReadObservation = IntellijReadObservation.None
) {
    private val modules = ConcurrentHashMap<Module, CompilerPluginCoverage>()

    /** A compiled declaration has no module; its modality is already the result of its own build. */
    fun of(declaration: PsiElement): CompilerPluginCoverage {
        val module =
            observation.call(IntellijReadCall.MODULE_FOR_ELEMENT) {
                ModuleUtilCore.findModuleForPsiElement(declaration)
            }
        return if (module == null) CompilerPluginCoverage.APPLIED else modules.computeIfAbsent(module, ::read)
    }

    private fun read(module: Module): CompilerPluginCoverage {
        val arguments =
            observation
                .call(IntellijReadCall.KOTLIN_FACET) { KotlinFacet.get(module) }
                ?.configuration
                ?.settings
                ?.mergedCompilerArguments
        val dropped =
            arguments?.pluginClasspaths.orEmpty().any { raw ->
                val jar = module.moduleNioFile.fileSystem.getPath(raw)
                KotlinBundledFirCompilerPluginProvider.provideBundledPluginJar(module.project, jar) == null &&
                    jar.canRegisterPlugin()
            }
        return if (dropped) CompilerPluginCoverage.NOT_APPLIED else CompilerPluginCoverage.APPLIED
    }
}

/** A library beside a plugin has no registrar entry. An archive that cannot be read could hold one. */
private fun Path.canRegisterPlugin(): Boolean =
    try {
        ZipFile(toFile()).use { archive -> REGISTRARS.any { archive.getEntry(it) != null } }
    } catch (_: IOException) {
        true
    }

private val REGISTRARS =
    listOf("CompilerPluginRegistrar", "ComponentRegistrar").map {
        "META-INF/services/org.jetbrains.kotlin.compiler.plugin.$it"
    }
