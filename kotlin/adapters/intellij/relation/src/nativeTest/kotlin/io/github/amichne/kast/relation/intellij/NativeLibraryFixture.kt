package io.github.amichne.kast.relation.intellij

import com.intellij.codeInsight.ExternalAnnotationsManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.relation.contract.RelationAcceptedCompleteness
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlinx.coroutines.runBlocking

/** A compiled declaration of a library is the subject of a read of the workspace. */
abstract class NativeLibraryFixture : NativeReferenceFixtureTest() {
    override fun runInDispatchThread() = false

    override fun setUpProject() {
        super.setUpProject()
        // The class-file mirror can initialize this application-lifetime default-project service.
        ExternalAnnotationsManager.getInstance(ProjectManager.getInstance().defaultProject)
    }

    protected fun RelationBatch.offsets(): List<Int> =
        referenceOccurrences.map { it.occurrence.range.startInclusive }.sorted()

    protected fun NativeReferenceFixture.complete(
        meaning: RelationMeaning,
        subject: () -> PsiNamedElement,
    ): RelationBatch {
        val read = read(meaning, subject = subject)
        assertTrue("Expected a complete $meaning read, received $read", read is RelationCompilation.Complete)
        return (read as RelationCompilation.Complete).batch
    }

    protected fun NativeReferenceFixture.read(
        meaning: RelationMeaning,
        accepted: RelationAcceptedCompleteness = RelationAcceptedCompleteness.PARTIAL,
        boundary: RelationSearchBoundary = RelationSearchBoundary.WORKSPACE_EXPANSION,
        subject: () -> PsiNamedElement,
    ): RelationCompilation = runBlocking {
        val selected = readAction { libraryRequest(meaning, boundary, subject()).accepting(accepted) }
        IntellijRelationCompilerQuery()
            .read(
                project = project,
                currentLease = selected.subject.lease,
                request = selected,
                modelCompilation = model,
            )
    }

    private fun NativeReferenceFixture.libraryRequest(
        meaning: RelationMeaning,
        boundary: RelationSearchBoundary,
        subject: PsiNamedElement,
    ): RelationRequest {
        val projection = defaultLimitProjection(project, request.subject.lease.workspaceRoot)
        val evidence = (projection.project(subject) as IntellijRelationDeclarationProjection.Projected).evidence
        assertTrue("The subject must be binary", evidence.file is SymbolDiscoveryFileIdentity.External)
        val endpoint =
            RelationEndpoint.resolve(
                lease = request.subject.lease,
                scope =
                    SymbolSearchScope.Workspace(
                        SymbolSourceKindPolicy.PRODUCTION_ONLY,
                        SymbolGeneratedSourcePolicy.EXCLUDE,
                        SymbolLibraryPolicy.INCLUDE,
                    ),
                evidence = evidence,
                constraints = request.searchConstraints,
            )
        return RelationRequest.start(
            subject = endpoint.nativeRefined(),
            meaning = meaning,
            budget = request.budget,
            boundary = boundary,
        )
    }

    /** Compiles the Java [sources], and writes `library.jar` beside `library-sources.jar`. */
    protected fun compiledLibrary(sources: Map<String, String>): Path {
        val root = createTempDirectory().toPath()
        val written = Files.createDirectories(root.resolve("sources/library"))
        val classes = Files.createDirectories(root.resolve("classes"))
        val files = sources.map { (name, text) -> Files.writeString(written.resolve(name), text) }
        val compiler = ToolProvider.getSystemJavaCompiler()
        compiler.getStandardFileManager(null, null, null).use { manager ->
            val units = manager.getJavaFileObjectsFromPaths(files)
            assertTrue(compiler.getTask(null, manager, null, listOf("-d", classes.toString()), null, units).call())
        }
        archive(root.resolve("library.jar"), classes)
        archive(root.resolve("library-sources.jar"), root.resolve("sources"))
        return root
    }

    private fun archive(target: Path, directory: Path) {
        val files = Files.walk(directory).use { found -> found.filter(Files::isRegularFile).sorted().toList() }
        JarOutputStream(Files.newOutputStream(target)).use { output ->
            for (file in files) {
                output.putNextEntry(JarEntry(directory.relativize(file).joinToString("/")))
                Files.copy(file, output)
                output.closeEntry()
            }
        }
        checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target))
    }
}
