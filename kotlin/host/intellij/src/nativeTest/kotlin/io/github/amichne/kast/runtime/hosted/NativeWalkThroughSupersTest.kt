package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.ReturnedByteLimit
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryPackageScopeDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.QueryWalkDispatchDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.contract.QueryBudget
import io.github.amichne.kast.query.contract.QueryByteLimit
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import kotlinx.coroutines.runBlocking

/** A CALLERS walk from an implementation crosses its interface only when the walk asks for it. */
class NativeWalkThroughSupersTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testDeclaredWalkFindsNoCallerOfAnImplementationCalledThroughItsInterface() {
        assertEquals(emptyList<String>(), walk(QueryWalkDispatchDocument.DECLARED))
    }

    fun testWalkThroughSupersReachesTheControllerThroughTheInterface() {
        assertEquals(
            listOf("consumer.api.Controller.handle", "consumer.api.SessionProcessor.process"),
            walk(QueryWalkDispatchDocument.THROUGH_SUPERS),
        )
    }

    private fun walk(dispatch: QueryWalkDispatchDocument): List<String> = runBlocking {
        val fixture = prepare()
        val outcome =
            fixture
                .protocol()
                .execute(request = request(dispatch), lease = fixture.lease, budget = budget, policy = policy)
        assertTrue(
            "Expected a complete walk, received $outcome; failures=${fixture.observation.unexpectedFailures}",
            outcome is OperationOutcome.Complete,
        )
        (outcome as OperationOutcome.Complete)
            .evidence
            .payload
            .items
            .values
            .map { declaredIdentity(checkNotNull((it as QueryResultItemDocument.ExactSymbol).signature)) }
            .sorted()
    }

    private fun prepare(): NativeScopedTraceFixture {
        lateinit var fixture: NativeScopedTraceFixture
        ApplicationManager.getApplication().invokeAndWait {
            val base = getOrCreateProjectBaseDir()
            val directory =
                WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                    base.createChildDirectory(this, "src").createChildDirectory(this, "backend-service-clients")
                }
            val sdk = JavaSdk.getInstance().createJdk("walk-supers-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.sdk = sdk
                model.addContentEntry(base).addSourceFolder(directory, false)
            }
            val files =
                WriteCommandAction.writeCommandAction(project).compute<List<VirtualFile>, RuntimeException> {
                    SOURCES.map { (name, text) ->
                        directory.createChildData(this, name).also { it.setBinaryContent(text.toByteArray()) }
                    }
                }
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
                            gradleProjectPath = ":walk-supers",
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

    private val directory =
        QueryDirectoryScopeDocument(
            text(NativeScopedTraceFixture.SOURCE_DIRECTORY),
            QueryContainmentDocument.DESCENDANTS,
        )

    private fun request(dispatch: QueryWalkDispatchDocument) =
        QueryRunRequest.Run(
            from =
                QueryFromDocument.Symbols(
                    QueryMatchDocument.Name(
                        text("process"),
                        SymbolDiscoveryMatchDocument.EXACT_NAME,
                        QueryLocalDeclarationsDocument.EXCLUDE,
                    ),
                    QueryScopeDocument(
                        bounded(listOf(text("main"))),
                        directory,
                        QueryPackageScopeDocument(text("consumer.impl"), QueryContainmentDocument.DIRECT),
                    ),
                    bounded(listOf(QueryDeclarationKindDocument.FUNCTION)),
                ),
            steps =
                bounded(
                    listOf(
                        QueryStepDocument.Walk(
                            RelationKindDocument.CALLERS,
                            expansionScope =
                                QueryExpansionScopeDocument.Sources(
                                    sourceSets = bounded(listOf(text("main"))),
                                    directory = directory,
                                    sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY,
                                    generatedSources = QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
                                ),
                            dispatch = dispatch,
                        )
                    )
                ),
            output =
                QueryOutputDocument.Symbols(
                    bounded(listOf(QuerySymbolFieldDocument.NAME, QuerySymbolFieldDocument.SIGNATURE))
                ),
            execution =
                QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
            executionBudget =
                ExecutionBudgetDocument(
                    maxElapsedMillis = NativeScopedTraceFixture.resources.elapsedTimeLimit,
                    maxWorkUnits = NativeScopedTraceFixture.resources.workUnitLimit,
                    maxResults = NativeScopedTraceFixture.resources.resultLimit,
                    maxReturnedBytes = ReturnedByteLimit.parse(NativeScopedTraceFixture.RETURNED_BYTES).traceRefined(),
                ),
        )

    private val budget =
        QueryBudget(
            NativeScopedTraceFixture.resources,
            QueryByteLimit.parse(NativeScopedTraceFixture.RETURNED_BYTES).traceRefined(),
        )
    private val policy =
        QueryInvocationPolicy(
            previewRows = NativeScopedTraceFixture.resources.resultLimit,
            previewBytesLimit = budget.returnedBytes,
            retainedBytes = QueryByteLimit.parse(32_000_000L).traceRefined(),
            previewBytes = CanonicalQueryCliDocuments::previewBytes,
        )

    private companion object {
        val SOURCES =
            listOf(
                "Api.kt" to
                    "package consumer.api\n" +
                        "interface SessionProcessor { fun process(): String }\n" +
                        "class Controller(private val processor: SessionProcessor) {\n" +
                        "    fun handle() = processor.process()\n" +
                        "}\n",
                "Impl.kt" to
                    "package consumer.impl\n" +
                        "import consumer.api.SessionProcessor\n" +
                        "class SessionProcessorImpl : SessionProcessor {\n" +
                        "    override fun process() = \"revived\"\n" +
                        "}\n",
            )
    }
}

private fun text(value: String) = ProtocolText.parse(value).traceRefined()

private fun <Value> bounded(values: List<Value>) = BoundedProtocolList.create(values).traceRefined()
