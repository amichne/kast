package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.vfs.VirtualFile
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryEvidenceSummaryState
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateFailureDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QuerySetOperandDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySubqueryDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import kotlinx.coroutines.runBlocking

/** One document finds the functions that no test calls, with compiler-resolved calls on its right side. */
class NativeSubqueryTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testOneDocumentFindsTheFunctionsThatNoTestCalls() = runBlocking {
        val fixture = fixture(mapOf("shop/main/Orders.kt" to ORDERS, "shop/test/OrdersTest.kt" to TESTS))
        val anti = fixture.names(QueryStepDocument.Join(QueryJoinModeDocument.Anti, tested))
        assertEquals(listOf("refund"), anti)
        assertEquals(listOf("refund"), fixture.names(QueryStepDocument.Difference(tested)))
        assertEquals(listOf("cancel", "pay"), fixture.names(QueryStepDocument.Intersect(tested)))
    }

    fun testAnUnprovenSubqueryIsNoEvidenceOfAbsence() = runBlocking {
        val hidden = TESTS + "\nfun keptTest(keep: (() -> Unit) -> Unit) { keep { refund() } }\n"
        val fixture = fixture(mapOf("shop/main/Orders.kt" to ORDERS, "shop/test/OrdersTest.kt" to hidden))
        val outcome = fixture.answer(QueryStepDocument.Join(QueryJoinModeDocument.Anti, tested))
        assertEquals(
            QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE),
            (outcome as OperationOutcome.Rejected).reason,
        )
    }

    fun testTheCallFilterFindsCallsThatNoCallerOwns() = runBlocking {
        val kept = "\nfun keptTest(keep: (() -> Unit) -> Unit) { keep { cancel(\"kept\") } }\nval started = pay()\n"
        val references = "\nval later = ::refund\n/** See [refund]. */\nfun reprice(price: Int) = price\n"
        val orders = ORDERS + "\nfun reprice() = Unit\n"
        val tests = "package shop\nimport shop.refund as pays\n$kept$references" + "fun repriceTest() = reprice(1)\n"
        val fixture = fixture(mapOf("shop/main/Orders.kt" to orders, "shop/test/OrdersTest.kt" to tests))
        assertEquals(listOf("refund", "reprice"), fixture.names(untested))
    }

    fun testTheCallFilterDoesNotProveThatNothingConvertsToAString() = runBlocking {
        val orders = "package shop\nclass Order { override fun toString() = \"order\" }\nfun refund() = Unit\n"
        val tests = "package shop\nfun textTest(order: Order) = \"\$order\"\n"
        val fixture = fixture(mapOf("shop/main/Orders.kt" to orders, "shop/test/OrdersTest.kt" to tests))
        val reason = (fixture.answer(untested) as OperationOutcome.Rejected).reason
        val summary =
            ((reason as QueryRunRejection.CompletionUnproven).evidence as QueryCompletionEvidenceDocument.Retained)
                .originalEvidenceSummary
        val captured = (summary as QueryEvidenceSummaryState.Captured).summary
        assertEquals(
            listOf(QueryPredicateFailureDocument.CALLS_OF_TO_STRING_UNPROVEN),
            captured.predicateReasons.values,
        )
    }

    private suspend fun NativeScopedTraceFixture.answer(step: QueryStepDocument) =
        protocol()
            .execute(
                request = run(step),
                lease = lease,
                budget = NativePacketQueryServices.budget,
                policy = policy,
            )

    private suspend fun NativeScopedTraceFixture.names(step: QueryStepDocument): List<String> =
        when (val outcome = answer(step)) {
            is OperationOutcome.Complete ->
                outcome.evidence.payload.items.values
                    .map { checkNotNull((it as QueryResultItemDocument.ExactSymbol).name).value }
                    .sorted()
            is OperationOutcome.Qualified -> error("Partial answer: ${outcome.qualification}")
            is OperationOutcome.Rejected -> error("Rejected: ${outcome.reason}")
        }

    private fun fixture(sources: Map<String, String>): NativeScopedTraceFixture {
        lateinit var sdk: Sdk
        lateinit var base: VirtualFile
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("subquery-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
            base =
                WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                    getOrCreateProjectBaseDir().createChildDirectory(this, "subquery")
                }
        }
        return NativeSourceContextFixture(project = project, base = base, module = module, sdk = sdk)
            .prepare(sources)
            .first
    }
}

private val ORDERS =
    """
    package shop
    fun pay() = Unit
    fun cancel(id: String) = Unit
    fun refund() = Unit
    """
        .trimIndent()

private val TESTS =
    """
    package shop
    fun payTest() = pay()
    fun cancelTest() { cancel("one") }
    """
        .trimIndent()

private val policy =
    QueryInvocationPolicy(
        previewRows = NativeScopedTraceFixture.resources.resultLimit,
        previewBytesLimit = NativePacketQueryServices.budget.returnedBytes,
        retainedBytes = NativePacketQueryServices.budget.returnedBytes,
        previewBytes = CanonicalQueryCliDocuments::previewBytes,
    )

private val tested =
    QuerySetOperandDocument.Query(
        QuerySubqueryDocument.create(
                functions("src/shop/test"),
                packetQueryList(
                    listOf(
                        QueryStepDocument.Related(RelationKindDocument.CALLEES, QueryExpansionScopeDocument.Workspace)
                    )
                ),
            )
            .packetQueryRefined()
    )

private val untested =
    QueryStepDocument.Where(
        QueryPredicateDocument.NotCalledIn(
            QueryExpansionScopeDocument.Sources(
                sourceSets = null,
                directory = below("src/shop/test"),
                sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_AND_TEST,
                generatedSources = QueryDiscoveryInclusionPolicyDocument.INCLUDE,
            )
        )
    )

private fun below(directory: String) =
    QueryDirectoryScopeDocument(packetQueryText(directory), QueryContainmentDocument.DESCENDANTS)

private fun functions(directory: String) =
    QueryFromDocument.Symbols(
        QueryMatchDocument.All,
        QueryScopeDocument(sourceSets = null, directory = below(directory), packageName = null),
        packetQueryList(listOf(QueryDeclarationKindDocument.FUNCTION)),
    )

private fun run(step: QueryStepDocument) =
    QueryRunRequest.Run(
        from = functions("src/shop/main"),
        steps = packetQueryList(listOf(step)),
        output = QueryOutputDocument.Symbols(packetQueryList(listOf(QuerySymbolFieldDocument.NAME))),
        execution =
            QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
    )
