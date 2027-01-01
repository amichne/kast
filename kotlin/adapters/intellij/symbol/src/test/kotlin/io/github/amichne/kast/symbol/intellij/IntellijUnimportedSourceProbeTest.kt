package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.EvidenceSources
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.contract.WorkspaceSourceSetName
import io.github.amichne.kast.workspace.contract.assumedImported
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Overlapping Gradle roots: `main` owns `app/src` and `integrationTest` owns `app/src/integration`. A file reaches a
 * read only through its deepest owner, so only a file whose deepest owner is a selected unimported root is evidence.
 */
class IntellijUnimportedSourceProbeTest {
    @TempDir lateinit var temp: Path

    // The workspace root is canonical, so every root under it must be too: on macOS the temporary directory is a link.
    private val root: Path by lazy { temp.toRealPath() }
    private val mainRoot: Path by lazy { root.resolve("app/src") }
    private val integrationRoot: Path by lazy { root.resolve("app/src/integration") }

    @Test
    fun `a new file owned by a deeper unselected root does not reject a main-only scope`() {
        write(integrationRoot.resolve("Test.kt"))

        val result = cover(selected = setOf("main"), admitted = setOf(integrationRoot))

        assertEquals(SourceRootCoverage.Imported(assumedImported), result)
    }

    @Test
    fun `a new file owned by a deeper selected but unimported root rejects`() {
        write(integrationRoot.resolve("Test.kt"))

        val result = cover(selected = setOf("main", "integrationTest"), admitted = emptySet())

        assertEquals(listOf("app/src/integration"), result.unimportedRoots())
    }

    @Test
    fun `the rejection names every unimported root that holds its own source`() {
        write(integrationRoot.resolve("Test.kt"))
        write(mainRoot.resolve("demo/Main.kt"))

        val result = cover(selected = setOf("main", "integrationTest"), admitted = emptySet())

        assertEquals(listOf("app/src", "app/src/integration"), result.unimportedRoots())
    }

    @Test
    fun `a new file owned by a deeper selected and imported root is already indexed`() {
        write(integrationRoot.resolve("Test.kt"))

        val result = cover(selected = setOf("main", "integrationTest"), admitted = setOf(integrationRoot))

        assertEquals(SourceRootCoverage.Imported(assumedImported), result)
    }

    @Test
    fun `a new file in the shallow unimported root still rejects beside a deeper owner`() {
        write(integrationRoot.resolve("Test.kt"))
        write(mainRoot.resolve("demo/Main.kt"))

        val result = cover(selected = setOf("main"), admitted = setOf(integrationRoot))

        assertEquals(listOf("app/src"), result.unimportedRoots())
    }

    @Test
    fun `a selection inside a deeper unselected owner is never walked`() {
        write(integrationRoot.resolve("deep/Test.kt"))
        val selection = integrationRoot.resolve("deep")
        val ownership = IntellijUnimportedSourceOwnership(mainRoot, setOf(mainRoot, integrationRoot))
        var checks = 0

        val presence =
            DiskUnimportedSourceObserver({ false }, cancellation = { checks++ })
                .observe(selection, DESCENDANTS, ownership)

        assertEquals(IntellijUnimportedSourcePresence.ABSENT, presence)
        assertEquals(2, checks, "only the entry check and the pruned selection")
    }

    @Test
    fun `a deeper unselected owner is pruned and does not spend the budget`() {
        repeat(5) { write(integrationRoot.resolve("pkg$it/Test.kt")) }
        val ownership = IntellijUnimportedSourceOwnership(mainRoot, setOf(mainRoot, integrationRoot))

        assertEquals(
            IntellijUnimportedSourcePresence.ABSENT,
            DiskUnimportedSourceObserver({ false }, budget = 4, cancellation = {})
                .observe(mainRoot, DESCENDANTS, ownership),
        )
    }

    @Test
    fun `a tree larger than the budget without source fails closed`() {
        repeat(5) { Files.writeString(Files.createDirectories(mainRoot.resolve("docs$it")).resolve("notes.md"), "") }
        val owned = IntellijUnimportedSourceOwnership(mainRoot, setOf(mainRoot))

        assertEquals(
            IntellijUnimportedSourcePresence.UNDETERMINED,
            DiskUnimportedSourceObserver({ false }, budget = 4, cancellation = {})
                .observe(mainRoot, DESCENDANTS, owned),
        )
        assertEquals(
            IntellijUnimportedSourcePresence.ABSENT,
            DiskUnimportedSourceObserver({ false }, budget = 64, cancellation = {})
                .observe(mainRoot, DESCENDANTS, owned),
        )
    }

    @Test
    fun `an exhausted budget rejects the scope with the reimport failure`() {
        repeat(5) { Files.writeString(Files.createDirectories(mainRoot.resolve("docs$it")).resolve("notes.md"), "") }

        val result =
            cover(
                selected = setOf("main"),
                admitted = setOf(integrationRoot),
                observer = DiskUnimportedSourceObserver({ false }, budget = 4, cancellation = {}),
            )

        assertEquals(listOf("app/src"), result.unimportedRoots())
    }

    @Test
    fun `cancellation aborts the walk`() {
        repeat(3) { Files.writeString(Files.createDirectories(mainRoot.resolve("docs$it")).resolve("notes.md"), "") }
        var checks = 0
        val cancelled = DiskUnimportedSourceObserver({ false }, cancellation = { if (++checks > 3) throw Cancelled() })

        assertThrows(Cancelled::class.java) {
            val _ =
                cancelled.observe(mainRoot, DESCENDANTS, IntellijUnimportedSourceOwnership(mainRoot, setOf(mainRoot)))
        }
        assertEquals(4, checks)
    }

    private class Cancelled : RuntimeException()

    private fun write(file: Path) {
        Files.createDirectories(file.parent)
        Files.writeString(file, "class X")
    }

    private fun cover(
        selected: Set<String>,
        admitted: Set<Path>,
        observer: IntellijUnimportedSourceObserver = DiskUnimportedSourceObserver({ false }, cancellation = {}),
    ): SourceRootCoverage = runBlocking {
        val sourceSets =
            SymbolDiscoverySourceSets.Exact.from(selected.map { WorkspaceSourceSetName.parse(it).refined() }.toSet())
                .refined()
        ProjectBoundSourceRootCoverage(
                model(),
                emptyList(),
                { path, _, _ -> path in admitted },
                IntellijReadObservation.None,
                { observer },
            )
            .cover(
                EvidenceSources(
                    SymbolSearchScope.Workspace(
                        SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                        SymbolGeneratedSourcePolicy.EXCLUDE,
                        SymbolLibraryPolicy.EXCLUDE,
                    ),
                    SymbolDiscoveryConstraints(sourceSets = sourceSets, directory = null, packageName = null),
                )
            )
    }

    private fun model(): WorkspaceSearchScopeModel =
        when (
            val compilation =
                WorkspaceSearchScopeModel.compile(
                    CanonicalWorkspaceRoot.fromCanonicalPath(root).refined(),
                    ImportedWorkspaceModelState.COMPLETE,
                    listOf(
                        boundary("main", mainRoot, WorkspaceSourceRootKind.PRODUCTION),
                        boundary("integrationTest", integrationRoot, WorkspaceSourceRootKind.TEST),
                    ),
                )
        ) {
            is WorkspaceSearchScopeModelCompilation.Compiled -> compilation.model
            is WorkspaceSearchScopeModelCompilation.Rejected -> error(compilation.failures)
        }

    private fun boundary(sourceSet: String, root: Path, kind: WorkspaceSourceRootKind): WorkspaceSourceRootBoundary =
        WorkspaceSourceRootBoundary(
            ideaModuleName = "app.$sourceSet",
            linkedBuildRoot = root,
            gradleProjectPath = ":app",
            sourceSetName = sourceSet,
            sourceRoot = root,
            sourceKind = kind,
            provenance = WorkspaceSourceRootProvenance.AUTHORED,
        )

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }

    private companion object {
        val DESCENDANTS = SymbolDiscoveryContainment.DESCENDANTS
    }

    private fun SourceRootCoverage.unimportedRoots(): List<String> =
        (this as SourceRootCoverage.NotImported).roots.roots.map { it.workspaceRelativeRoot.value }
}
