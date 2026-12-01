package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SourceBodyKindDocument
import io.github.amichne.kast.protocol.contract.SourceEntitySelectionDocument
import io.github.amichne.kast.protocol.contract.SourceReadAnchorDocument
import io.github.amichne.kast.protocol.contract.SourceReadRejection
import io.github.amichne.kast.protocol.contract.SourceReadRequest
import io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument
import io.github.amichne.kast.protocol.contract.SourceTextProjectionDocument
import io.github.amichne.kast.protocol.contract.SourceTextRequestDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import io.github.amichne.kast.query.protocol.SourceProtocolBudget
import io.github.amichne.kast.source.contract.SourceTextByteLimit
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.runBlocking

/** `source read` addresses Java declarations and Java call sites by their refs, as it does Kotlin ones (#1531). */
class NativeJavaSourceReadTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testJavaDeclarationRefsReadTheirTextAndLines() = runBlocking {
        val fixture = prepare()
        for (expected in listOf(endpointClass, RELAY_METHOD)) {
            val returned = readSource(fixture, SourceReadAnchorDocument.SnapshotSymbol(select(fixture, expected).token))
            assertEquals(expected, returned.text.value)
            assertEquals(lineAt(java.indexOf(expected)), returned.lines.startInclusive.value)
            assertEquals(lineAt(java.indexOf(expected) + expected.length - 1), returned.lines.endInclusive.value)
        }
    }

    fun testJavaCallSiteCandidateReadsItsLine() = runBlocking {
        val fixture = prepare()
        val callers =
            execute(
                fixture,
                request(0)
                    .copy(
                        from = QueryFromDocument.References(packetQueryList(listOf(select(fixture, RELAY_METHOD)))),
                        steps =
                            packetQueryList(listOf(QueryStepDocument.Related(RelationKindDocument.CALLERS, domain))),
                        output = QueryOutputDocument.Occurrences,
                    ),
            )
        assertTrue(callers.toString(), callers is OperationOutcome.Complete)
        val javaSite =
            (callers as OperationOutcome.Complete)
                .evidence
                .payload
                .items
                .values
                .map { (it as QueryResultItemDocument.Occurrence).relation.occurrence }
                .single { it.file.value.endsWith("Endpoint.java") }
        val returned = readSource(fixture, SourceReadAnchorDocument.Candidate(javaSite.candidateSelector))
        assertEquals("relay", returned.text.value)
        assertEquals(lineAt(java.indexOf("relay(1)")), returned.lines.startInclusive.value)
    }

    fun testKotlinSyntaxRegionOfJavaDeclarationIsNotApplicable() = runBlocking {
        val fixture = prepare()
        val outcome =
            fixture
                .sourceProtocol()
                .execute(
                    sourceRequest(
                        SourceReadAnchorDocument.SnapshotSymbol(select(fixture, RELAY_METHOD).token),
                        SourceRegionSelectionDocument.Body(SourceBodyKindDocument.CALLABLE),
                    ),
                    fixture.lease,
                    sourceBudget,
                )
        assertEquals(OperationOutcome.Rejected(SourceReadRejection.REGION_NOT_APPLICABLE), outcome)
    }

    private fun prepare(): NativeScopedTraceFixture {
        lateinit var sdk: Sdk
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("java-source-read-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
        }
        return NativeSourceContextFixture(
                project = project,
                base = getOrCreateProjectBaseDir(),
                module = module,
                sdk = sdk,
            )
            .prepare(mapOf("Endpoint.java" to java, "Consumers.kt" to kotlinLocationSource))
            .first
    }
}

private val java = javaLocationSource
private val endpointClass = java.substring(java.indexOf("public class Endpoint"), java.lastIndexOf('}') + 1)
private const val RELAY_METHOD = "public static int relay(int value) { return value; }"
private val budget = NativePacketQueryServices.budget
private val policy =
    QueryInvocationPolicy(
        previewRows = NativeScopedTraceFixture.resources.resultLimit,
        previewBytesLimit = budget.returnedBytes,
        retainedBytes = budget.returnedBytes,
        previewBytes = CanonicalQueryCliDocuments::previewBytes,
    )
private val domain =
    QueryExpansionScopeDocument.Sources(
        sourceSets = packetQueryList(listOf(packetQueryText("main"))),
        directory = QueryDirectoryScopeDocument(packetQueryText("src"), QueryContainmentDocument.DESCENDANTS),
        sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY,
        generatedSources = QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
    )
private val sourceBudget =
    SourceProtocolBudget(NativeScopedTraceFixture.resources, SourceTextByteLimit.parse(65536).traceRefined())

/** One-based line of a UTF-16 offset in the Java fixture, computed independently of Kast. */
private fun lineAt(offset: Int): Long = 1L + java.substring(0, offset).count { it == '\n' }

private fun request(offset: Int) =
    QueryRunRequest.Run(
        from = QueryFromDocument.Location(packetQueryText("src/Endpoint.java"), packetQueryOffset(offset)),
        steps = packetQueryList(emptyList()),
        output =
            QueryOutputDocument.Symbols(
                packetQueryList(listOf(QuerySymbolFieldDocument.NAME, QuerySymbolFieldDocument.LOCATION))
            ),
        execution =
            QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
    )

/** The exact ref the query issues for the declaration whose source text starts with [declaration]. */
private suspend fun select(fixture: NativeScopedTraceFixture, declaration: String): QueryReferenceDocument.ExactSymbol {
    val outcome = execute(fixture, request(java.indexOf(declaration) + declaration.indexOf('{') + 1))
    assertTrue(outcome.toString(), outcome is OperationOutcome.Complete)
    val symbol =
        (outcome as OperationOutcome.Complete).evidence.payload.items.values.single()
            as QueryResultItemDocument.ExactSymbol
    assertEquals(java.indexOf(declaration), symbol.location?.range?.startInclusive?.value)
    return symbol.ref
}

private fun sourceRequest(
    anchor: SourceReadAnchorDocument,
    region: SourceRegionSelectionDocument = SourceRegionSelectionDocument.Anchor,
) =
    SourceReadRequest(
        anchor = anchor,
        region = region,
        entities = SourceEntitySelectionDocument.None,
        text = SourceTextRequestDocument.Complete,
    )

private suspend fun readSource(
    fixture: NativeScopedTraceFixture,
    anchor: SourceReadAnchorDocument,
): SourceTextProjectionDocument.Returned {
    val outcome = fixture.sourceProtocol().execute(sourceRequest(anchor), fixture.lease, sourceBudget)
    assertTrue(outcome.toString(), outcome is OperationOutcome.Complete)
    return (outcome as OperationOutcome.Complete).evidence.payload.text as SourceTextProjectionDocument.Returned
}

private suspend fun execute(fixture: NativeScopedTraceFixture, request: QueryRunRequest.Run) =
    fixture.protocol().execute(request = request, lease = fixture.lease, budget = budget, policy = policy)
