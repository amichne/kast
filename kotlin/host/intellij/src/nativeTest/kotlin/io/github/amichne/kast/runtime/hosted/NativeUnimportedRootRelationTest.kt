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
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryRunQualification
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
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
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/**
 * Source created in an owned root after the import is on disk but in no index. The files here are written past the IDE,
 * as an editor or a build writes them, so only the coverage check can tell that a relation answer omits a use.
 */
class NativeUnimportedRootRelationTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testNewJavaRootRejectsEachRelationThatItsScopeHolds() =
        assertEachRelationNames("core/src/main/java", "repro/n/N.java", JAVA_USE)

    fun testNewKotlinRootOfAnEmptySourceSetRejectsEachRelationThatItsScopeHolds() =
        assertEachRelationNames("core/src/test/kotlin", "repro/T.kt", KOTLIN_USE)

    private fun assertEachRelationNames(root: String, file: String, use: String) = runBlocking {
        val base = prepare()
        for ((declaration, step) in RELATIONS + CALLBACK_RELATIONS) {
            val before = run(base, declaration, step)
            assertTrue("$step of $declaration before: $before", before is OperationOutcome.Complete)
        }

        val created = base.resolve(root).resolve(file)
        Files.createDirectories(created.parent)
        Files.writeString(created, use)

        for ((declaration, step) in RELATIONS) {
            assertNames(root, "$step of $declaration", run(base, declaration, step))
            val narrowed = run(base, declaration, step, directory = MAIN_KOTLIN)
            assertTrue("$step of $declaration in $MAIN_KOTLIN: $narrowed", narrowed is OperationOutcome.Complete)
        }
        // A caller or a callee answer reads callback evidence from the whole workspace: code inside a narrow scope can
        // run a lambda that the new source creates, so no scope excludes the new source here.
        for ((declaration, step) in CALLBACK_RELATIONS) {
            assertNames(root, "$step of $declaration", run(base, declaration, step))
            assertNames(root, "$step in $MAIN_KOTLIN", run(base, declaration, step, directory = MAIN_KOTLIN))
        }
    }

    private fun assertNames(
        root: String,
        relation: String,
        outcome: OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunRejection>,
    ) {
        val rejection = (outcome as? OperationOutcome.Rejected)?.reason as? QueryRunRejection.ExecutionRejected
        assertEquals(
            "$relation after: $outcome",
            QueryExecutionRejectionDocument.DISCOVERY_SOURCE_ROOT_NOT_IMPORTED,
            rejection?.reason,
        )
        assertEquals(listOf(root), rejection?.unimportedSourceRoots?.roots?.map { it.value })
    }

    /** Each run is one request, so each one starts its own coverage, as the Host does. */
    private suspend fun run(
        base: Path,
        declaration: String,
        step: (QueryExpansionScopeDocument) -> QueryStepDocument,
        directory: String = ".",
    ): OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunRejection> {
        val fixture = fixture(base)
        return fixture
            .protocol()
            .execute(
                request = request(declaration, step(expansion(directory))),
                lease = fixture.lease,
                budget = budget,
                policy = policy,
            )
    }

    private lateinit var files: List<VirtualFile>

    private fun fixture(base: Path): NativeScopedTraceFixture {
        val root = CanonicalWorkspaceRoot.fromCanonicalPath(base).traceRefined()
        val imported = base.resolve(MAIN_KOTLIN)
        return NativeScopedTraceFixture(
            project = project,
            root = root,
            model =
                model(
                    root = root,
                    sourceSet = "main",
                    kind = WorkspaceSourceRootKind.PRODUCTION,
                    roots = listOf(MAIN_KOTLIN, "core/src/main/java"),
                ),
            files = files,
            importedRoots = setOf(imported),
            vacantRoots =
                model(
                        root = root,
                        sourceSet = "test",
                        kind = WorkspaceSourceRootKind.TEST,
                        roots = listOf("core/src/test/kotlin"),
                    )
                    .sourceRoots,
        )
    }

    private fun model(
        root: CanonicalWorkspaceRoot,
        sourceSet: String,
        kind: WorkspaceSourceRootKind,
        roots: List<String>,
    ): WorkspaceSearchScopeModel {
        val base = Path.of(root.value)
        val compiled =
            WorkspaceSearchScopeModel.compile(
                root,
                ImportedWorkspaceModelState.COMPLETE,
                roots.map { sourceRoot ->
                    WorkspaceSourceRootBoundary(
                        ideaModuleName = module.name,
                        linkedBuildRoot = base,
                        gradleProjectPath = ":core",
                        sourceSetName = sourceSet,
                        sourceRoot = base.resolve(sourceRoot),
                        sourceKind = kind,
                        provenance = WorkspaceSourceRootProvenance.AUTHORED,
                    )
                },
            )
        return (compiled as WorkspaceSearchScopeModelCompilation.Compiled).model
    }

    private fun prepare(): Path {
        lateinit var root: Path
        ApplicationManager.getApplication().invokeAndWait {
            val base = getOrCreateProjectBaseDir()
            root = base.toNioPath()
            files =
                WriteCommandAction.writeCommandAction(project).compute<List<VirtualFile>, RuntimeException> {
                    val directory =
                        MAIN_KOTLIN.split('/').fold(base) { parent, name -> parent.createChildDirectory(this, name) }
                    listOf(directory.createChildData(this, "Cb.kt").also { it.setBinaryContent(SOURCE.toByteArray()) })
                }
            val sdk = JavaSdk.getInstance().createJdk("unimported-root-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.sdk = sdk
                model.addContentEntry(base).addSourceFolder(files.single().parent, false)
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return root
    }

    private fun expansion(directory: String) =
        QueryExpansionScopeDocument.Sources(
            sourceSets = null,
            directory = directory(directory),
            sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_AND_TEST,
            generatedSources = QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
        )

    private fun directory(path: String) = QueryDirectoryScopeDocument(text(path), QueryContainmentDocument.DESCENDANTS)

    /** The selection stays inside the imported root, so only the relation's own scope can meet the new one. */
    private fun request(declaration: String, step: QueryStepDocument) =
        QueryRunRequest.Run(
            from =
                QueryFromDocument.Symbols(
                    QueryMatchDocument.Name(
                        text(declaration),
                        SymbolDiscoveryMatchDocument.EXACT_NAME,
                        QueryLocalDeclarationsDocument.EXCLUDE,
                    ),
                    QueryScopeDocument(null, directory(MAIN_KOTLIN), null),
                    bounded(listOf(QueryDeclarationKindDocument.FUNCTION, QueryDeclarationKindDocument.CLASS)),
                ),
            steps = bounded(listOf(step)),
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
        const val MAIN_KOTLIN = "core/src/main/kotlin"
        const val SOURCE =
            "package repro\n" +
                "fun target(n: Int): Int = n + 1\n" +
                "fun hop1(): Int = target(1)\n" +
                "fun hop2(): Int = hop1()\n" +
                "interface Port { fun send(): Int }\n" +
                "class Mail : Port { override fun send(): Int = target(9) }\n"
        const val JAVA_USE = "package repro.n; public class N { int j() { return repro.CbKt.target(5); } }\n"
        const val KOTLIN_USE = "package repro\nclass Fake : Port { override fun send(): Int = target(7) }\n"

        fun related(relation: RelationKindDocument): (QueryExpansionScopeDocument) -> QueryStepDocument = { scope ->
            QueryStepDocument.Related(relation, scope)
        }

        val RELATIONS =
            listOf(
                "target" to related(RelationKindDocument.REFERENCES),
                "Port" to related(RelationKindDocument.IMPLEMENTATIONS),
                "Mail" to related(RelationKindDocument.SUPERS),
                "hop1" to
                    { scope: QueryExpansionScopeDocument ->
                        QueryStepDocument.Walk(RelationKindDocument.REFERENCES, expansionScope = scope)
                    },
            )

        val CALLBACK_RELATIONS =
            listOf(
                "hop1" to related(RelationKindDocument.CALLERS),
                "hop1" to related(RelationKindDocument.CALLEES),
                "hop1" to
                    { scope: QueryExpansionScopeDocument ->
                        QueryStepDocument.Walk(RelationKindDocument.CALLERS, expansionScope = scope)
                    },
            )
    }
}

private fun text(value: String) = ProtocolText.parse(value).traceRefined()

private fun <Value> bounded(values: List<Value>) = BoundedProtocolList.create(values).traceRefined()
