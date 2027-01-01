package io.github.amichne.kast.workspace.intellij.read

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackage
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackageConstraint
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.plugins.gradle.model.DefaultExternalProject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Real files on disk. A file that can hold a row must be a site, and each other file must not leave a read open. */
class UnreadSourcesTest {
    @Test
    fun `only a whole identifier is a site, and Kotlin syntax can call an operator without its name`(
        @TempDir dir: Path
    ) {
        val workspace = dir.toRealPath()
        write(workspace, "app/src/androidMain/kotlin/A.kt", "val a = cost + costs")
        write(workspace, "app/src/androidMain/java/B.java", "class B { int recost; }")
        val unread = UnreadSources(owned(workspace, unread(workspace, NO_PROJECT_READ)))

        assertEquals(mapOf("A.kt" to 8), unread.found(workspace, UnreadSourceEvidence.Names(setOf("cost"))))
        assertEquals(emptyMap<String, Int>(), unread.found(workspace, UnreadSourceEvidence.Names(setOf("plus"))))
        assertEquals(mapOf("A.kt" to 0), unread.found(workspace, calls("plus", KotlinCallSyntax.Spelled(setOf("+")))))
        // The file has no `*`, but each file can call a value.
        assertEquals(
            emptyMap<String, Int>(),
            unread.found(workspace, calls("times", KotlinCallSyntax.Spelled(setOf("*")))),
        )
        assertEquals(mapOf("A.kt" to 0), unread.found(workspace, calls("invoke", KotlinCallSyntax.Anywhere)))
        assertEquals(mapOf("B.java" to 14), unread.found(workspace, UnreadSourceEvidence.Text("RECOST")))
    }

    @Test
    fun `Groovy and Scala source uses a declaration but declares none`(@TempDir dir: Path) {
        val workspace = dir.toRealPath()
        write(workspace, "app/src/main/kotlin/Read.kt", "val cost = 1")
        val shop = write(workspace, "app/src/main/java/Shop.groovy", "def a = new Price().cost()")
        val till = write(workspace, "app/src/test/scala/Till.scala", "val a = price.cost()")
        val app = project(workspace)
        val whole = mapOf(app.directory to GradleProjectSourceModel.WHOLE)
        val read = owned(workspace, listOf(boundary(workspace, "main", workspace.resolve("app/src/main/java"))))
        val unread =
            UnreadSources(owned(workspace, unread(workspace, whole)), read, otherLanguages = { listOf(shop, till) })

        val names = setOf("cost")
        assertEquals(
            setOf("Shop.groovy", "Till.scala"),
            unread.found(workspace, UnreadSourceEvidence.Names(names)).keys,
        )
        // Groovy does not check access, so it can call a private method.
        val private = UnreadSourceEvidence.OfPrivate(UnreadSourceEvidence.Names(names))
        assertEquals(setOf("Shop.groovy"), unread.found(workspace, private).keys)
        val declared = UnreadSourceEvidence.NamedDeclarations(names)
        assertEquals(emptyMap<String, Int>(), unread.found(workspace, declared))
        // Groovy has a + b for plus. In Scala + is a method with the name $plus, so only its name can call plus.
        assertEquals(
            setOf("Shop.groovy"),
            unread.found(workspace, calls("plus", KotlinCallSyntax.Spelled(setOf("+")))).keys,
        )
    }

    @Test
    fun `each language calls some methods without their names`(@TempDir dir: Path) {
        val workspace = dir.toRealPath()
        val source = "app/src/androidMain"
        write(workspace, "$source/kotlin/K.kt", "fun a() { for (b in c) {} }")
        write(workspace, "$source/java/J.java", "class J { }")
        write(workspace, "$source/groovy/G.groovy", "def p = new Price(); p()")
        write(workspace, "$source/scala/S.scala", "val a = price(1)")
        val unread = UnreadSources(owned(workspace, unread(workspace, NO_PROJECT_READ)))
        fun called(method: String, kotlin: KotlinCallSyntax = KotlinCallSyntax.None) =
            unread.found(workspace, calls(method, kotlin)).keys

        assertEquals(setOf("G.groovy"), called("call"))
        assertEquals(setOf("G.groovy"), called("getAt"))
        assertEquals(setOf("G.groovy"), called("get(String)"))
        assertEquals(emptySet<String>(), called("get"))
        assertEquals(setOf("S.scala"), called("apply"))
        assertEquals(setOf("S.scala"), called("${'$'}plus"))
        assertEquals(setOf("J.java", "G.groovy"), called("close"))
        assertEquals(setOf("K.kt"), called("invoke", KotlinCallSyntax.Anywhere))
        assertEquals(setOf("K.kt", "J.java", "G.groovy"), called("iterator", KotlinCallSyntax.Spelled(setOf("for"))))
        assertEquals(emptySet<String>(), called("cost"))
    }

    @Test
    fun `the source kind and the directory of a read select the unread files`(@TempDir dir: Path) {
        val workspace = dir.toRealPath()
        write(workspace, "app/src/main/kotlin/A.kt", "val a = cost")
        write(workspace, "app/src/testDebug/kotlin/T.kt", "val a = cost")
        val unread = UnreadSources(owned(workspace, unread(workspace, NO_PROJECT_READ)))
        val names = UnreadSourceEvidence.Names(setOf("cost"))

        assertEquals(setOf("A.kt", "T.kt"), unread.found(workspace, names).keys)
        assertEquals(setOf("A.kt"), unread.found(workspace, names, SymbolSourceKindPolicy.PRODUCTION_ONLY).keys)
        assertEquals(setOf("T.kt"), unread.found(workspace, names, SymbolSourceKindPolicy.TEST_ONLY).keys)
    }

    @Test
    fun `a file of a shared folder is a site only for a name that its modules can bind differently`(
        @TempDir dir: Path
    ) {
        val workspace = dir.toRealPath()
        val shared = write(workspace, "app/src/main/kotlin/Shared.kt", "val a = cost").parent
        write(workspace, "app/src/test/kotlin/Own.kt", "val a = cost")
        val own = boundary(workspace, "test", workspace.resolve("app/src/test/kotlin"))
        val read = owned(workspace, listOf("main", "other").map { boundary(workspace, it, shared) } + own)
        val unread = UnreadSources(emptyList(), read)
        val names = UnreadSourceEvidence.Names(setOf("cost"))

        assertTrue(unread.isEmpty)
        assertTrue(unread.hasSharedFolders)
        assertFalse(UnreadSources(emptyList(), owned(workspace, listOf(own))).hasSharedFolders)
        assertEquals(emptyMap<String, Int>(), unread.found(workspace, names))
        assertEquals(mapOf("Shared.kt" to 8), unread.found(workspace, names, openNames = { setOf("cost", "price") }))
        assertEquals(emptyMap<String, Int>(), unread.found(workspace, names, openNames = { setOf("price") }))
    }

    @Test
    fun `an imported module and a file hold their Groovy source`(@TempDir dir: Path) {
        val workspace = dir.toRealPath()
        val shop = write(workspace, "app/src/main/java/Shop.groovy", "def a = new Price().cost()")
        fun roots(sourceSet: String) =
            owned(workspace, listOf(boundary(workspace, sourceSet, workspace.resolve("app/src/$sourceSet/java"))))
        val unread = UnreadSources(emptyList(), roots("main"), otherLanguages = { listOf(shop) })
        val kinds = SymbolSourceKindPolicy.PRODUCTION_AND_TEST
        val generated = SymbolGeneratedSourcePolicy.EXCLUDE
        fun found(scope: SymbolSearchScope) =
            unread
                .sites(
                    workspace = root(workspace),
                    scope = scope,
                    constraints = SymbolDiscoveryConstraints.None,
                    evidence = UnreadSourceEvidence.Names(setOf("cost")),
                )
                .map { it.file }
        fun module(sourceSet: String) = SymbolSearchScope.Module(roots(sourceSet).single().module, kinds, generated)
        fun file(path: Path): SymbolSearchScope {
            val identity = SymbolDiscoveryFileIdentity.fromBoundary(root(workspace), path, path.toUri().toString())
            val inWorkspace = (identity as Refinement.Refined).value as SymbolDiscoveryFileIdentity.Workspace
            return SymbolSearchScope.ExactFile(inWorkspace.path, kinds, generated)
        }

        assertEquals(listOf(shop), found(module("main")))
        assertEquals(emptyList<Path>(), found(module("test")))
        assertEquals(listOf(shop), found(file(shop)))
        assertEquals(emptyList<Path>(), found(file(shop.resolveSibling("Till.kt"))))
    }

    @Test
    fun `a link to a source directory holds its files, and a link to its parent adds none`(@TempDir dir: Path) {
        val workspace = dir.toRealPath()
        write(workspace, "shared/A.kt", "val a = cost")
        val source = Files.createDirectories(workspace.resolve("app/src/jsMain/kotlin"))
        Files.createSymbolicLink(source.resolve("shared"), workspace.resolve("shared"))
        Files.createSymbolicLink(source.resolve("loop"), source)
        val unread = UnreadSources(owned(workspace, unread(workspace, NO_PROJECT_READ)))

        assertEquals(mapOf("A.kt" to 8), unread.found(workspace, UnreadSourceEvidence.Names(setOf("cost"))))
        assertEquals(emptyMap<String, Int>(), unread.found(workspace, UnreadSourceEvidence.Names(setOf("tax"))))
    }

    @Test
    fun `the package of a read selects each unread file that can be in it`(@TempDir dir: Path) {
        val workspace = dir.toRealPath()
        val source = "app/src/androidMain/kotlin"
        write(workspace, "$source/Same.kt", "// The till package\npackage shop.till\n\n/** Cost. */\nval a = cost")
        write(workspace, "$source/Below.java", "@Deprecated package shop.till.cash; class Below { int cost; }")
        write(workspace, "$source/Quoted.kt", "package `shop` . till\nval a = cost")
        write(workspace, "$source/Hidden.kt", "package /* a */ shop.till\nval a = cost")
        write(workspace, "$source/Beside.kt", "package shop.tills\nval a = cost")
        write(workspace, "$source/Root.kt", "val a = cost")
        val unread = UnreadSources(owned(workspace, unread(workspace, NO_PROJECT_READ)))
        val names = UnreadSourceEvidence.Names(setOf("cost"))
        fun found(containment: SymbolDiscoveryContainment) =
            unread.found(workspace, names, constraints = inPackage("shop.till", containment)).keys

        assertEquals(setOf("Same.kt", "Quoted.kt", "Hidden.kt"), found(SymbolDiscoveryContainment.DIRECT))
        assertEquals(
            setOf("Same.kt", "Below.java", "Quoted.kt", "Hidden.kt"),
            found(SymbolDiscoveryContainment.DESCENDANTS),
        )
    }

    @Test
    fun `an imported project leaves only Groovy and Scala directories unread`(@TempDir dir: Path) {
        val workspace = dir.toRealPath()
        for (path in listOf("main/kotlin", "main/java", "main/groovy", "test/scala", "main/resources")) Files
            .createDirectories(workspace.resolve("app/src").resolve(path))
        val app = project(workspace)
        val source = workspace.resolve("app/src")
        fun directories(read: Map<GradleProjectDirectory, GradleProjectSourceModel>) =
            unread(workspace, read).map { source.relativize(it.sourceRoot).toString() }

        assertEquals(
            listOf("main/groovy", "test/scala"),
            directories(mapOf(app.directory to GradleProjectSourceModel.WHOLE)),
        )
        assertEquals(listOf("main/kotlin", "main/java", "main/groovy", "test/scala"), directories(NO_PROJECT_READ))
    }

    private fun UnreadSources.found(
        workspace: Path,
        evidence: UnreadSourceEvidence,
        kinds: SymbolSourceKindPolicy = SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
        constraints: SymbolDiscoveryConstraints = SymbolDiscoveryConstraints.None,
        openNames: (Path) -> Set<String> = { emptySet() },
    ): Map<String, Int> =
        sites(
                workspace = root(workspace),
                scope =
                    SymbolSearchScope.Workspace(
                        kinds,
                        SymbolGeneratedSourcePolicy.EXCLUDE,
                        SymbolLibraryPolicy.EXCLUDE,
                    ),
                constraints = constraints,
                evidence = evidence,
                openNames = openNames,
            )
            .associate { it.file.fileName.toString() to it.start }

    private fun inPackage(name: String, containment: SymbolDiscoveryContainment): SymbolDiscoveryConstraints =
        SymbolDiscoveryConstraints.None.copy(
            packageName =
                SymbolDiscoveryPackageConstraint(
                    (SymbolDiscoveryPackage.parse(name) as Refinement.Refined).value,
                    containment,
                )
        )

    private fun unread(
        workspace: Path,
        read: Map<GradleProjectDirectory, GradleProjectSourceModel>,
    ): List<WorkspaceSourceRootBoundary> = unreadGradleSourceDirectories(listOf(project(workspace)), read)

    private fun project(workspace: Path): CachedGradleProject {
        val app =
            DefaultExternalProject().apply {
                name = "app"
                path = ":app"
                projectDir = workspace.resolve("app").toFile()
            }
        return gradleProjectIndex(root(workspace), listOf(app)).selectedProjects().single { it.project === app }
    }

    private fun calls(method: String, kotlin: KotlinCallSyntax): UnreadSourceEvidence =
        UnreadSourceEvidence.NamesOrSyntax(
            names = setOf(method),
            methods = setOf(method),
            kotlin = kotlin,
            propertyByName = method == "get(String)",
        )

    private fun owned(workspace: Path, boundaries: List<WorkspaceSourceRootBoundary>): List<ModelOwnedSourceRoot> =
        when (
            val model =
                WorkspaceSearchScopeModel.compile(root(workspace), ImportedWorkspaceModelState.COMPLETE, boundaries)
        ) {
            is WorkspaceSearchScopeModelCompilation.Compiled -> model.model.sourceRoots
            is WorkspaceSearchScopeModelCompilation.Rejected -> error(model.failures)
        }

    private fun boundary(workspace: Path, sourceSet: String, directory: Path): WorkspaceSourceRootBoundary =
        WorkspaceSourceRootBoundary(
            ideaModuleName = "app.$sourceSet",
            linkedBuildRoot = workspace,
            gradleProjectPath = ":app",
            sourceSetName = sourceSet,
            sourceRoot = directory,
            sourceKind = io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind.PRODUCTION,
            provenance = io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance.AUTHORED,
        )

    @IgnorableReturnValue
    private fun write(workspace: Path, path: String, text: String): Path =
        workspace.resolve(path).also { file ->
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
        }

    private fun root(workspace: Path): CanonicalWorkspaceRoot =
        (CanonicalWorkspaceRoot.fromCanonicalPath(workspace) as Refinement.Refined).value

    private companion object {
        /** The import read no project. */
        val NO_PROJECT_READ = emptyMap<GradleProjectDirectory, GradleProjectSourceModel>()
    }
}
