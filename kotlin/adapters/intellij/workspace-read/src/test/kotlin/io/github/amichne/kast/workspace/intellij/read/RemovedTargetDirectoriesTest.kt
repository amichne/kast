package io.github.amichne.kast.workspace.intellij.read

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind.PRODUCTION
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind.TEST
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.plugins.gradle.model.DefaultExternalProject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Real directories on disk. The import of a target that a build keeps shows where a removed target has its source. */
class RemovedTargetDirectoriesTest {
    @Test
    fun `a directory with the layout of an imported source set is unread`(@TempDir dir: Path) {
        val build = Build(dir.toRealPath())
        build.directories("app/common/src", "app/common/test", "app/posix/src", "app/posix/test", "app/posix/interop")
        val common = build.imported("app", Declared("commonMain", "common/src", PRODUCTION))
        val test = build.imported("app", Declared("commonTest", "common/test", TEST))

        assertEquals(
            listOf(
                Found("app/posix/src", "posixMain", PRODUCTION),
                Found("app/posix/test", "posixTest", TEST),
            ),
            build.removed(MULTIPLATFORM, common, test),
        )
    }

    @Test
    fun `the name of a source set tells if a directory holds tests`(@TempDir dir: Path) {
        val build = Build(dir.toRealPath())
        build.directories("app/code/commonMain", "app/code/commonTest", "app/code/iosMain", "app/code/iosTest")
        val common = build.imported("app", Declared("commonMain", "code/commonMain", PRODUCTION))
        val test = build.imported("app", Declared("commonTest", "code/commonTest", TEST))

        assertEquals(
            listOf(Found("app/code/iosMain", "iosMain", PRODUCTION), Found("app/code/iosTest", "iosTest", TEST)),
            build.removed(MULTIPLATFORM, common, test),
        )
    }

    @Test
    fun `the layout holds for a project of the build that lost all its targets`(@TempDir dir: Path) {
        val build = Build(dir.toRealPath())
        build.directories("app/jvm/src", "curl/desktop/src", "tool/desktop/src")
        val jvm = build.imported("app", Declared("jvmMain", "jvm/src", PRODUCTION))
        val main = build.imported("tool", Declared("main", "src/main/kotlin", PRODUCTION))

        assertEquals(
            listOf(Found("curl/desktop/src", "desktopMain", PRODUCTION)),
            build.removed(MULTIPLATFORM + ("tool" to GradleProjectSourceModel.WHOLE), jvm, main),
        )
    }

    @Test
    fun `another project, the build directory and imported source are not unread`(@TempDir dir: Path) {
        val build = Build(dir.toRealPath())
        build.directories("app/jvm/src", "app/build/src", "app/sample/src", "app/nested/src/main/kotlin", "app/own/src")
        Files.createFile(dir.toRealPath().resolve("app/sample/settings.gradle"))
        val jvm = build.imported("app", Declared("jvmMain", "jvm/src", PRODUCTION))
        val own = build.imported("app", Declared("ownMain", "own/src/kotlin", PRODUCTION))
        val nested = build.imported("app/nested", Declared("main", "src/main/kotlin", PRODUCTION))

        assertEquals(emptyList<Found>(), build.removed(MULTIPLATFORM, jvm, own, nested))
    }

    @Test
    fun `a source set directory with no layout and generated source show nothing`(@TempDir dir: Path) {
        val build = Build(dir.toRealPath())
        build.directories("app/common", "app/docs", "app/gen/common/src", "app/gen/posix/src")
        val flat = build.imported("app", Declared("commonMain", "common", PRODUCTION))
        val generated =
            build
                .imported("app", Declared("commonMain", "gen/common/src", PRODUCTION))
                .copy(provenance = WorkspaceSourceRootProvenance.GENERATED)

        assertEquals(emptyList<Found>(), build.removed(MULTIPLATFORM, flat, generated))
    }

    /** One directory of a source set in the import, below its project. */
    private data class Declared(val sourceSet: String, val directory: String, val kind: WorkspaceSourceRootKind)

    private data class Found(val directory: String, val sourceSet: String, val kind: WorkspaceSourceRootKind)

    private class Build(private val root: Path) {
        private val projects =
            gradleProjectIndex(
                    (CanonicalWorkspaceRoot.fromCanonicalPath(root) as Refinement.Refined).value,
                    listOf("app", "app/nested", "curl", "tool").map(::external),
                )
                .selectedProjects()

        fun directories(vararg paths: String) = paths.forEach { Files.createDirectories(root.resolve(it)) }

        fun imported(project: String, declared: Declared): WorkspaceSourceRootBoundary =
            project(project)
                .unreadDirectory(declared.sourceSet, root.resolve(project).resolve(declared.directory), declared.kind)

        fun removed(
            read: Map<String, GradleProjectSourceModel>,
            vararg imported: WorkspaceSourceRootBoundary,
        ): List<Found> =
            removedTargetDirectories(
                    projects = projects,
                    read = read.mapKeys { (name, _) -> project(name).directory },
                    imported =
                        imported.map { source ->
                            ImportedProjectRoots(
                                project = projects.single { it.project.path == source.gradleProjectPath },
                                code = listOf(source),
                                excluded = emptySet(),
                            )
                        },
                )
                .map { Found(root.relativize(it.sourceRoot).toString(), it.sourceSetName, it.sourceKind) }

        private fun project(name: String): CachedGradleProject = projects.single {
            it.project.projectDir.toPath() == root.resolve(name)
        }

        private fun external(directory: String) =
            DefaultExternalProject().apply {
                name = directory.substringAfterLast('/')
                path = ":$name"
                projectDir = root.resolve(directory).toFile()
                buildDir = root.resolve(directory).resolve("build").toFile()
            }
    }

    private companion object {
        val MULTIPLATFORM = mapOf("app" to GradleProjectSourceModel.MULTIPLATFORM)
    }
}
