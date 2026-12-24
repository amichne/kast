package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.symbol.contract.EvidenceSources
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.symbol.contract.SourceRootCoveragePort
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.workspace.contract.ImportedSourceRoots
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import io.github.amichne.kast.workspace.contract.SourceRootCoverageCheck
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijSemanticSourceFileAdmission
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * The coverage of one request's admitted model, shared by every enumeration of that request. Each distinct scope reads
 * the disk once, outside the read lock, however many declarations a relation or a walk expands. This check is the one
 * owner that may state [ImportedSourceRoots].
 */
class ProjectBoundSourceRootCoverage
internal constructor(
    private val model: WorkspaceSearchScopeModel,
    private val vacantRoots: List<ModelOwnedSourceRoot>,
    private val fileAdmission: IntellijSemanticSourceFileAdmission,
    private val observation: IntellijReadObservation,
    private val observer: (CoroutineContext) -> IntellijUnimportedSourceObserver,
) : SourceRootCoveragePort {
    /** [vacantRoots] are the owned roots outside [model], whose source set had no code folder at import. */
    constructor(
        model: WorkspaceSearchScopeModel,
        vacantRoots: List<ModelOwnedSourceRoot>,
        fileAdmission: IntellijSemanticSourceFileAdmission,
        observation: IntellijReadObservation = IntellijReadObservation.None,
    ) : this(
        model,
        vacantRoots,
        fileAdmission,
        observation,
        { context -> DiskUnimportedSourceObserver(fileAdmission::excludes) { context.ensureActive() } },
    )

    /** Only these select roots or paths; a package or declaration kind never changes which roots a scope reads. */
    private data class SelectedSource(
        val scope: SymbolSearchScope,
        val directory: SymbolDiscoveryDirectoryConstraint?,
        val sourceSets: SymbolDiscoverySourceSets,
    )

    private val covered = ConcurrentHashMap<SelectedSource, SourceRootCoverage>()

    override suspend fun cover(sources: EvidenceSources): SourceRootCoverage {
        val selected = SelectedSource(sources.scope, sources.constraints.directory, sources.constraints.sourceSets)
        covered[selected]?.let {
            return it
        }
        val unadmitted = unadmitted(selected)
        val coverage =
            if (unadmitted.isEmpty()) imported()
            else withContext(Dispatchers.IO) { probe(selected, unadmitted, observer(currentCoroutineContext())) }
        return covered.putIfAbsent(selected, coverage) ?: coverage
    }

    private fun unadmitted(selected: SelectedSource): List<ModelOwnedSourceRoot> {
        val vacant = vacantRoots.toSet()
        return selected.scope
            .ownedRoots(model.sourceRoots + vacantRoots, observation)
            .filter { selected.scope.admits(it) && selected.sourceSets.admits(it) }
            .filter {
                it in vacant ||
                    !fileAdmission.admits(
                        Path.of(it.sourceRoot.value),
                        selected.sourceSets,
                        selected.scope.generatedSources,
                    )
            }
    }

    private fun probe(
        selected: SelectedSource,
        unadmitted: List<ModelOwnedSourceRoot>,
        source: IntellijUnimportedSourceObserver,
    ): SourceRootCoverage {
        val holding =
            source.holdingSource(
                model.workspaceRoot,
                selected.directory,
                unadmitted,
                model.sourceRoots + vacantRoots,
                observation,
            )
        if (holding.isEmpty()) return imported()
        observation.count(IntellijReadCounter.SCOPE_REJECTED_SOURCE_ROOT_NOT_IMPORTED)
        return SourceRootCoverage.NotImported(UnimportedSourceRoots.of(model, holding.first(), holding.drop(1)))
    }
}

/** Each owned root that the selected sources reach is in the imported model, or holds no source that an index lacks. */
@OptIn(SourceRootCoverageCheck::class)
private fun imported(): SourceRootCoverage.Imported = SourceRootCoverage.Imported(ImportedSourceRoots.observed())

private fun SymbolSearchScope.admits(root: ModelOwnedSourceRoot): Boolean =
    sourceKinds.includes(root.sourceKind) && generatedSources.includes(root.provenance)

private fun SymbolDiscoverySourceSets.admits(root: ModelOwnedSourceRoot): Boolean =
    when (this) {
        SymbolDiscoverySourceSets.All -> true
        is SymbolDiscoverySourceSets.Exact -> root.sourceSet in values
    }
