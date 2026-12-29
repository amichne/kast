package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryObserver
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryPresence
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectSourceMembership
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.call
import java.nio.file.Path

internal sealed interface IntellijVirtualFilePath {
    @ConsistentCopyVisibility data class Absolute internal constructor(val value: Path) : IntellijVirtualFilePath

    data object Relative : IntellijVirtualFilePath

    data object Unavailable : IntellijVirtualFilePath

    companion object {
        /**
         * Proof transition: Path to IntellijVirtualFilePath.
         *
         * Establishes an absolute normalized native path or returns a closed relative-path state. Raw [Path] extraction
         * is permitted only inside the request-local native search-scope boundary.
         */
        fun classify(path: Path): IntellijVirtualFilePath =
            if (path.isAbsolute) {
                Absolute(path.normalize())
            } else {
                Relative
            }
    }
}

internal enum class IntellijLibraryMembership {
    LIBRARY,
    NOT_LIBRARY,
}

internal sealed interface IntellijSearchScopeCompilation {
    data class Compiled(val capability: CompiledIntellijSearchScope) : IntellijSearchScopeCompilation

    data class Rejected(val failures: Set<IntellijSearchScopeFailure>) : IntellijSearchScopeCompilation
}

internal enum class IntellijScopePopulation {
    MODEL_OWNED,
    KNOWN_EMPTY,
}

/**
 * Request-local proof that the native scope was compiled from the same lease and detached model policy before a PSI or
 * index query started.
 */
internal class CompiledIntellijSearchScope
internal constructor(
    val lease: SemanticReadAuthority,
    val scope: SymbolSearchScope,
    val sourceRoots: List<ModelOwnedSourceRoot>,
    internal val nativeScope: GlobalSearchScope,
    val ownershipRoots: List<ModelOwnedSourceRoot> = sourceRoots,
    val population: IntellijScopePopulation = IntellijScopePopulation.MODEL_OWNED,
    internal val observation: IntellijReadObservation = IntellijReadObservation.None,
)

internal class IntellijSearchScopeCompiler(
    private val constraints: SymbolDiscoveryConstraints = SymbolDiscoveryConstraints.None,
    private val sourceRootAdmission: (Path) -> Boolean = { true },
    private val observation: IntellijReadObservation = IntellijReadObservation.None,
    private val directoryObserver: SymbolDiscoveryDirectoryObserver = DiskDirectoryObserver,
    private val fileAdmission: (Path) -> Boolean = { true },
) {
    /** Compiles the native scope from the exact lease, imported ownership, and source policy. */
    fun compile(
        project: Project,
        request: SymbolSearchScopeRequest,
        modelCompilation: WorkspaceSearchScopeModelCompilation,
    ): IntellijSearchScopeCompilation =
        observation.call(IntellijReadCall.DISCOVERY_SCOPE_COMPILE) {
            compile(
                request = request,
                modelCompilation = modelCompilation,
                baseScope = GlobalSearchScope.allScope(project),
                nativePath = ::nativePath,
                sourceMembership = { file ->
                    IntellijProjectSourceMembership.contains(project, file)
                },
                libraryMembership = { file ->
                    if (IntellijProjectSourceMembership.isCompiledLibraryFile(project, file)) {
                        IntellijLibraryMembership.LIBRARY
                    } else {
                        IntellijLibraryMembership.NOT_LIBRARY
                    }
                },
            )
        }

    /**
     * Proof transition equivalent to [compile], with the request-local native base scope, path extractor, and IntelliJ
     * library classifier supplied explicitly for isolated adapter proof. Expected failures remain
     * [IntellijSearchScopeFailure], and live values must not cross the query callback boundary.
     */
    internal fun compile(
        request: SymbolSearchScopeRequest,
        modelCompilation: WorkspaceSearchScopeModelCompilation,
        baseScope: GlobalSearchScope,
        nativePath: (VirtualFile) -> IntellijVirtualFilePath,
        libraryMembership: (VirtualFile) -> IntellijLibraryMembership,
        sourceMembership: (VirtualFile) -> Boolean = { true },
    ): IntellijSearchScopeCompilation {
        val model =
            when (modelCompilation) {
                is WorkspaceSearchScopeModelCompilation.Compiled -> modelCompilation.model
                is WorkspaceSearchScopeModelCompilation.Rejected ->
                    return rejected(IntellijSearchScopeFailure.ProjectModelRejected(modelCompilation.failures))
            }
        if (model.workspaceRoot != request.lease.workspaceRoot) {
            return rejected(IntellijSearchScopeFailure.LeaseRootMismatch)
        }

        val ownedRoots = request.scope.ownedRoots(model.sourceRoots, observation)
        if (ownedRoots.isEmpty()) {
            val failure =
                if (request.scope is SymbolSearchScope.ExactFile) {
                    IntellijSearchScopeFailure.TargetProvenanceUnknown
                } else {
                    IntellijSearchScopeFailure.OwnerNotInModel
                }
            return rejected(failure)
        }
        if (request.scope is SymbolSearchScope.ExactFile && ownedRoots.size != 1) {
            return rejected(IntellijSearchScopeFailure.TargetOwnershipAmbiguous)
        }

        val policyRoots = ownedRoots.filter { root ->
            observation.count(IntellijReadCounter.DISCOVERY_MODEL_ROOT_ENTRIES)
            request.scope.sourceKinds.includes(root.sourceKind) &&
                request.scope.generatedSources.includes(root.provenance)
        }
        if (policyRoots.isEmpty()) {
            return rejected(IntellijSearchScopeFailure.NoReadableSourceRoots)
        }
        val constrainedRoots =
            when (val selected = constraints.sourceSets) {
                SymbolDiscoverySourceSets.All -> policyRoots
                is SymbolDiscoverySourceSets.Exact -> {
                    if (
                        ownedRoots.none {
                            observation.count(IntellijReadCounter.DISCOVERY_MODEL_ROOT_ENTRIES)
                            it.sourceSet in selected.values
                        }
                    ) {
                        // An empty answer for names the model does not own would be vacuous, not proven.
                        return rejected(IntellijSearchScopeFailure.SourceSetsNotInModel)
                    }
                    policyRoots.filter {
                        observation.count(IntellijReadCounter.DISCOVERY_MODEL_ROOT_ENTRIES)
                        it.sourceSet in selected.values
                    }
                }
            }
        if (constrainedRoots.isEmpty()) {
            return rejected(IntellijSearchScopeFailure.NoReadableSourceRoots)
        }
        val directory = constraints.directory
        if (directory != null) {
            when (directory.presence(request.lease.workspaceRoot, directoryObserver)) {
                SymbolDiscoveryDirectoryPresence.PRESENT -> Unit
                // A path that does not exist is a request to correct, wherever it would lie among the roots.
                SymbolDiscoveryDirectoryPresence.ABSENT -> return rejected(IntellijSearchScopeFailure.DirectoryAbsent)
            }
        }
        if (directory != null && !directory.meetsAnyRoot(request.lease.workspaceRoot, constrainedRoots)) {
            // Only a directory that meets no imported root proves that no source lies there; one that meets roots
            // this scope leaves out says nothing about those roots.
            return rejected(
                if (directory.meetsAnyRoot(request.lease.workspaceRoot, model.sourceRoots)) {
                    IntellijSearchScopeFailure.DirectoryInExcludedSourceRoots
                } else {
                    IntellijSearchScopeFailure.DirectoryOutsideSourceRoots
                }
            )
        }
        // Imported ownership includes Gradle's absent conventional source directories. Retain
        // that ownership, but only seed discovery with roots admitted by the captured IDE model. A root that holds
        // source but was never imported is rejected before this compilation, by SourceRootCoveragePort.
        val readableRoots =
            observation.call(IntellijReadCall.DISCOVERY_SCOPE_ROOT_ADMISSION) {
                constrainedRoots.filter {
                    observation.count(IntellijReadCounter.DISCOVERY_MODEL_ROOT_ENTRIES)
                    observation.count(IntellijReadCounter.DISCOVERY_ROOT_PATH_CONVERSIONS)
                    sourceRootAdmission(Path.of(it.sourceRoot.value))
                }
            }
        if (readableRoots.isEmpty() && request.scope.libraryPolicy() == SymbolLibraryPolicy.EXCLUDE) {
            observation.count(IntellijReadCounter.SCOPE_KNOWN_EMPTY)
            return IntellijSearchScopeCompilation.Compiled(
                CompiledIntellijSearchScope(
                    lease = request.lease,
                    scope = request.scope,
                    sourceRoots = emptyList(),
                    ownershipRoots = model.sourceRoots,
                    nativeScope = GlobalSearchScope.EMPTY_SCOPE,
                    population = IntellijScopePopulation.KNOWN_EMPTY,
                )
            )
        }

        val pathPolicy =
            when (val scope = request.scope) {
                is SymbolSearchScope.ExactFile -> IntellijModelPathPolicy.ExactFile(Path.of(scope.file.value))
                else ->
                    IntellijModelPathPolicy.SourceRoots(
                        readableRoots.map { it.observedPath(observation) }.distinct().sortedBy(Path::toString),
                        model.sourceRoots.map { it.observedPath(observation) }.distinct(),
                    )
            }
        val directoryMembership = directoryMembership(request.lease.workspaceRoot, constraints, observation)
        val libraryPolicy = request.scope.libraryPolicy()
        return IntellijSearchScopeCompilation.Compiled(
            CompiledIntellijSearchScope(
                lease = request.lease,
                scope = request.scope,
                sourceRoots = readableRoots,
                observation = observation,
                ownershipRoots = model.sourceRoots,
                nativeScope =
                    ModelOwnedGlobalSearchScope(
                        baseScope = baseScope,
                        pathPolicy = pathPolicy,
                        libraryPolicy = libraryPolicy,
                        nativePath = nativePath,
                        libraryMembership = libraryMembership,
                        sourceMembership = sourceMembership,
                        observation = observation,
                        directoryMembership = directoryMembership,
                        fileAdmission = { path ->
                            observation.call(IntellijReadCall.DISCOVERY_SCOPE_DETACHED_ADMISSION) {
                                fileAdmission(path)
                            }
                        },
                    ),
            )
        )
    }

    private fun rejected(failure: IntellijSearchScopeFailure): IntellijSearchScopeCompilation.Rejected {
        observation.count(failure.counter())
        return IntellijSearchScopeCompilation.Rejected(setOf(failure))
    }
}

/** The roots of [roots] that this scope's owner selects, before any source kind or provenance policy. */
internal fun SymbolSearchScope.ownedRoots(
    roots: List<ModelOwnedSourceRoot>,
    observation: IntellijReadObservation,
): List<ModelOwnedSourceRoot> =
    when (this) {
        is SymbolSearchScope.ExactFile -> {
            val path = Path.of(file.value)
            val candidates = roots.filter { path.startsWith(it.observedPath(observation)) }
            val mostSpecificDepth = candidates.maxOfOrNull { it.observedPath(observation).nameCount }
            candidates.filter { it.observedPath(observation).nameCount == mostSpecificDepth }
        }
        is SymbolSearchScope.Module ->
            roots.filter {
                observation.count(IntellijReadCounter.DISCOVERY_MODEL_ROOT_ENTRIES)
                it.module == module
            }
        is SymbolSearchScope.SourceSet ->
            roots.filter {
                observation.count(IntellijReadCounter.DISCOVERY_MODEL_ROOT_ENTRIES)
                it.project == project && it.sourceSet == sourceSet
            }
        is SymbolSearchScope.GradleProject ->
            roots.filter {
                observation.count(IntellijReadCounter.DISCOVERY_MODEL_ROOT_ENTRIES)
                it.project == project
            }
        is SymbolSearchScope.Workspace -> roots
    }

private fun ModelOwnedSourceRoot.observedPath(observation: IntellijReadObservation): Path {
    observation.count(IntellijReadCounter.DISCOVERY_MODEL_ROOT_ENTRIES)
    observation.count(IntellijReadCounter.DISCOVERY_ROOT_PATH_CONVERSIONS)
    return Path.of(sourceRoot.value)
}

internal fun SymbolSourceKindPolicy.includes(kind: WorkspaceSourceRootKind): Boolean =
    when (this) {
        SymbolSourceKindPolicy.PRODUCTION_ONLY -> kind == WorkspaceSourceRootKind.PRODUCTION
        SymbolSourceKindPolicy.TEST_ONLY -> kind == WorkspaceSourceRootKind.TEST
        SymbolSourceKindPolicy.PRODUCTION_AND_TEST ->
            kind == WorkspaceSourceRootKind.PRODUCTION || kind == WorkspaceSourceRootKind.TEST
    }

internal fun SymbolGeneratedSourcePolicy.includes(provenance: WorkspaceSourceRootProvenance): Boolean =
    when (this) {
        SymbolGeneratedSourcePolicy.EXCLUDE -> provenance == WorkspaceSourceRootProvenance.AUTHORED
        SymbolGeneratedSourcePolicy.INCLUDE -> true
    }

internal fun SymbolSearchScope.libraryPolicy(): SymbolLibraryPolicy =
    when (this) {
        is SymbolSearchScope.Workspace -> libraries
        is SymbolSearchScope.ExactFile,
        is SymbolSearchScope.GradleProject,
        is SymbolSearchScope.Module,
        is SymbolSearchScope.SourceSet -> SymbolLibraryPolicy.EXCLUDE
    }

/**
 * Proof transition: VirtualFile to IntellijVirtualFilePath.
 *
 * Establishes an absolute normalized NIO path or returns the closed [IntellijVirtualFilePath.Unavailable] state. The
 * live [VirtualFile] and raw [Path] stay inside the native scope boundary. The file system answers, because
 * [VirtualFile.toNioPath] throws for a file in an archive, and an index can offer a scope each file of each library.
 */
internal fun nativePath(file: VirtualFile): IntellijVirtualFilePath =
    when (val path = file.fileSystem.getNioPath(file)) {
        null -> IntellijVirtualFilePath.Unavailable
        else -> IntellijVirtualFilePath.classify(path)
    }

/**
 * The path that can make [file] a file of the workspace. A class file of a library has none, also when the archive or
 * the directory of the library is below the workspace root.
 */
internal fun declarationPath(project: Project, file: VirtualFile): Path? =
    if (IntellijProjectSourceMembership.isCompiledLibraryFile(project, file)) null
    else
        when (val path = nativePath(file)) {
            is IntellijVirtualFilePath.Absolute -> path.value
            IntellijVirtualFilePath.Relative,
            IntellijVirtualFilePath.Unavailable -> null
        }
