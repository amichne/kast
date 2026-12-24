package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CALLBACK_EFFECT_MANIFEST_FILE
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckSetDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.query.protocol.CanonicalQueryProtocol
import io.github.amichne.kast.relation.contract.CallbackSummaryCachePreparationPort
import io.github.amichne.kast.relation.intellij.DeclaredEffectSetCheck
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.budget
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.policy
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.resourceBytes
import io.github.amichne.kast.runtime.hosted.effects.admitDeclaredEffectSets
import io.github.amichne.kast.runtime.hosted.effects.bind
import io.github.amichne.kast.runtime.hosted.effects.declaredEffectSetCheck
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Files
import java.nio.file.Path

/** Compiled jars and attached source directories a set fixture adds to its module library. */
internal data class EffectSetLibraries(val classes: List<Path> = emptyList(), val sources: List<Path> = emptyList())

/** A one-module workspace with a set manifest, its set file, and the admission, binding and execution helpers. */
@Suppress("AbstractClassCanBeConcreteClass")
internal abstract class NativeDeclaredEffectSetFixtureTest : NativeSmartModeFixtureTest() {
    protected suspend fun bindingFailure(
        fixture: NativeScopedTraceFixture,
        sets: QueryDeclaredEffectSetsDocument = QueryDeclaredEffectSetsDocument.All,
    ): QueryDeclaredEffectSetFailureDocument {
        val selected = (request(sets).admitDeclaredEffectSets(fixture.workspacePath()) as Refinement.Refined).value
        val rejected = selected.bind(project, fixture.lease.workspaceRoot)
        assertTrue("Expected a binding rejection, received $rejected", rejected is Refinement.Rejected)
        return ((rejected as Refinement.Rejected).failure as QueryRunRejection.DeclaredEffectSetRejected).cause
    }

    /** The failure that rejects a run with this selection before any binding or execution. */
    protected fun admissionFailure(
        fixture: NativeScopedTraceFixture,
        sets: QueryDeclaredEffectSetsDocument,
    ): QueryDeclaredEffectSetFailureDocument {
        val rejected = request(sets).admitDeclaredEffectSets(fixture.workspacePath())
        assertTrue("Expected a set admission rejection, received $rejected", rejected is Refinement.Rejected)
        return ((rejected as Refinement.Rejected).failure as QueryRunRejection.DeclaredEffectSetRejected).cause
    }

    protected suspend fun complete(
        fixture: NativeScopedTraceFixture,
        summaries: CallbackSummaryCachePreparationPort = CallbackSummaryCachePreparationPort.Disabled,
        sets: QueryDeclaredEffectSetsDocument = QueryDeclaredEffectSetsDocument.All,
        output: QueryOutputDocument = NativeDeclaredEffectQuery.symbols,
        destination: QueryDirectoryScopeDocument = NativeDeclaredEffectQuery.directory(),
    ): QueryRunResult {
        val (protocol, admitted) = admit(fixture, summaries, sets, output, destination)
        val outcome = protocol.execute(request = admitted, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a complete answer under the set, received $outcome", outcome is OperationOutcome.Complete)
        return (outcome as OperationOutcome.Complete).evidence.payload
    }

    protected suspend fun admit(
        fixture: NativeScopedTraceFixture,
        summaries: CallbackSummaryCachePreparationPort = CallbackSummaryCachePreparationPort.Disabled,
        sets: QueryDeclaredEffectSetsDocument = QueryDeclaredEffectSetsDocument.All,
        output: QueryOutputDocument = NativeDeclaredEffectQuery.symbols,
        destination: QueryDirectoryScopeDocument = NativeDeclaredEffectQuery.directory(),
    ): Pair<CanonicalQueryProtocol, QueryRunRequest> {
        val query = request(sets, output, destination)
        val selected = (query.admitDeclaredEffectSets(fixture.workspacePath()) as Refinement.Refined).value
        val admitted = (selected.bind(project, fixture.lease.workspaceRoot) as Refinement.Refined).value
        return fixture.protocol(effects = admitted.effects, summaries = summaries) to admitted.request
    }

    protected suspend fun assertCallbackGraphUnproven(
        fixture: NativeScopedTraceFixture,
        request: QueryRunRequest,
        protocol: CanonicalQueryProtocol = fixture.protocol(),
    ): QueryRunRejection.CompletionUnproven {
        val outcome = protocol.execute(request = request, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a typed rejection, received $outcome", outcome is OperationOutcome.Rejected)
        val reason = (outcome as OperationOutcome.Rejected).reason as QueryRunRejection.CompletionUnproven
        assertEquals(QueryCompletionUnprovenReason.CALLBACK_GRAPH_UNPROVEN, reason.reason)
        return reason
    }

    protected fun NativeScopedTraceFixture.workspacePath(): Path = Path.of(lease.workspaceRoot.value)

    /** Each rule `kast declared-effects check` lists, by rule id in set and rule order; every set must have loaded. */
    protected suspend fun checkedRules(
        fixture: NativeScopedTraceFixture
    ): List<Pair<String, DeclaredEffectsCheckRuleBindingDocument>> {
        val result =
            when (val check = declaredEffectSetCheck(project, fixture.declaredEffectsCheckRead())) {
                is DeclaredEffectSetCheck.Applicable -> check.result
                is DeclaredEffectSetCheck.AlreadyAnswered -> check.result
                is DeclaredEffectSetCheck.Rejecting -> check.result
                is DeclaredEffectSetCheck.Unavailable -> error("sets check unavailable: ${check.cause}")
            }
        return result.sets.values.flatMap { set ->
            (set as DeclaredEffectsCheckSetDocument.Admitted).rules.values.map { it.id.value to it.binding }
        }
    }

    protected fun prepare(
        sources: List<Pair<String, String>>,
        set: String,
        libraries: EffectSetLibraries = EffectSetLibraries(),
    ): NativeScopedTraceFixture {
        lateinit var fixture: NativeScopedTraceFixture
        ApplicationManager.getApplication().invokeAndWait {
            val base = getOrCreateProjectBaseDir()
            val directory =
                WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                    base.createChildDirectory(this, "src").createChildDirectory(this, "backend-service-clients")
                }
            configureModule(base, directory, libraries)
            val files =
                WriteCommandAction.writeCommandAction(project).compute<List<VirtualFile>, RuntimeException> {
                    sources.map { (name, text) ->
                        val parent =
                            if ('/' in name) VfsUtil.createDirectoryIfMissing(directory, name.substringBeforeLast('/'))
                            else directory
                        parent.createChildData(this, name.substringAfterLast('/')).also {
                            it.setBinaryContent(text.toByteArray())
                        }
                    }
                }
            val sets = base.toNioPath().resolve("kast/effects").also(Files::createDirectories)
            val manifest = base.toNioPath().resolve(CALLBACK_EFFECT_MANIFEST_FILE)
            Files.write(manifest, resourceBytes("kast-declared-effects.json"))
            Files.write(sets.resolve("mocking.json"), resourceBytes(set))
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            val root = CanonicalWorkspaceRoot.fromCanonicalPath(base.toNioPath()).traceRefined()
            val model =
                WorkspaceSearchScopeModel.compile(
                    root,
                    ImportedWorkspaceModelState.COMPLETE,
                    listOf(
                        WorkspaceSourceRootBoundary(
                            ideaModuleName = module.name,
                            linkedBuildRoot = base.toNioPath(),
                            gradleProjectPath = ":effect-sets",
                            sourceSetName = "main",
                            sourceRoot = directory.toNioPath(),
                            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                            provenance = WorkspaceSourceRootProvenance.AUTHORED,
                        )
                    ),
                ) as WorkspaceSearchScopeModelCompilation.Compiled
            fixture = NativeScopedTraceFixture(project = project, root = root, model = model.model, files = files)
        }
        return fixture
    }

    private fun configureModule(base: VirtualFile, source: VirtualFile, libraries: EffectSetLibraries) {
        val sdk = JavaSdk.getInstance().createJdk("effect-set-jdk", System.getProperty("java.home"), false)
        registerTestProjectJdk(sdk)
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.sdk = sdk
            model.addContentEntry(base).addSourceFolder(source, false)
            val roots = model.moduleLibraryTable.createLibrary("effect-set-stdlib").modifiableModel
            val stdlib = Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar")
            roots.addRoot("jar://$stdlib!/", OrderRootType.CLASSES)
            libraries.classes.forEach { roots.addRoot("jar://$it!/", OrderRootType.CLASSES) }
            libraries.sources.forEach { directory ->
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory)
                roots.addRoot(VfsUtilCore.pathToUrl(directory.toString()), OrderRootType.SOURCES)
            }
            roots.commit()
        }
    }
}
