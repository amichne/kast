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
import io.github.amichne.kast.protocol.contract.PacksCheckPackDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPacksDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.query.protocol.CanonicalQueryProtocol
import io.github.amichne.kast.relation.contract.CallbackSummaryCachePreparationPort
import io.github.amichne.kast.relation.intellij.CallbackEffectPackCheck
import io.github.amichne.kast.runtime.hosted.NativePackQuery.budget
import io.github.amichne.kast.runtime.hosted.NativePackQuery.policy
import io.github.amichne.kast.runtime.hosted.NativePackQuery.request
import io.github.amichne.kast.runtime.hosted.NativePackQuery.resourceBytes
import io.github.amichne.kast.runtime.hosted.packs.admitCallbackEffectPacks
import io.github.amichne.kast.runtime.hosted.packs.bind
import io.github.amichne.kast.runtime.hosted.packs.callbackEffectPackCheck
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Files
import java.nio.file.Path

/** Compiled jars and attached source directories a pack fixture adds to its module library. */
internal data class PackLibraries(val classes: List<Path> = emptyList(), val sources: List<Path> = emptyList())

/** A one-module workspace with a pack manifest, its pack file, and the admission, binding and execution helpers. */
@Suppress("AbstractClassCanBeConcreteClass")
internal abstract class NativeCallbackEffectPackFixtureTest : NativeSmartModeFixtureTest() {
    protected suspend fun bindingFailure(
        fixture: NativeScopedTraceFixture,
        packs: QueryCallbackEffectPacksDocument = QueryCallbackEffectPacksDocument.All,
    ): QueryCallbackEffectPackFailureDocument {
        val selected = (request(packs).admitCallbackEffectPacks(fixture.workspacePath()) as Refinement.Refined).value
        val rejected = selected.bind(project, fixture.lease.workspaceRoot)
        assertTrue("Expected a binding rejection, received $rejected", rejected is Refinement.Rejected)
        return ((rejected as Refinement.Rejected).failure as QueryRunRejection.CallbackEffectPackRejected).cause
    }

    /** The failure that rejects a run with this selection before any binding or execution. */
    protected fun admissionFailure(
        fixture: NativeScopedTraceFixture,
        packs: QueryCallbackEffectPacksDocument,
    ): QueryCallbackEffectPackFailureDocument {
        val rejected = request(packs).admitCallbackEffectPacks(fixture.workspacePath())
        assertTrue("Expected a pack admission rejection, received $rejected", rejected is Refinement.Rejected)
        return ((rejected as Refinement.Rejected).failure as QueryRunRejection.CallbackEffectPackRejected).cause
    }

    protected suspend fun complete(
        fixture: NativeScopedTraceFixture,
        summaries: CallbackSummaryCachePreparationPort = CallbackSummaryCachePreparationPort.Disabled,
        packs: QueryCallbackEffectPacksDocument = QueryCallbackEffectPacksDocument.All,
        output: QueryOutputDocument = NativePackQuery.symbols,
        destination: QueryDirectoryScopeDocument = NativePackQuery.directory(),
    ): QueryRunResult {
        val (protocol, admitted) = admit(fixture, summaries, packs, output, destination)
        val outcome = protocol.execute(request = admitted, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a complete answer under the pack, received $outcome", outcome is OperationOutcome.Complete)
        return (outcome as OperationOutcome.Complete).evidence.payload
    }

    protected suspend fun admit(
        fixture: NativeScopedTraceFixture,
        summaries: CallbackSummaryCachePreparationPort = CallbackSummaryCachePreparationPort.Disabled,
        packs: QueryCallbackEffectPacksDocument = QueryCallbackEffectPacksDocument.All,
        output: QueryOutputDocument = NativePackQuery.symbols,
        destination: QueryDirectoryScopeDocument = NativePackQuery.directory(),
    ): Pair<CanonicalQueryProtocol, QueryRunRequest> {
        val query = request(packs, output, destination)
        val selected = (query.admitCallbackEffectPacks(fixture.workspacePath()) as Refinement.Refined).value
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

    /** Each rule `kast packs check` lists, by rule id in pack and rule order; every pack must have loaded. */
    protected suspend fun checkedRules(
        fixture: NativeScopedTraceFixture
    ): List<Pair<String, PacksCheckRuleBindingDocument>> {
        val result =
            when (val check = callbackEffectPackCheck(project, fixture.packsCheckRead())) {
                is CallbackEffectPackCheck.Applicable -> check.result
                is CallbackEffectPackCheck.CompilerProven -> check.result
                is CallbackEffectPackCheck.Rejecting -> check.result
                is CallbackEffectPackCheck.Unavailable -> error("packs check unavailable: ${check.cause}")
            }
        return result.packs.values.flatMap { pack ->
            (pack as PacksCheckPackDocument.Admitted).rules.values.map { it.id.value to it.binding }
        }
    }

    protected fun prepare(
        sources: List<Pair<String, String>>,
        pack: String,
        libraries: PackLibraries = PackLibraries(),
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
            val packs = base.toNioPath().resolve("kast/packs").also(Files::createDirectories)
            Files.write(base.toNioPath().resolve(CALLBACK_EFFECT_MANIFEST_FILE), resourceBytes("kast-packs.json"))
            Files.write(packs.resolve("mocking.json"), resourceBytes(pack))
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
                            gradleProjectPath = ":effect-packs",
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

    private fun configureModule(base: VirtualFile, source: VirtualFile, libraries: PackLibraries) {
        val sdk = JavaSdk.getInstance().createJdk("effect-pack-jdk", System.getProperty("java.home"), false)
        registerTestProjectJdk(sdk)
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.sdk = sdk
            model.addContentEntry(base).addSourceFolder(source, false)
            val roots = model.moduleLibraryTable.createLibrary("effect-pack-stdlib").modifiableModel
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
