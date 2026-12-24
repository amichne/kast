package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckRequest
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanRequest
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeQuery
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeIntentDocument
import io.github.amichne.kast.protocol.contract.ChangePlanRejection
import io.github.amichne.kast.protocol.contract.ChangePlanRequest
import io.github.amichne.kast.protocol.contract.ProtocolText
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

    fun testReplaceBodyPlanNamesTheNewRoot() = runBlocking {
        val base = prepare()
        assertEquals(
            HostedChangePlanningFailure.Canonical(ChangePlanRejection.EXACT_SYMBOL_REQUIRED),
            replaceBody(base),
        )

        createSubclass(base)

        assertEquals(
            HostedChangePlanningFailure.Evidence(
                HostedPlanningEvidenceFailure.SourceRootsNotImported(listOf(NEW_ROOT))
            ),
            replaceBody(base),
        )
    }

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

    /** The target names no declaration, so with each root imported the plan stops at the target. */
    private suspend fun replaceBody(base: Path): HostedChangePlanningFailure {
        val intent = ChangeIntentDocument.ReplaceBody(text("not-a-reference"), text("{ return 2 }"))
        val planned = prepareHostedReplaceBody(project, context(base), ChangePlanRequest(intent))
        return (planned as Refinement.Rejected).failure
    }

    private fun services(context: HostedSemanticReadContext) =
        admitHostedSemanticServices(project, context).traceRefined()

    private lateinit var authority: LiveSemanticReadAuthority

    /** Each read is one request, so each one starts its own coverage, as the Host does. */
    private fun context(base: Path): HostedSemanticReadContext {
        val imported = base.resolve(MAIN_KOTLIN)
        return HostedReadPublicationFixture(
                model = model(base),
                sourceFiles = IntellijSemanticSourceFileAdmission { path, _, _ -> path.startsWith(imported) },
                authority = authority,
            )
            .context
    }

    private fun model(base: Path): WorkspaceSearchScopeModel {
        val compiled =
            WorkspaceSearchScopeModel.compile(
                CanonicalWorkspaceRoot.fromCanonicalPath(base).traceRefined(),
                ImportedWorkspaceModelState.COMPLETE,
                listOf(MAIN_KOTLIN, NEW_ROOT).map { sourceRoot ->
                    WorkspaceSourceRootBoundary(
                        ideaModuleName = module.name,
                        linkedBuildRoot = base,
                        gradleProjectPath = ":core",
                        sourceSetName = "main",
                        sourceRoot = base.resolve(sourceRoot),
                        sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                        provenance = WorkspaceSourceRootProvenance.AUTHORED,
                    )
                },
            )
        return (compiled as WorkspaceSearchScopeModelCompilation.Compiled).model
    }

    /** Written past the IDE, as an editor or a build writes it. */
    private fun createSubclass(base: Path) {
        val created = base.resolve(NEW_ROOT).resolve("repro/Square.kt")
        Files.createDirectories(created.parent)
        Files.writeString(created, "package repro\nclass Square : Shape\n")
    }

    private fun prepare(): Path {
        lateinit var root: Path
        ApplicationManager.getApplication().invokeAndWait {
            val base = getOrCreateProjectBaseDir()
            root = base.toNioPath()
            val directory =
                WriteCommandAction.writeCommandAction(project).compute<_, RuntimeException> {
                    MAIN_KOTLIN.split('/')
                        .fold(base) { parent, name -> parent.createChildDirectory(this, name) }
                        .also { it.createChildData(this, FILE).setBinaryContent(SOURCE.toByteArray()) }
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
        const val FILE = "Shape.kt"
        const val SOURCE =
            "package repro\n" +
                "sealed interface Shape\n" +
                "class Circle : Shape\n" +
                "fun name(shape: Shape): String = when (shape) { is Circle -> \"circle\" }\n"
    }
}
