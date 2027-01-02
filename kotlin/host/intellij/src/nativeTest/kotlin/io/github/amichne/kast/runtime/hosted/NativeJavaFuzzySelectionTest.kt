package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryCompletionCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import kotlinx.coroutines.runBlocking

/**
 * A fuzzy name reads Kotlin declarations only. Java source inside its scope leaves the answer unproven; Java source
 * outside its scope, or a kind Java cannot declare, keeps it complete. An ALL selection reads the Java source itself.
 */
class NativeJavaFuzzySelectionTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testFuzzyNameOverJavaSourceIsUnproven() = runBlocking {
        val fixture = prepare()
        assertEquals(Rows.Unproven, fixture.rows(fuzzy("Bean", "src/legacy")))
        assertEquals(Rows.Unproven, fixture.rows(fuzzy("Mixed", "src/mixed")))
    }

    fun testFuzzyNameOverKotlinOnlySourceStaysComplete() = runBlocking {
        val fixture = prepare()
        // Java source elsewhere in the same module is outside this scope.
        assertEquals(Rows.Complete(setOf("Consumer")), fixture.rows(fuzzy("Consumer", "src/app")))
    }

    fun testFuzzyNameForAKindJavaCannotDeclareStaysComplete() = runBlocking {
        val fixture = prepare()
        assertEquals(
            Rows.Complete(emptySet()),
            fixture.rows(fuzzy("Bean", "src/legacy", QueryDeclarationKindDocument.TYPE_ALIAS)),
        )
    }

    fun testAllSelectionIncludesJavaDeclarations() = runBlocking {
        val fixture = prepare()
        assertEquals(
            Rows.Complete(setOf("MixedKotlin", "MixedJava")),
            fixture.rows(all("src/mixed", QueryDeclarationKindDocument.CLASS)),
        )
    }

    private sealed interface Rows {
        data class Complete(val names: Set<String>) : Rows

        data object Unproven : Rows
    }

    private suspend fun NativeScopedTraceFixture.rows(request: QueryRunRequest.Run): Rows =
        when (
            val outcome =
                protocol()
                    .execute(
                        request = request,
                        lease = lease,
                        budget = NativePacketQueryServices.budget,
                        policy = policy,
                    )
        ) {
            is OperationOutcome.Complete ->
                Rows.Complete(
                    outcome.evidence.payload.items.values
                        .map { checkNotNull((it as QueryResultItemDocument.ExactSymbol).name).value }
                        .toSet()
                )
            is OperationOutcome.Rejected -> {
                val coverage = (outcome.reason as QueryRunRejection.CompletionUnproven).originalCoverage
                assertEquals(
                    listOf(QueryLimitationDocument.DISCOVERY_INCOMPLETE),
                    (coverage as QueryCompletionCoverageDocument.Qualified).limitations.values,
                )
                Rows.Unproven
            }
            is OperationOutcome.Qualified -> error("Selection returned $outcome")
        }

    private fun prepare(): NativeScopedTraceFixture {
        lateinit var sdk: Sdk
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("java-fuzzy-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
        }
        return NativeSourceContextFixture(
                project = project,
                base = getOrCreateProjectBaseDir(),
                module = module,
                sdk = sdk,
            )
            .prepare(SOURCES)
            .first
    }
}

private val SOURCES =
    mapOf(
        "legacy/Bean.java" to
            """
            package legacy;
            public class Bean { public String label() { return ""; } }
            """
                .trimIndent(),
        "mixed/MixedJava.java" to
            """
            package mixed;
            public class MixedJava {}
            """
                .trimIndent(),
        "mixed/MixedKotlin.kt" to
            """
            package mixed
            class MixedKotlin
            """
                .trimIndent(),
        "app/Consumer.kt" to
            """
            package app
            class Consumer(val bean: legacy.Bean)
            """
                .trimIndent(),
    )

private val policy =
    QueryInvocationPolicy(
        previewRows = NativeScopedTraceFixture.resources.resultLimit,
        previewBytesLimit = NativePacketQueryServices.budget.returnedBytes,
        retainedBytes = NativePacketQueryServices.budget.returnedBytes,
        previewBytes = CanonicalQueryCliDocuments::previewBytes,
    )

private fun fuzzy(name: String, path: String, vararg kinds: QueryDeclarationKindDocument) =
    selection(
        QueryMatchDocument.Name(
            packetQueryText(name),
            SymbolDiscoveryMatchDocument.FUZZY,
            QueryLocalDeclarationsDocument.EXCLUDE,
        ),
        path,
        kinds.toList().ifEmpty { JAVA_KINDS },
    )

/** The kinds a fuzzy name selects by default; Java source can declare each of them except a type alias. */
private val JAVA_KINDS =
    listOf(
        QueryDeclarationKindDocument.CLASS,
        QueryDeclarationKindDocument.FUNCTION,
        QueryDeclarationKindDocument.PROPERTY,
    )

private fun all(path: String, vararg kinds: QueryDeclarationKindDocument) =
    selection(QueryMatchDocument.All, path, kinds.toList())

private fun selection(match: QueryMatchDocument, path: String, kinds: List<QueryDeclarationKindDocument>) =
    QueryRunRequest.Run(
        from =
            QueryFromDocument.Symbols(
                match,
                QueryScopeDocument(
                    packetQueryList(listOf(packetQueryText("main"))),
                    QueryDirectoryScopeDocument(packetQueryText(path), QueryContainmentDocument.DESCENDANTS),
                    null,
                ),
                packetQueryList(kinds),
            ),
        steps = packetQueryList(emptyList()),
        output = QueryOutputDocument.Symbols(packetQueryList(listOf(QuerySymbolFieldDocument.NAME))),
        execution =
            QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
    )
