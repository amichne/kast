package io.github.amichne.kast.workspace.intellij.read.hosted

import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.NamedGradleModuleScopeCapture
import io.github.amichne.kast.workspace.intellij.read.NamedGradleSourceScope
import io.github.amichne.kast.workspace.intellij.read.UnreadSourceEvidence
import io.github.amichne.kast.workspace.intellij.read.gradleModule
import io.github.amichne.kast.workspace.intellij.read.gradleProjectIndex
import io.github.amichne.kast.workspace.intellij.read.sourceFolder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import org.jetbrains.plugins.gradle.model.DefaultExternalProject
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceDirectorySet
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** An endpoint keeps one captured scope for many reads. The disk can change between two of them without an event. */
class HostedSourceFileAdmissionTest {
    @TempDir lateinit var temporary: Path

    private val workspace by lazy { temporary.toRealPath() }

    private lateinit var scope: NamedGradleSourceScope

    @BeforeEach
    fun captureOnce() {
        scope = captured()
    }

    @Test
    fun `a read finds a source directory that appeared after the capture of the scope`() {
        assertEquals(emptyList<String>(), sites())

        file("app/src/main/groovy/G.groovy", "class G { Ledger l }")
        assertEquals(listOf("app/src/main/groovy/G.groovy"), sites())

        workspace.resolve("app/src/main/groovy/G.groovy").deleteExisting()
        assertEquals(emptyList<String>(), sites())
    }

    @Test
    fun `a read finds the declared directory of a source set without a module that appeared after the capture`() {
        file("app/src/release/kotlin/R.kt", "val r: Ledger? = null")

        assertEquals(listOf("app/src/release/kotlin/R.kt"), sites())
    }

    @Test
    fun `a read finds a submodule that became absent after the capture, and its later checkout`() {
        file(".gitmodules", "[submodule \"lib\"]\n\tpath = lib\n")
        Files.createDirectories(workspace.resolve("lib"))
        assertEquals(listOf("lib"), sites())

        file("lib/.git", "gitdir: ../.git/modules/lib\n")
        assertEquals(emptyList<String>(), sites())
    }

    /** The places that can hold a use of `Ledger`, as one new read with the kept scope finds them. */
    private fun sites(): List<String> =
        HostedSourceFileAdmission(scope, IntellijReadObservation.None) { emptyList() }
            .unread()
            .sites(
                workspace = scope.model.workspaceRoot,
                scope =
                    SymbolSearchScope.Workspace(
                        SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                        SymbolGeneratedSourcePolicy.EXCLUDE,
                        SymbolLibraryPolicy.EXCLUDE,
                    ),
                constraints = SymbolDiscoveryConstraints.None,
                evidence = UnreadSourceEvidence.Names(setOf("Ledger")),
            )
            .map { workspace.relativize(it.file).toString() }

    private fun file(name: String, text: String) = workspace.resolve(name).createParentDirectories().writeText(text)

    private fun captured(): NamedGradleSourceScope {
        val main = Files.createDirectories(workspace.resolve("app/src/main/kotlin"))
        val imported = sourceSet("main", main)
        val release = sourceSet("release", workspace.resolve("app/src/release/kotlin"))
        val projects = listOf(project("app", imported, release), project("lib"))
        return refined(
            NamedGradleModuleScopeCapture(
                    gradleProjectIndex(refined(CanonicalWorkspaceRoot.fromCanonicalPath(workspace)), projects)
                )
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
    }

    private fun project(directory: String, vararg sourceSets: DefaultExternalSourceSet) =
        DefaultExternalProject().apply {
            projectDir = workspace.resolve(directory).toFile()
            path = ":$directory"
            name = directory
            sourceSetModel.sourceSets = sourceSets.associateBy { it.name }
        }

    private fun sourceSet(name: String, directory: Path): DefaultExternalSourceSet {
        val sourceSet = DefaultExternalSourceSet()
        sourceSet.name = name
        val directories = DefaultExternalSourceDirectorySet()
        directories.srcDirs = setOf(directory.toFile())
        sourceSet.addSource(ExternalSystemSourceType.SOURCE, directories)
        return sourceSet
    }

    private fun <T> refined(result: Refinement<T, *>): T =
        when (result) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> error("Expected a value: ${result.failure}")
        }
}
