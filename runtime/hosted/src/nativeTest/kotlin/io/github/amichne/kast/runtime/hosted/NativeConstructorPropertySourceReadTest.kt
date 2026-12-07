package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.SourceEntitySelectionDocument
import io.github.amichne.kast.protocol.contract.SourceReadAnchorDocument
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

/**
 * A primary-constructor `val` is a property declaration. `source read` returns its text and lines by its ref, as it
 * does for a body property. On http4k, `Cookie.secure` and `Uri.userInfo` were rejected as
 * compiler-analysis-unavailable.
 */
class NativeConstructorPropertySourceReadTest : NativeSmartModeFixtureTest() {
    fun testConstructorPropertyRefReadsItsTextAndLines() = runBlocking {
        val fixture = prepare()
        for (expected in listOf(SECURE_PROPERTY, NAME_PROPERTY, SECURE_FUNCTION)) {
            val returned = readSource(fixture, SourceReadAnchorDocument.SnapshotSymbol(select(fixture, expected).token))
            assertEquals(expected, returned.text.value)
            assertEquals(lineAt(SOURCE.indexOf(expected)), returned.lines.startInclusive.value)
            assertEquals(lineAt(SOURCE.indexOf(expected) + expected.length - 1), returned.lines.endInclusive.value)
        }
    }

    private fun prepare(): NativeScopedTraceFixture {
        lateinit var sdk: Sdk
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("constructor-property-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
        }
        return NativeSourceContextFixture(
                project = project,
                base = getOrCreateProjectBaseDir(),
                module = module,
                sdk = sdk,
            )
            .prepare(mapOf("Cookie.kt" to SOURCE))
            .first
    }
}

private const val SECURE_PROPERTY = "val secure: Boolean = false"
private const val NAME_PROPERTY = "private val name: String"
private const val SECURE_FUNCTION = "fun secure() = copy(secure = true)"

private val SOURCE =
    """
    package cookies
    data class Cookie(
        $NAME_PROPERTY,
        $SECURE_PROPERTY,
    ) {
        $SECURE_FUNCTION
    }
    """
        .trimIndent()

private val budget = NativePacketQueryServices.budget
private val policy =
    QueryInvocationPolicy(
        previewRows = NativeScopedTraceFixture.resources.resultLimit,
        previewBytesLimit = budget.returnedBytes,
        retainedBytes = budget.returnedBytes,
        previewBytes = CanonicalQueryCliDocuments::previewBytes,
    )
private val sourceBudget =
    SourceProtocolBudget(NativeScopedTraceFixture.resources, SourceTextByteLimit.parse(65536).traceRefined())

/** One-based line of a UTF-16 offset in the fixture, computed independently of Kast. */
private fun lineAt(offset: Int): Long = 1L + SOURCE.substring(0, offset).count { it == '\n' }

/** The exact ref the query issues for the declaration whose source text is [declaration], selected by its name. */
private suspend fun select(fixture: NativeScopedTraceFixture, declaration: String): QueryReferenceDocument.ExactSymbol {
    val name =
        if (declaration.startsWith("fun ")) "secure()" else declaration.substringAfter("val ").substringBefore(':')
    val offset = SOURCE.indexOf(declaration) + declaration.indexOf(name) + 1
    val request =
        QueryRunRequest.Run(
            from = QueryFromDocument.Location(packetQueryText("src/Cookie.kt"), packetQueryOffset(offset)),
            steps = packetQueryList(emptyList()),
            output =
                QueryOutputDocument.Symbols(
                    packetQueryList(listOf(QuerySymbolFieldDocument.NAME, QuerySymbolFieldDocument.LOCATION))
                ),
            execution =
                QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
        )
    val outcome = fixture.protocol().execute(request = request, lease = fixture.lease, budget = budget, policy = policy)
    assertTrue(outcome.toString(), outcome is OperationOutcome.Complete)
    val symbol =
        (outcome as OperationOutcome.Complete).evidence.payload.items.values.single()
            as QueryResultItemDocument.ExactSymbol
    assertEquals(SOURCE.indexOf(declaration), symbol.location?.range?.startInclusive?.value)
    return symbol.ref
}

private suspend fun readSource(
    fixture: NativeScopedTraceFixture,
    anchor: SourceReadAnchorDocument,
): SourceTextProjectionDocument.Returned {
    val request =
        SourceReadRequest(
            anchor = anchor,
            region = SourceRegionSelectionDocument.Anchor,
            entities = SourceEntitySelectionDocument.None,
            text = SourceTextRequestDocument.Complete,
        )
    val outcome = fixture.sourceProtocol().execute(request, fixture.lease, sourceBudget)
    assertTrue(outcome.toString(), outcome is OperationOutcome.Complete)
    return (outcome as OperationOutcome.Complete).evidence.payload.text as SourceTextProjectionDocument.Returned
}
