package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckRequest
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanRequest
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeQuery
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeIntentDocument
import io.github.amichne.kast.protocol.contract.ChangePlanRequest
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.query.protocol.ExactSelectorIssuance
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidate
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySelection
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolResolutionRequest
import io.github.amichne.kast.symbol.contract.SymbolResolutionResult
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.LiveReadAuthorityFixture
import io.github.amichne.kast.workspace.contract.LiveSemanticReadAuthority
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.intellij.read.IntellijSemanticSourceFileAdmission
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadPublicationFixture
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * A new subclass of a sealed type is on disk in an owned root that the IDE never imported. The `when` in the imported
 * file is then not exhaustive, but the compiler of the IDE sees no error. Each test uses the services that the Host
 * composes, so a check of the imported directory alone, or an edit in it, must not call that file clean.
 */
class NativeUnimportedRootDiagnosticTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testCheckOfAnImportedDirectoryNamesTheNewRoot() = runBlocking {
        val base = prepare()
        val before = scan(base)
        assertTrue("before: $before", before is DiagnosticScanResult.Complete)
        assertEquals(emptyList<Any>(), (before as DiagnosticScanResult.Complete).page.facts)

        createSubclass(base)

        val after = scan(base)
        assertTrue("after: $after", after is DiagnosticScanResult.Qualified)
        val page = (after as DiagnosticScanResult.Qualified).page
        assertEquals(listOf(base.resolve(NEW_ROOT).toString()), page.unimportedRoots.map { it.value })
        assertEquals(1, page.analyzedFiles.size)
    }

    fun testCheckOfOneFileIsNotCompleteEvidence() = runBlocking {
        val base = prepare()
        val before = check(base)
        assertTrue("before: $before", before is DiagnosticCheckResult.Complete)

        createSubclass(base)

        val after = check(base)
        assertFalse("after: $after", after is DiagnosticCheckResult.Complete)
    }

    fun testCheckReportsTheErrorAfterTheRootIsImported() = runBlocking {
        val base = prepare()
        createSubclass(base)
        importNewRoot(base)

        val scanned = scan(base)
        assertTrue("scan: $scanned", scanned is DiagnosticScanResult.Complete)
        assertEquals(
            listOf(NOT_EXHAUSTIVE),
            (scanned as DiagnosticScanResult.Complete).page.facts.map { it.code.value },
        )
        assertEquals(listOf(NOT_EXHAUSTIVE), errorsOfOneFile(base))
    }

    /** The reference and the body are valid while each root is imported, so only the new root stops this edit. */
    fun testReplaceBodyWithARealReferenceNamesTheNewRoot() = runBlocking {
        val base = prepare()
        val target = reference(base)
        val before = replaceBody(base, target)
        assertTrue("before: $before", before is Refinement.Refined)

        createSubclass(base)

        assertEquals(refusedFor(NEW_ROOT), replaceBody(base, target))
    }

    /** The body that the test above refuses is wrong: the compiler reports it when the root is imported. */
    fun testReplacedBodyIsWrongAfterTheRootIsImported() = runBlocking {
        val base = prepare(CORRECT_SOURCE)
        createSubclass(base)
        importNewRoot(base)
        val planned = replaceBody(base, reference(base))
        assertTrue("planned: $planned", planned is Refinement.Refined)
        assertEquals(emptyList<String>(), errorsOfOneFile(base))

        write(base, CORRECT_SOURCE.replace(LABEL_BODY, NEW_BODY))

        assertEquals(listOf(NOT_EXHAUSTIVE), errorsOfOneFile(base))
    }

    /** A valid body that uses the new class is refused for the root, and is correct after the import. */
    fun testValidBodyThatUsesTheNewClassNeedsTheNewRoot() = runBlocking {
        val base = prepare(CORRECT_SOURCE)
        val target = reference(base)
        createSubclass(base)
        assertEquals(refusedFor(NEW_ROOT), replaceBody(base, target, SQUARE_BODY))

        importNewRoot(base)

        val planned = replaceBody(base, reference(base), SQUARE_BODY)
        assertTrue("planned: $planned", planned is Refinement.Refined)
        write(base, CORRECT_SOURCE.replace(LABEL_BODY, SQUARE_BODY))
        assertEquals(emptyList<String>(), errorsOfOneFile(base))
    }

    /** A build can create a generated root after the import. Its classes decide errors as authored ones do. */
    fun testCheckNamesANewGeneratedRoot() = runBlocking {
        val base = prepare()
        createSubclass(base, GENERATED_ROOT)

        val partial = scan(base)
        assertTrue("partial: $partial", partial is DiagnosticScanResult.Qualified)
        assertEquals(
            listOf(base.resolve(GENERATED_ROOT).toString()),
            (partial as DiagnosticScanResult.Qualified).page.unimportedRoots.map { it.value },
        )
        val checked = check(base)
        assertFalse("checked: $checked", checked is DiagnosticCheckResult.Complete)

        importNewRoot(base, GENERATED_ROOT)

        val scanned = scan(base)
        assertTrue("scan: $scanned", scanned is DiagnosticScanResult.Complete)
        assertEquals(listOf(NOT_EXHAUSTIVE), errorsOfOneFile(base))
    }

    fun testEditsNameANewGeneratedRoot() = runBlocking {
        val base = prepare(CORRECT_SOURCE)
        val target = reference(base)
        val replaced = replaceBody(base, target)
        assertTrue("replace-body: $replaced", replaced is Refinement.Refined)
        val added = addDeclaration(base, target)
        assertTrue("add-declaration: $added", added is Refinement.Refined)

        createSubclass(base, GENERATED_ROOT)

        assertEquals(refusedFor(GENERATED_ROOT), replaceBody(base, target))
        assertEquals(refusedFor(GENERATED_ROOT), addDeclaration(base, target))

        importNewRoot(base, GENERATED_ROOT)

        val afterImport = replaceBody(base, reference(base), SQUARE_BODY)
        assertTrue("after the import: $afterImport", afterImport is Refinement.Refined)
    }

    private fun refusedFor(root: String) =
        Refinement.Rejected(
            HostedChangePlanningFailure.Evidence(HostedPlanningEvidenceFailure.SourceRootsNotImported(listOf(root)))
        )

    private suspend fun scan(base: Path): DiagnosticScanResult {
        val context = context(base)
        val services = services(context)
        val query = DiagnosticScopeQuery.parse(context.authority, MAIN_KOTLIN).traceRefined()
        return services.diagnosticScans.scan(DiagnosticScanRequest.First(query), NativeScopedTraceFixture.resources)
    }

    private suspend fun check(base: Path): DiagnosticCheckResult {
        val context = context(base)
        val file = base.resolve(MAIN_KOTLIN).resolve(FILE)
        val scope = DiagnosticScope.fromCanonicalPaths(context.authority, listOf(file)).traceRefined()
        return services(context).diagnostics.check(DiagnosticCheckRequest(scope))
    }

    private suspend fun errorsOfOneFile(base: Path): List<String> {
        val checked = check(base)
        assertTrue("check: $checked", checked is DiagnosticCheckResult.Complete)
        return (checked as DiagnosticCheckResult.Complete).batch.facts.map { it.code.value }
    }

    private suspend fun replaceBody(base: Path, target: ProtocolText, body: String = NEW_BODY) =
        prepareHostedReplaceBody(
            project,
            context(base),
            ChangePlanRequest(ChangeIntentDocument.ReplaceBody(target, text(body))),
        )

    private suspend fun addDeclaration(base: Path, target: ProtocolText) =
        prepareHostedAddDeclaration(
            project,
            context(base),
            ChangePlanRequest(ChangeIntentDocument.AddDeclaration(target, text("fun other(): Int = 1"))),
        )

    /** The reference that a search of the imported directory gives for `label`. */
    private suspend fun reference(base: Path): ProtocolText {
        val context = context(base)
        val services = services(context)
        val selected =
            ReadAction.compute<SymbolDiscoverySelection, RuntimeException> {
                val file = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(base.resolve(FILE_PATH)))
                val declaration =
                    (PsiManager.getInstance(project).findFile(file) as KtFile)
                        .declarations
                        .filterIsInstance<KtNamedFunction>()
                        .single { it.name == "label" }
                val candidate =
                    SymbolDiscoveryCandidate.fromBoundary(
                            kind = SymbolDiscoveryKind.SYMBOL,
                            rawName = "label",
                            lease = context.authority,
                            nativePath = file.toNioPath(),
                            virtualFileUrl = file.url,
                            rawOffset = declaration.textRange.startOffset,
                        )
                        .traceRefined()
                SymbolDiscoverySelection.restore(context.authority, AUTHORED_SOURCE, candidate).traceRefined()
            }
        val resolved = services.exact.resolve(SymbolResolutionRequest(selected))
        assertTrue("resolved: $resolved", resolved is SymbolResolutionResult.Resolved)
        val issued = services.references.issueExact((resolved as SymbolResolutionResult.Resolved).symbol.selector)
        return (issued as ExactSelectorIssuance.Issued).selector
    }

    private fun services(context: HostedSemanticReadContext) =
        admitHostedSemanticServices(project, context).traceRefined()

    private lateinit var authority: LiveSemanticReadAuthority
    private val importedRoots = mutableSetOf(MAIN_KOTLIN)

    /** Each read is one request, so each one starts its own coverage, as the Host does. */
    private fun context(base: Path): HostedSemanticReadContext {
        val imported = importedRoots.map(base::resolve)
        return HostedReadPublicationFixture(
                model = model(base),
                sourceFiles = IntellijSemanticSourceFileAdmission { path, _, _ -> imported.any(path::startsWith) },
                authority = authority,
            )
            .context
    }

    private fun model(base: Path): WorkspaceSearchScopeModel {
        val compiled =
            WorkspaceSearchScopeModel.compile(
                CanonicalWorkspaceRoot.fromCanonicalPath(base).traceRefined(),
                ImportedWorkspaceModelState.COMPLETE,
                mapOf(
                        MAIN_KOTLIN to WorkspaceSourceRootProvenance.AUTHORED,
                        NEW_ROOT to WorkspaceSourceRootProvenance.AUTHORED,
                        GENERATED_ROOT to WorkspaceSourceRootProvenance.GENERATED,
                    )
                    .map { (sourceRoot, provenance) ->
                        WorkspaceSourceRootBoundary(
                            ideaModuleName = module.name,
                            linkedBuildRoot = base,
                            gradleProjectPath = ":core",
                            sourceSetName = "main",
                            sourceRoot = base.resolve(sourceRoot),
                            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                            provenance = provenance,
                        )
                    },
            )
        return (compiled as WorkspaceSearchScopeModelCompilation.Compiled).model
    }

    /** Written past the IDE, as an editor or a build writes it. */
    private fun createSubclass(base: Path, root: String = NEW_ROOT) {
        val created = base.resolve(root).resolve("repro/Square.kt")
        Files.createDirectories(created.parent)
        Files.writeString(created, "package repro\nclass Square : Shape\n")
    }

    /** The state after a new import: the module owns the root, and the IDE indexes it. */
    private fun importNewRoot(base: Path, root: String = NEW_ROOT) =
        ApplicationManager.getApplication().invokeAndWait {
            val created = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(base.resolve(root)))
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.contentEntries.single().addSourceFolder(created, false)
            }
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            importedRoots += root
        }

    private fun write(base: Path, source: String) =
        ApplicationManager.getApplication().invokeAndWait {
            val file = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(base.resolve(FILE_PATH)))
            WriteCommandAction.runWriteCommandAction(project) { file.setBinaryContent(source.toByteArray()) }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }

    private fun prepare(source: String = SOURCE): Path {
        lateinit var root: Path
        ApplicationManager.getApplication().invokeAndWait {
            val base = getOrCreateProjectBaseDir()
            root = base.toNioPath()
            val directory =
                WriteCommandAction.writeCommandAction(project).compute<_, RuntimeException> {
                    MAIN_KOTLIN.split('/')
                        .fold(base) { parent, name -> parent.createChildDirectory(this, name) }
                        .also { it.createChildData(this, FILE).setBinaryContent(source.toByteArray()) }
                }
            val sdk = JavaSdk.getInstance().createJdk("unimported-root-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.sdk = sdk
                model.addContentEntry(base).addSourceFolder(directory, false)
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        authority = LiveReadAuthorityFixture.create(CanonicalWorkspaceRoot.fromCanonicalPath(root).traceRefined())
        return root
    }

    private fun text(value: String) = ProtocolText.parse(value).traceRefined()

    private companion object {
        const val MAIN_KOTLIN = "core/src/main/kotlin"
        const val NEW_ROOT = "core/src/main/java"
        const val GENERATED_ROOT = "core/build/generated/ksp/main/kotlin"
        const val FILE = "Shape.kt"
        val AUTHORED_SOURCE =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_ONLY,
                SymbolGeneratedSourcePolicy.EXCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )
        const val FILE_PATH = "$MAIN_KOTLIN/$FILE"
        const val NOT_EXHAUSTIVE = "NO_ELSE_IN_WHEN"
        const val LABEL_BODY = "{ return \"shape\" }"
        const val NEW_BODY = "{ return when (shape) { is Circle -> \"circle\" } }"
        const val SQUARE_BODY = "{ return Square().toString() }"
        const val CORRECT_SOURCE =
            "package repro\n" +
                "sealed interface Shape\n" +
                "class Circle : Shape\n" +
                "fun label(shape: Shape): String $LABEL_BODY\n"
        const val SOURCE =
            CORRECT_SOURCE + "fun name(shape: Shape): String = when (shape) { is Circle -> \"circle\" }\n"
    }
}
