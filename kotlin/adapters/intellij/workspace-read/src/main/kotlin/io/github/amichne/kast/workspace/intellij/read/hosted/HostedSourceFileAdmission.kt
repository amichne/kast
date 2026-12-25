package io.github.amichne.kast.workspace.intellij.read.hosted

import com.intellij.openapi.project.Project
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijSemanticSourceFileAdmission
import io.github.amichne.kast.workspace.intellij.read.NamedGradleSourceScope
import io.github.amichne.kast.workspace.intellij.read.UnreadSourceFiles
import io.github.amichne.kast.workspace.intellij.read.UnreadSources
import java.nio.file.Path

/** The files of one captured source scope, for one read. */
internal class HostedSourceFileAdmission(
    project: Project,
    private val sourceScope: NamedGradleSourceScope,
    private val observation: IntellijReadObservation,
) : IntellijSemanticSourceFileAdmission {
    private val unread =
        UnreadSources(sourceScope.unreadRoots, sourceScope.model.sourceRoots) {
            UnreadSourceFiles.inOtherLanguages(project)
        }

    override fun admits(
        path: Path,
        sourceSets: SymbolDiscoverySourceSets,
        generatedSources: SymbolGeneratedSourcePolicy,
    ): Boolean =
        sourceScope.contains(
            file = path,
            sourceSets = sourceSets,
            observation = observation,
            generatedSources = generatedSources,
        )

    override fun excludes(path: Path): Boolean = sourceScope.excludes(path)

    override fun unread(): UnreadSources = unread
}
