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
import io.github.amichne.kast.protocol.contract.QueryAbsentFactDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryModifierDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.QueryTypePositionDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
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

/** A query selects declarations by compiler facts, and one parameter list can seed a relation. */
class NativeSelectorFactsQueryTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testTheSuspendModifierSelectsBothSuspendFunctions() {
        val suspending = QueryPredicateDocument.Modifier(bounded(listOf(QueryModifierDocument.SUSPEND)))

        val rows = prepare().select(where(suspending))

        assertEquals(listOf("inBuilder", "loadUser"), rows.map { it.name?.value }.sortedBy { it })
        val facts = rows.associate { it.name?.value to it.facts?.types?.parameters?.value }
        assertEquals(mapOf("loadUser" to "()", "inBuilder" to "(sample.CoroutineScope)"), facts)
    }

    fun testOneParameterListGivesOnlyTheCallersOfItsOverload() {
        val fixture = prepare()
        for ((parameters, caller) in
            listOf(
                "(kotlin.String)" to "callsText",
                "(kotlin.String, kotlin.Int?)" to "callsBoth",
                "<T : sample.CoroutineScope>(T)" to "callsBounded",
                "<T>(T)" to "callsUnbounded",
                "<Other>(Other)" to "callsUnbounded",
            )) {
            val rows =
                fixture.select(
                    where(QueryPredicateDocument.Parameters(text(parameters))),
                    QueryStepDocument.Related(RelationKindDocument.CALLERS),
                )
            assertEquals(listOf(caller), rows.map { it.name?.value })
        }
    }

    fun testAnEmptyDeclarationLeavesOutTheFunctionWithATypeParameter() {
        val fixture = prepare()
        for ((parameters, names) in
            listOf("(kotlin.String)" to listOf("find", "findAs"), "<>(kotlin.String)" to listOf("find"))) {
            val rows = fixture.select(where(QueryPredicateDocument.Parameters(text(parameters))))
            assertEquals(parameters, names, rows.map { it.name?.value }.sortedBy { it })
        }
    }

    fun testNoOrderOfTheTypeParametersOfAClassLeavesOutItsMember() {
        val fixture = prepare()
        for (parameters in listOf("<K, V>(V, K)", "<V, K>(V, K)", "<A, B>(A, B)")) {
            val rows = fixture.select(where(QueryPredicateDocument.Parameters(text(parameters))))
            assertEquals(parameters, listOf("put"), rows.map { it.name?.value })
            assertEquals("<V, K>(V, K)", rows.single().facts?.types?.parameters?.value)
        }
    }

    fun testAnAbsentPartKeepsTheFunctionsWithoutIt() {
        val fixture = prepare()
        val long = where(QueryPredicateDocument.DeclaredType(QueryTypePositionDocument.RETURN, text("kotlin.Long")))
        val kept =
            mapOf(
                QueryAbsentFactDocument.ANNOTATION to listOf("extension", "inlined", "plain"),
                QueryAbsentFactDocument.MODIFIER to listOf("extension", "marked", "plain"),
                QueryAbsentFactDocument.RECEIVER to listOf("inlined", "marked", "plain"),
                QueryAbsentFactDocument.CONTEXT_PARAMETER to listOf("extension", "inlined", "marked", "plain"),
            )
        assertEquals(QueryAbsentFactDocument.entries.toSet(), kept.keys)
        for ((fact, names) in kept) {
            val rows = fixture.select(long, where(QueryPredicateDocument.None(fact)))
            assertEquals("$fact", names, rows.map { it.name?.value }.sortedBy { it })
        }
        val none = QueryAbsentFactDocument.entries.map { where(QueryPredicateDocument.None(it)) }
        assertEquals(listOf("plain"), fixture.select(listOf(long) + none).map { it.name?.value })
    }

    fun testANameThatIsNoClassIsAbsentWhenEveryOwnedRootIsImported() {
        val fixture = prepare()
        val unknown =
            listOf(annotated("sample.Late")) +
                listOf("(String)", "(T)", "(sample.CoroutineScope, () -> Strin)", "<T : Strin>(T)").map {
                    QueryPredicateDocument.Parameters(text(it))
                }
        for (predicate in unknown) {
            val outcome = fixture.execute(listOf(where(predicate)))
            assertEquals("$predicate", QueryExecutionRejectionDocument.PREDICATE_CLASS_ABSENT, rejection(outcome))
        }
    }

    fun testAnAliasOfAnAnnotationIsRefusedAndItsClassSelectsBothSpellings() {
        val fixture = prepare()

        val alias = fixture.execute(listOf(where(annotated("sample.Alias"))))

        assertEquals(QueryExecutionRejectionDocument.PREDICATE_CLASS_NOT_CANONICAL, rejection(alias))
        val rows = fixture.select(where(annotated("sample.Marker")))
        assertEquals(listOf("throughAlias", "throughClass"), rows.map { it.name?.value }.sortedBy { it })
    }

    fun testAnUnknownClassNamesTheRootThatNoImportCovers() {
        val fixture = prepare("Late.kt" to "package sample\nannotation class Late\n")

        val outcome = fixture.execute(listOf(where(annotated("sample.Late"))))

        assertEquals(QueryExecutionRejectionDocument.DISCOVERY_SOURCE_ROOT_NOT_IMPORTED, rejection(outcome))
        assertEquals(emptyList<Any>(), fixture.select(where(annotated("sample.CoroutineScope"))))
    }

    private fun annotated(name: String) = QueryPredicateDocument.Annotation(text(name))

    private fun rejection(outcome: OperationOutcome<*, *, *>): Any? =
        when (outcome) {
            is OperationOutcome.Rejected<*> -> (outcome.reason as? QueryRunRejection.ExecutionRejected)?.reason
            is OperationOutcome.Complete<*>,
            is OperationOutcome.Qualified<*, *> -> null
        }

    private fun NativeScopedTraceFixture.execute(steps: List<QueryStepDocument>) = runBlocking {
        protocol().execute(request = request(steps), lease = lease, budget = budget, policy = policy)
    }

    private fun where(predicate: QueryPredicateDocument) = QueryStepDocument.Where(predicate)

    private fun NativeScopedTraceFixture.select(vararg steps: QueryStepDocument) = select(steps.toList())

    private fun NativeScopedTraceFixture.select(
        steps: List<QueryStepDocument>
    ): List<QueryResultItemDocument.ExactSymbol> {
        val outcome = execute(steps)
        assertTrue(
            "Expected a complete query, received $outcome; failures=${observation.unexpectedFailures}",
            outcome is OperationOutcome.Complete,
        )
        return (outcome as OperationOutcome.Complete).evidence.payload.items.values.map {
            it as QueryResultItemDocument.ExactSymbol
        }
    }

    /** [late] is source under an owned root that was created after the import. */
    private fun prepare(vararg late: Pair<String, String>): NativeScopedTraceFixture {
        lateinit var fixture: NativeScopedTraceFixture
        ApplicationManager.getApplication().invokeAndWait {
            val base = getOrCreateProjectBaseDir()
            val directory = directory(base, "src")
            val lateRoots = late.map { (name, source) -> directory(base, "late").write(name, source).parent }
            val sdk = JavaSdk.getInstance().createJdk("selector-facts-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.sdk = sdk
                model.addContentEntry(base).addSourceFolder(directory, false)
            }
            val files = SOURCES.map { (name, text) -> directory.write(name, text) }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            val root = CanonicalWorkspaceRoot.fromCanonicalPath(base.toNioPath()).traceRefined()
            val model =
                WorkspaceSearchScopeModel.compile(
                    root,
                    ImportedWorkspaceModelState.COMPLETE,
                    (listOf(directory) + lateRoots).map { boundary(base, it) },
                ) as WorkspaceSearchScopeModelCompilation.Compiled
            fixture =
                NativeScopedTraceFixture(
                    project = project,
                    root = root,
                    model = model.model,
                    files = files,
                    importedRoots = setOf(directory.toNioPath()),
                )
        }
        return fixture
    }

    private fun directory(base: VirtualFile, name: String): VirtualFile =
        WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
            base.createChildDirectory(this, name).createChildDirectory(this, "backend-service-clients")
        }

    private fun VirtualFile.write(name: String, text: String): VirtualFile =
        WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
            createChildData(this, name).also { it.setBinaryContent(text.toByteArray()) }
        }

    private fun boundary(base: VirtualFile, directory: VirtualFile) =
        WorkspaceSourceRootBoundary(
            ideaModuleName = module.name,
            linkedBuildRoot = base.toNioPath(),
            gradleProjectPath = ":selector-facts",
            sourceSetName = "main",
            sourceRoot = directory.toNioPath(),
            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
            provenance = WorkspaceSourceRootProvenance.AUTHORED,
        )

    private fun request(steps: List<QueryStepDocument>) =
        QueryRunRequest.Run(
            from =
                QueryFromDocument.Symbols(
                    QueryMatchDocument.All,
                    QueryScopeDocument(
                        bounded(listOf(text("main"))),
                        QueryDirectoryScopeDocument(
                            text(NativeScopedTraceFixture.SOURCE_DIRECTORY),
                            QueryContainmentDocument.DESCENDANTS,
                        ),
                        null,
                    ),
                    bounded(listOf(QueryDeclarationKindDocument.FUNCTION)),
                ),
            steps = bounded(steps),
            output =
                QueryOutputDocument.Symbols(
                    bounded(listOf(QuerySymbolFieldDocument.NAME, QuerySymbolFieldDocument.FACTS))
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
                "Users.kt" to
                    """
                    package sample
                    interface CoroutineScope
                    fun <T> runBlocking(block: () -> T): T = block()
                    fun CoroutineScope.launch(block: () -> Unit) = block()
                    suspend fun loadUser(): Int = cachedUser()
                    fun cachedUser(): Int = runBlocking { 1 }
                    suspend fun inBuilder(scope: CoroutineScope) { scope.launch { blockingLeaf() } }
                    fun blockingLeaf(): Int = runBlocking { 2 }
                    """
                        .trimIndent(),
                "Overloads.kt" to
                    """
                    package sample
                    fun find(text: String): String = text
                    fun find(text: String, limit: Int?): String = text
                    class Box<K, V> { fun put(value: V, key: K): Int = 1 }
                    fun <T> findAs(text: String): String = text
                    fun callsText(): String = find("a")
                    fun callsBoth(): String = find("a", 1)
                    fun <T> pick(value: T): T = value
                    fun <T : CoroutineScope> pick(value: T): T = value
                    fun callsUnbounded(): String = pick("a")
                    fun callsBounded(scope: CoroutineScope): CoroutineScope = pick(scope)
                    """
                        .trimIndent(),
                "Marks.kt" to
                    """
                    package sample
                    annotation class Marker
                    typealias Alias = Marker
                    @Marker fun throughClass(): Int = 1
                    @Alias fun throughAlias(): Int = 1
                    """
                        .trimIndent(),
                "Absent.kt" to
                    """
                    package sample
                    annotation class Other
                    fun plain(): Long = 1
                    @Other fun marked(): Long = 1
                    inline fun inlined(): Long = 1
                    fun CoroutineScope.extension(): Long = 1
                    """
                        .trimIndent(),
            )
    }
}

private fun text(value: String) = ProtocolText.parse(value).traceRefined()

private fun <Value> bounded(values: List<Value>) = BoundedProtocolList.create(values).traceRefined()
