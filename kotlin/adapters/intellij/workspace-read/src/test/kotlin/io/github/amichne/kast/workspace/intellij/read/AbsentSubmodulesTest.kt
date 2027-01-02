package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectory
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.GradleProjectIdentity
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceSetName
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.plugins.gradle.model.DefaultExternalProject
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceDirectorySet
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The directories are those that `git clone` leaves: an empty one for each submodule that it does not check out. */
class AbsentSubmodulesTest {
    @Test
    fun `only a submodule that is not checked out and that a project uses is absent`(@TempDir dir: Path) {
        val workspace = workspace(dir, "lib", "shared", "docs", "present")
        write(workspace, "present/.git", "gitdir: ../.git/modules/present")
        val projects =
            listOf(
                project(workspace, "app", workspace.resolve("shared/src/main/kotlin")),
                project(workspace, "lib/core"),
                project(workspace, "lib/extra"),
                project(workspace, "present"),
            )

        assertEquals(listOf("lib", "shared"), absent(workspace, projects))
        write(workspace, "lib/.git", "gitdir: ../.git/modules/lib")
        assertEquals(listOf("shared"), absent(workspace, projects))
    }

    @Test
    fun `a submodule that is only a resource directory is not absent`(@TempDir dir: Path) {
        val workspace = workspace(dir, "app/src/main/resources")
        val project = external(workspace, "app")
        val resources = workspace.resolve("app/src/main/resources")
        fun declared(type: ExternalSystemSourceType): List<String> {
            project.sourceSetModel.sourceSets = mapOf("main" to sourceSet(resources, type))
            return absent(workspace, gradleProjectIndex(root(workspace), listOf(project)).selectedProjects())
        }

        assertEquals(listOf("app/src/main/resources"), declared(ExternalSystemSourceType.SOURCE))
        assertEquals(emptyList<String>(), declared(ExternalSystemSourceType.RESOURCE))
    }

    @Test
    fun `a submodule in a code directory is absent, and one beside the code is not`(@TempDir dir: Path) {
        val workspace = workspace(dir, "app/src/main/kotlin/shared", "app/docs")
        val code = workspace.resolve("app/src/main/kotlin")

        assertEquals(
            listOf("app/src/main/kotlin/shared"),
            absent(workspace, listOf(project(workspace, "app", code))),
        )
    }

    @Test
    fun `a submodule in a directory that only the import knows is absent`(@TempDir dir: Path) {
        val workspace = workspace(dir, "shared")
        val project = project(workspace, "app")
        val common =
            project.unreadDirectory("commonMain", workspace.resolve("shared/src"), WorkspaceSourceRootKind.PRODUCTION)
        fun absent(vararg code: WorkspaceSourceRootBoundary) =
            absentSubmodules(
                    root(workspace),
                    listOf(project),
                    listOf(ImportedProjectRoots(project, code.toList(), excluded = emptySet())),
                )
                .directories

        assertEquals(emptyList<Path>(), absent())
        assertEquals(listOf(workspace.resolve("shared")), absent(common))
    }

    @Test
    fun `a submodule of a submodule is absent, and one with source is present without its Git data`(
        @TempDir dir: Path
    ) {
        val workspace = workspace(dir, "lib")
        write(workspace, "lib/.gitmodules", modules("inner"))
        write(workspace, "lib/src/main/kotlin/A.kt", "val a = 1")
        Files.createDirectories(workspace.resolve("lib/inner"))

        assertEquals(
            listOf("lib/inner"),
            absent(workspace, listOf(project(workspace, "lib"), project(workspace, "lib/inner"))),
        )
    }

    @Test
    fun `a submodule above the workspace is found from the directory of its project`(@TempDir dir: Path) {
        val repository = workspace(dir, "service/lib")
        val workspace = repository.resolve("service")

        assertEquals(listOf("lib"), absent(workspace, listOf(project(workspace, "lib"))))
    }

    @Test
    fun `the paths of a modules file are read with the syntax of Git`() {
        assertEquals(
            listOf("lib", "a b", "q\"\\", "lib", "a # b", "a;b c", "one line", "continued", "last"),
            submodulePaths(
                """
                # path = comment
                [submodule "lib"]
                ${'\t'}path = lib
                ${'\t'}url = ../path = lib.git
                [submodule "a b"]
                PATH = "a b"
                path="q\"\\"
                path = lib # shared source \
                path = "a # b" ; comment
                path = a";"b c
                [submodule "]\""] path = one line
                path = contin\
                ued
                subpath = other
                ${'\t'}path = last${'\t'}
                """
                    .trimIndent()
            ),
        )
    }

    @Test
    fun `an absent submodule leaves each read open that can have a row in it`(@TempDir dir: Path) {
        val workspace = workspace(dir, "libs/lib")
        val unread =
            UnreadSources(
                emptyList(),
                absentSubmodules = absentSubmodules(root(workspace), listOf(project(workspace, "libs/lib"))),
            )
        val names = UnreadSourceEvidence.Names(setOf("cost"))
        val lib = workspace.resolve("libs/lib")
        fun below(directory: String, containment: SymbolDiscoveryContainment) =
            unread.found(workspace, names, constraint(directory, containment))

        assertFalse(unread.isEmpty)
        assertEquals(listOf(lib), unread.found(workspace, names))
        assertEquals(emptyList<Path>(), unread.found(workspace, UnreadSourceEvidence.OfPrivate(names)))
        assertEquals(listOf(lib), below("libs", SymbolDiscoveryContainment.DESCENDANTS))
        assertEquals(emptyList<Path>(), below("libs", SymbolDiscoveryContainment.DIRECT))
        assertEquals(listOf(lib), below("libs/lib/src", SymbolDiscoveryContainment.DIRECT))
        assertEquals(emptyList<Path>(), below("app", SymbolDiscoveryContainment.DESCENDANTS))
    }

    @Test
    fun `an absent submodule with only tests leaves no read of production source open`(@TempDir dir: Path) {
        val workspace = workspace(dir, "app/src/test/kotlin/shared", "tests", "lib")
        val app = external(workspace, "app")
        app.sourceSetModel.sourceSets =
            mapOf(
                "main" to sourceSet(workspace.resolve("app/src/main/kotlin")),
                "test" to
                    sourceSet(workspace.resolve("app/src/test/kotlin"), ExternalSystemSourceType.TEST, name = "test"),
                "integration" to
                    sourceSet(workspace.resolve("tests/kotlin"), ExternalSystemSourceType.TEST, name = "integration"),
            )
        val projects = gradleProjectIndex(root(workspace), listOf(app, external(workspace, "lib"))).selectedProjects()
        val unread = UnreadSources(emptyList(), absentSubmodules = absentSubmodules(root(workspace), projects))
        fun open(
            kinds: SymbolSourceKindPolicy,
            sourceSet: String? = null,
            scope: SymbolSearchScope = workspaceScope(kinds),
        ): List<String> {
            val sets = sourceSet?.let { refined(SymbolDiscoverySourceSets.Exact.from(setOf(sourceSetName(it)))) }
            val constraints = SymbolDiscoveryConstraints.None.copy(sourceSets = sets ?: SymbolDiscoverySourceSets.All)
            return unread
                .found(
                    workspace = workspace,
                    evidence = UnreadSourceEvidence.Names(setOf("cost")),
                    constraints = constraints,
                    scope = scope,
                )
                .map { workspace.relativize(it).toString() }
        }
        val all = SymbolSourceKindPolicy.PRODUCTION_AND_TEST
        fun inSourceSet(name: String) =
            SymbolSearchScope.SourceSet(
                project = identity(projects.single { it.project === app }),
                sourceSet = sourceSetName(name),
                sourceKinds = all,
                generatedSources = SymbolGeneratedSourcePolicy.EXCLUDE,
            )

        // The directory of `lib` is in its submodule, so its source sets are unknown.
        assertEquals(listOf("lib"), open(SymbolSourceKindPolicy.PRODUCTION_ONLY))
        assertEquals(
            listOf("app/src/test/kotlin/shared", "lib", "tests"),
            open(SymbolSourceKindPolicy.TEST_ONLY).sorted(),
        )
        assertEquals(3, open(all).size)
        assertEquals(listOf("lib"), open(all, "main"))
        assertEquals(listOf("app/src/test/kotlin/shared", "lib"), open(all, "test").sorted())
        assertEquals(emptyList<String>(), open(all, scope = inSourceSet("main")))
        assertEquals(listOf("tests"), open(all, scope = inSourceSet("integration")))
    }

    @Test
    fun `the captured scope of a build names its absent submodules`(@TempDir dir: Path) {
        val workspace = workspace(dir, "lib")
        val main = Files.createDirectories(workspace.resolve("app/src/main/kotlin"))
        val imported = sourceSet(main)
        val projects = listOf(external(workspace, "app"), external(workspace, "lib"))
        val scope =
            refined(
                NamedGradleModuleScopeCapture(gradleProjectIndex(root(workspace), projects))
                    .capture(
                        modules =
                            listOf(
                                gradleModule(
                                    name = "app.main",
                                    build = workspace.toString(),
                                    project = "$workspace/app",
                                    externalId = ":app:main",
                                )
                            ),
                        sourceSetsFor = { mapOf("main" to imported) },
                        sourceFolders = { listOf(sourceFolder(main)) },
                    )
            )

        assertEquals(listOf(workspace.resolve("lib")), scope.unreadDirectories().absentSubmodules.directories)
    }

    private fun UnreadSources.found(
        workspace: Path,
        evidence: UnreadSourceEvidence,
        constraints: SymbolDiscoveryConstraints = SymbolDiscoveryConstraints.None,
        scope: SymbolSearchScope = workspaceScope(SymbolSourceKindPolicy.PRODUCTION_AND_TEST),
    ): List<Path> =
        sites(workspace = root(workspace), scope = scope, constraints = constraints, evidence = evidence).map {
            it.file
        }

    private fun workspaceScope(kinds: SymbolSourceKindPolicy) =
        SymbolSearchScope.Workspace(kinds, SymbolGeneratedSourcePolicy.EXCLUDE, SymbolLibraryPolicy.EXCLUDE)

    private fun sourceSetName(name: String): WorkspaceSourceSetName = refined(WorkspaceSourceSetName.parse(name))

    /** The identity that the model of a read gives [project]. */
    private fun identity(project: CachedGradleProject): GradleProjectIdentity {
        val code = Path.of(project.project.projectDir.path, "src/main/kotlin")
        val compiled =
            WorkspaceSearchScopeModel.compile(
                root(project.build.path),
                ImportedWorkspaceModelState.COMPLETE,
                listOf(project.unreadDirectory("main", code, WorkspaceSourceRootKind.PRODUCTION)),
            )
        return when (compiled) {
            is WorkspaceSearchScopeModelCompilation.Compiled -> compiled.model.sourceRoots.single().project
            is WorkspaceSearchScopeModelCompilation.Rejected -> error("Expected a model: ${compiled.failures}")
        }
    }

    private fun constraint(directory: String, containment: SymbolDiscoveryContainment) =
        SymbolDiscoveryConstraints.None.copy(
            directory =
                SymbolDiscoveryDirectoryConstraint(refined(SymbolDiscoveryDirectory.parse(directory)), containment)
        )

    private fun absent(workspace: Path, projects: List<CachedGradleProject>): List<String> =
        absentSubmodules(root(workspace), projects).directories.map { workspace.relativize(it).toString() }

    private fun workspace(dir: Path, vararg submodules: String): Path {
        val workspace = dir.toRealPath()
        write(workspace, ".gitmodules", modules(*submodules))
        submodules.forEach { Files.createDirectories(workspace.resolve(it)) }
        return workspace
    }

    private fun modules(vararg paths: String): String =
        paths.joinToString("") { "[submodule \"$it\"]\n\tpath = $it\n\turl = ../$it.git\n" }

    private fun write(workspace: Path, name: String, text: String) {
        val file = workspace.resolve(name)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    private fun project(workspace: Path, directory: String, vararg source: Path): CachedGradleProject {
        val project = external(workspace, directory)
        project.sourceSetModel.sourceSets = source.associate { it.toString() to sourceSet(it) }
        return gradleProjectIndex(root(workspace), listOf(project)).selectedProjects().single {
            it.project === project
        }
    }

    private fun external(workspace: Path, directory: String) =
        DefaultExternalProject().apply {
            name = directory.substringAfterLast('/')
            path = ":${directory.replace('/', ':')}"
            projectDir = workspace.resolve(directory).toFile()
        }

    private fun sourceSet(
        directory: Path,
        type: ExternalSystemSourceType = ExternalSystemSourceType.SOURCE,
        name: String = "main",
    ): DefaultExternalSourceSet {
        val directories = DefaultExternalSourceDirectorySet()
        directories.srcDirs = setOf(directory.toFile())
        return DefaultExternalSourceSet().also { sourceSet ->
            sourceSet.name = name
            sourceSet.addSource(type, directories)
        }
    }

    private fun root(workspace: Path): CanonicalWorkspaceRoot =
        refined(CanonicalWorkspaceRoot.fromCanonicalPath(workspace))

    private fun <T> refined(result: Refinement<T, *>): T =
        when (result) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> error("Expected a value: ${result.failure}")
        }
}
