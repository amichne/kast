package io.github.amichne.kast.workspace.intellij.read.hosted

import com.intellij.openapi.project.Project
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijSemanticSourceFileAdmission
import io.github.amichne.kast.workspace.intellij.read.NamedGradleSourceScope
import io.github.amichne.kast.workspace.intellij.read.UnreadSourceFiles
import io.github.amichne.kast.workspace.intellij.read.UnreadSources
import java.nio.file.Path

/** The source file admission of each read of one endpoint. */
internal class HostedSourceFileAdmissions(project: Project) {
    private val otherLanguages = HostedOtherLanguageSources { UnreadSourceFiles.inOtherLanguages(project) }

    fun under(
        authority: SemanticReadAuthority,
        sourceScope: NamedGradleSourceScope,
        observation: IntellijReadObservation,
    ): HostedSourceFileAdmission = HostedSourceFileAdmission(sourceScope, observation, otherLanguages.under(authority))
}

/** The files of one captured source scope, for one read. [otherLanguages] gives the Groovy and Scala files. */
internal class HostedSourceFileAdmission(
    private val sourceScope: NamedGradleSourceScope,
    private val observation: IntellijReadObservation,
    otherLanguages: () -> List<Path>,
) : IntellijSemanticSourceFileAdmission {
    private val unread by lazy {
        val directories = sourceScope.unreadDirectories()
        UnreadSources(
            unreadRoots = directories.roots,
            readRoots = sourceScope.model.sourceRoots,
            absentSubmodules = directories.absentSubmodules,
            otherLanguages = otherLanguages,
        )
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
