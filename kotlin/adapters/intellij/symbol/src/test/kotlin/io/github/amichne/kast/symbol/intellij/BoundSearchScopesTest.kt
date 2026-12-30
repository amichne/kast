package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectory
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijSemanticSourceFileAdmission
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A query asks for its scope once for each declaration, so the number of declarations must not repeat the work. */
class BoundSearchScopesTest {
    @TempDir lateinit var directory: Path

    private val examined = mutableListOf<Path>()
    private val scopes =
        BoundSearchScopes(
            IntellijSemanticSourceFileAdmission { path, _, _ ->
                examined.add(path)
                true
            },
            IntellijReadObservation.None,
        )

    @Test
    fun `reads of one scope examine the source roots once`() {
        val answers = List(3) { roots(WORKSPACE, everything) }
        assertEquals(List(3) { listOf(main, test) }, answers)
        assertEquals(listOf(main, test), examined)
    }

    @Test
    fun `another scope or another constraint is compiled for itself`() {
        assertEquals(listOf(main, test), roots(WORKSPACE, everything))
        assertEquals(
            listOf(main),
            roots(WORKSPACE.copy(sourceKinds = SymbolSourceKindPolicy.PRODUCTION_ONLY), everything),
        )
        Files.createDirectories(main)
        assertEquals(listOf(main, test), roots(WORKSPACE, below("app/src/main/kotlin")))
        assertEquals(listOf(main, test, main, main, test), examined)
    }

    @Test
    fun `another authority is compiled for itself`() {
        val _ = roots(WORKSPACE, everything, authority = 7)
        val _ = roots(WORKSPACE, everything, authority = 8)
        assertEquals(listOf(main, test, main, test), examined)
    }

    @Test
    fun `a rejected scope is compiled again`() {
        val constraint = below("app/src/main/kotlin")
        assertEquals(setOf(IntellijSearchScopeFailure.DirectoryAbsent), rejection(WORKSPACE, constraint))
        Files.createDirectories(main)
        assertEquals(listOf(main, test), roots(WORKSPACE, constraint))
    }

    private val main: Path
        get() = root().resolve("app/src/main/kotlin")

    private val test: Path
        get() = root().resolve("app/src/test/kotlin")

    private val everything = SymbolDiscoveryConstraints.None

    private fun root(): Path = directory.toRealPath()

    private fun below(path: String) =
        SymbolDiscoveryConstraints(
            directory =
                SymbolDiscoveryDirectoryConstraint(
                    SymbolDiscoveryDirectory.parse(path).refined(),
                    SymbolDiscoveryContainment.DESCENDANTS,
                ),
            packageName = null,
        )

    private fun roots(
        scope: SymbolSearchScope,
        constraints: SymbolDiscoveryConstraints,
        authority: Long = 7,
    ): List<Path> =
        when (val result = execute(scope, constraints, authority)) {
            is IntellijScopedQueryResult.Completed -> result.value
            is IntellijScopedQueryResult.Rejected -> error(result.failures)
        }

    private fun rejection(scope: SymbolSearchScope, constraints: SymbolDiscoveryConstraints) =
        when (val result = execute(scope, constraints, authority = 7)) {
            is IntellijScopedQueryResult.Completed -> error(result.value)
            is IntellijScopedQueryResult.Rejected -> result.failures
        }

    /** Each call asks for a new adapter, as each exact read and each facts read does. */
    private fun execute(
        scope: SymbolSearchScope,
        constraints: SymbolDiscoveryConstraints,
        authority: Long,
    ): IntellijScopedQueryResult<List<Path>> {
        val root = CanonicalWorkspaceRoot.fromCanonicalPath(root()).refined()
        return scopes.query(scope, constraints).execute(
            request = SymbolSearchScopeRequest(SemanticReadLease(root, readTestGeneration(authority).refined()), scope),
            modelCompilation = model(root),
            baseScope = ALL_FILES,
            nativePath = { IntellijVirtualFilePath.Unavailable },
            libraryMembership = { IntellijLibraryMembership.NOT_LIBRARY },
        ) { compiled ->
            compiled.sourceRoots.map { Path.of(it.sourceRoot.value) }
        }
    }

    private fun model(root: CanonicalWorkspaceRoot): WorkspaceSearchScopeModelCompilation =
        WorkspaceSearchScopeModel.compile(
            root,
            ImportedWorkspaceModelState.COMPLETE,
            listOf(
                boundary("main", main, WorkspaceSourceRootKind.PRODUCTION),
                boundary("test", test, WorkspaceSourceRootKind.TEST),
            ),
        )

    private fun boundary(sourceSet: String, sourceRoot: Path, kind: WorkspaceSourceRootKind) =
        WorkspaceSourceRootBoundary(
            ideaModuleName = "app.$sourceSet",
            linkedBuildRoot = root(),
            gradleProjectPath = ":app",
            sourceSetName = sourceSet,
            sourceRoot = sourceRoot,
            sourceKind = kind,
            provenance = WorkspaceSourceRootProvenance.AUTHORED,
        )

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }

    private companion object {
        val WORKSPACE =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                SymbolGeneratedSourcePolicy.EXCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )

        val ALL_FILES =
            object : GlobalSearchScope() {
                override fun contains(file: VirtualFile): Boolean = true

                override fun isSearchInModuleContent(module: Module): Boolean = true

                override fun isSearchInLibraries(): Boolean = true
            }
    }
}
