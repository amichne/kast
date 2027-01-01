package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.EvidenceSources
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectory
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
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
import io.github.amichne.kast.workspace.contract.assumedImported
import io.github.amichne.kast.workspace.intellij.read.IntellijReadContributor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Gradle owns `app/src/main/java` from the import, but the IDE model holds only roots that existed then. Source created
 * there later is not indexed, so an empty discovery answer would claim an absence nobody examined.
 */
class IntellijUnimportedSourceRootTest {
    @Test
    fun `source in an owned root the IDE never imported rejects the workspace scope`() {
        val observer = ScriptedObserver(mapOf(JAVA_ROOT to IntellijUnimportedSourcePresence.PRESENT))
        val observation = CountingObservation()

        val result = cover(observer, observation = observation)

        assertEquals(
            listOf("app/src/main/java"),
            result.unimportedRoots(),
        )
        assertEquals(listOf(JAVA_ROOT to SymbolDiscoveryContainment.DESCENDANTS), observer.asked)
        assertEquals(
            mapOf(IntellijReadCounter.SCOPE_REJECTED_SOURCE_ROOT_NOT_IMPORTED to 1),
            observation.scopeCounts(),
        )
    }

    @Test
    fun `a directory restriction inside the unimported root also rejects`() {
        val requested = JAVA_ROOT.resolve("demo")
        val observer = ScriptedObserver(mapOf(requested to IntellijUnimportedSourcePresence.PRESENT))

        val result = cover(observer, directory("app/src/main/java/demo"))

        assertEquals(
            listOf("app/src/main/java"),
            result.unimportedRoots(),
        )
        assertEquals(listOf(requested to SymbolDiscoveryContainment.DESCENDANTS), observer.asked)
    }

    @Test
    fun `an unimported root without source keeps the scope covered`() {
        val observer = ScriptedObserver(mapOf(JAVA_ROOT to IntellijUnimportedSourcePresence.ABSENT))

        val result = cover(observer)

        assertEquals(SourceRootCoverage.Imported(assumedImported), result)
        assertEquals(listOf(JAVA_ROOT to SymbolDiscoveryContainment.DESCENDANTS), observer.asked)
    }

    @Test
    fun `a directory restriction that misses the unimported root never reads it`() {
        val observer = ScriptedObserver(emptyMap())

        val result = cover(observer, directory("app/src/main/kotlin"))

        assertEquals(SourceRootCoverage.Imported(assumedImported), result)
        assertEquals(emptyList<Pair<Path, SymbolDiscoveryContainment>>(), observer.asked)
    }

    @Test
    fun `disk observer finds source and ignores non-source, build, hidden and excluded files`(@TempDir temp: Path) {
        val root = Files.createDirectories(temp.resolve("src/main/java"))
        val owned = IntellijUnimportedSourceOwnership(root, setOf(root))
        val observer = disk { false }
        assertEquals(
            IntellijUnimportedSourcePresence.ABSENT,
            observer.observe(temp.resolve("absent"), DESCENDANTS, owned),
        )
        assertEquals(IntellijUnimportedSourcePresence.ABSENT, observer.observe(root, DESCENDANTS, owned))

        Files.writeString(root.resolve("README.md"), "notes")
        Files.writeString(root.resolve("settings.gradle.kts"), "")
        write(root.resolve("build/generated/Out.kt"))
        write(root.resolve(".cache/Hidden.java"))
        assertEquals(IntellijUnimportedSourcePresence.ABSENT, observer.observe(root, DESCENDANTS, owned))

        val excludedDirectory = root.resolve("vendor")
        write(excludedDirectory.resolve("Vendored.kt"))
        val excluding = disk { it.startsWith(excludedDirectory) }
        assertEquals(IntellijUnimportedSourcePresence.ABSENT, excluding.observe(root, DESCENDANTS, owned))
        assertEquals(IntellijUnimportedSourcePresence.PRESENT, observer.observe(root, DESCENDANTS, owned))
        assertEquals(
            IntellijUnimportedSourcePresence.ABSENT,
            observer.observe(root, SymbolDiscoveryContainment.DIRECT, owned),
        )

        write(root.resolve("NewDeclaration.java"))
        assertEquals(
            IntellijUnimportedSourcePresence.PRESENT,
            observer.observe(root, SymbolDiscoveryContainment.DIRECT, owned),
        )
        assertEquals(
            IntellijUnimportedSourcePresence.ABSENT,
            disk { it.startsWith(root) }.observe(root, DESCENDANTS, owned),
        )
    }

    @Test
    fun `the reuse probe names each unimported root that holds its own source`(@TempDir temp: Path) {
        val workspace = temp.toRealPath()
        val imported = workspace.resolve("app/src/main/kotlin")
        val java = workspace.resolve("app/src/main/java")
        val generated = workspace.resolve("app/build/generated/sources/version/kotlin")
        val empty = workspace.resolve("app/src/main/groovy")
        val outer = workspace.resolve("app/src")
        write(imported.resolve("Imported.kt"))
        write(java.resolve("demo/Late.java"))
        write(generated.resolve("demo/Version.kt"))
        Files.createDirectories(empty.resolve("demo"))
        val model = model(workspace, listOf(imported, java, generated, empty, outer))
        val unadmitted = model.sourceRoots.filter { Path.of(it.sourceRoot.value) != imported }

        val holding =
            IntellijUnimportedSourceRoots.holdingSource(
                model.workspaceRoot,
                unadmitted,
                model.sourceRoots,
                excluded = { false },
                cancellation = {},
            )

        // The outer root holds source only through deeper owners, and the empty root holds none.
        assertEquals(listOf(generated, java), holding.map { Path.of(it.sourceRoot.value) })
        assertEquals(
            emptyList<Path>(),
            IntellijUnimportedSourceRoots.holdingSource(
                    model.workspaceRoot,
                    unadmitted,
                    model.sourceRoots,
                    excluded = { it.startsWith(workspace.resolve("app")) },
                    cancellation = {},
                )
                .map { Path.of(it.sourceRoot.value) },
        )
    }

    @Test
    fun `a relation scope over a root created after the import names it and a narrower one stays covered`(
        @TempDir temp: Path
    ) = runBlocking {
        val workspace = temp.toRealPath()
        val imported = workspace.resolve("core/src/main/kotlin")
        val java = workspace.resolve("core/src/main/java")
        val test = workspace.resolve("core/src/test/kotlin")
        write(imported.resolve("Cb.kt"))
        val model = model(workspace, listOf(imported, java))
        // The test source set had no folder at import, so the model leaves its root out.
        val vacant = model(workspace, listOf(test), "test", WorkspaceSourceRootKind.TEST).sourceRoots
        // A coverage belongs to one request, so each question below starts a new one.
        suspend fun cover(constraints: SymbolDiscoveryConstraints, scope: SymbolSearchScope = AUTHORED) =
            ProjectBoundSourceRootCoverage(model, vacant, { path, _, _ -> path == imported })
                .cover(EvidenceSources(scope, constraints))
        val main = directory("core/src/main/kotlin")

        assertEquals(
            SourceRootCoverage.Imported(assumedImported),
            cover(SymbolDiscoveryConstraints.None),
            "absent directories",
        )
        Files.createDirectories(java.resolve("repro"))
        Files.createDirectories(test.resolve("repro"))
        assertEquals(
            SourceRootCoverage.Imported(assumedImported),
            cover(SymbolDiscoveryConstraints.None),
            "source-free directories",
        )

        write(java.resolve("repro/n/N.java"))
        assertEquals(listOf("core/src/main/java"), cover(SymbolDiscoveryConstraints.None).unimportedRoots())
        assertEquals(
            SourceRootCoverage.Imported(assumedImported),
            cover(main),
            "the scope excludes the new Java root",
        )

        write(test.resolve("repro/T.kt"))
        assertEquals(
            listOf("core/src/main/java", "core/src/test/kotlin"),
            cover(SymbolDiscoveryConstraints.None).unimportedRoots(),
        )
        assertEquals(listOf("core/src/test/kotlin"), cover(directory("core/src/test")).unimportedRoots())
        assertEquals(
            listOf("core/src/test/kotlin"),
            cover(SymbolDiscoveryConstraints.None, AUTHORED.copy(sourceKinds = SymbolSourceKindPolicy.TEST_ONLY))
                .unimportedRoots(),
        )
        assertEquals(
            SourceRootCoverage.Imported(assumedImported),
            cover(main),
            "the scope excludes both new roots",
        )
    }

    @Test
    fun `one request probes a scope once, however many declarations it expands`() = runBlocking {
        val observer = ScriptedObserver(mapOf(JAVA_ROOT to IntellijUnimportedSourcePresence.ABSENT))
        val coverage = coverage(observer)

        repeat(100) {
            assertEquals(
                SourceRootCoverage.Imported(assumedImported),
                coverage.cover(EvidenceSources(AUTHORED, NONE)),
            )
        }

        assertEquals(1, observer.asked.size)
    }

    private fun disk(excluded: (Path) -> Boolean) = DiskUnimportedSourceObserver(excluded, cancellation = {})

    private fun write(file: Path) {
        Files.createDirectories(file.parent)
        Files.writeString(file, "class X")
    }

    private fun cover(
        observer: IntellijUnimportedSourceObserver,
        constraints: SymbolDiscoveryConstraints = SymbolDiscoveryConstraints.None,
        observation: IntellijReadObservation = IntellijReadObservation.None,
    ): SourceRootCoverage = runBlocking {
        coverage(observer, observation).cover(EvidenceSources(AUTHORED, constraints))
    }

    // The captured IDE model holds only the Kotlin root that existed at import.
    private fun coverage(
        observer: IntellijUnimportedSourceObserver,
        observation: IntellijReadObservation = IntellijReadObservation.None,
    ) =
        ProjectBoundSourceRootCoverage(
            model(),
            emptyList(),
            { path, _, _ -> path == KOTLIN_ROOT },
            observation,
            { observer },
        )

    private fun SourceRootCoverage.unimportedRoots(): List<String> =
        (this as SourceRootCoverage.NotImported).roots.roots.map { it.workspaceRelativeRoot.value }

    private fun directory(path: String): SymbolDiscoveryConstraints =
        SymbolDiscoveryConstraints(
            directory = SymbolDiscoveryDirectoryConstraint(SymbolDiscoveryDirectory.parse(path).refined(), DESCENDANTS),
            packageName = null,
        )

    private fun model(): WorkspaceSearchScopeModel = model(Path.of("/workspace"), listOf(KOTLIN_ROOT, JAVA_ROOT))

    private fun model(
        workspace: Path,
        roots: List<Path>,
        sourceSet: String = "main",
        kind: WorkspaceSourceRootKind = WorkspaceSourceRootKind.PRODUCTION,
    ): WorkspaceSearchScopeModel =
        when (
            val compilation =
                WorkspaceSearchScopeModel.compile(
                    CanonicalWorkspaceRoot.fromCanonicalPath(workspace).refined(),
                    ImportedWorkspaceModelState.COMPLETE,
                    roots.map { boundary(workspace, it, sourceSet, kind) },
                )
        ) {
            is WorkspaceSearchScopeModelCompilation.Compiled -> compilation.model
            is WorkspaceSearchScopeModelCompilation.Rejected -> error(compilation.failures)
        }

    private fun boundary(
        workspace: Path,
        root: Path,
        sourceSet: String,
        kind: WorkspaceSourceRootKind,
    ): WorkspaceSourceRootBoundary =
        WorkspaceSourceRootBoundary(
            ideaModuleName = "app.$sourceSet",
            linkedBuildRoot = workspace,
            gradleProjectPath = ":app",
            sourceSetName = sourceSet,
            sourceRoot = root,
            sourceKind = kind,
            provenance = WorkspaceSourceRootProvenance.AUTHORED,
        )

    /** Answers only the selections it was given; any other read is a fixture violation. */
    private class ScriptedObserver(private val answers: Map<Path, IntellijUnimportedSourcePresence>) :
        IntellijUnimportedSourceObserver {
        val asked = mutableListOf<Pair<Path, SymbolDiscoveryContainment>>()

        override fun observe(
            selection: Path,
            containment: SymbolDiscoveryContainment,
            ownership: IntellijUnimportedSourceOwnership,
        ): IntellijUnimportedSourcePresence {
            asked += selection to containment
            return answers[selection] ?: error("Unexpected observation of $selection")
        }
    }

    private class CountingObservation : IntellijReadObservation {
        private val counts = mutableMapOf<IntellijReadCounter, Int>()

        override fun count(counter: IntellijReadCounter, contributor: IntellijReadContributor, amount: Int) {
            counts[counter] = (counts[counter] ?: 0) + amount
        }

        override fun terminated(reason: IntellijReadTermination, contributor: IntellijReadContributor) = Unit

        fun scopeCounts(): Map<IntellijReadCounter, Int> = counts.filterKeys { it.name.startsWith("SCOPE_") }
    }

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }

    private companion object {
        val KOTLIN_ROOT: Path = Path.of("/workspace/app/src/main/kotlin")
        val JAVA_ROOT: Path = Path.of("/workspace/app/src/main/java")
        val DESCENDANTS = SymbolDiscoveryContainment.DESCENDANTS
        val NONE = SymbolDiscoveryConstraints.None
        val AUTHORED =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                SymbolGeneratedSourcePolicy.EXCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )
    }
}
