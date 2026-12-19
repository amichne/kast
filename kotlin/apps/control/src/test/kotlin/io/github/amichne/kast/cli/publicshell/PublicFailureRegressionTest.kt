package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.presentToolRpcExit
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicFailureRegressionTest {
    @Test
    fun `an invalid declaration kind names the exact flag inspection command`() {
        val receipt = replayAdmission(listOf("query", "--name", "Widget", "--kind", "interface"))
        assertEquals(ReplayAdmissionType.ARGUMENT_REJECTED, receipt.type)
        assertEquals("INVALID_VALUE", receipt.cause)
        assertEquals(2, receipt.exitStatus)
        assertEquals(
            "kast: INVALID_VALUE. Inspect the flag with kast describe COMMAND --jq " +
                "'.content.flags[] | select(.name == \"--kind\") | {value_spellings, schema}'; " +
                "COMMAND is query, source.read, result.read, or diagnostic.check.\n",
            receipt.stderr,
        )
        assertEquals(0, receipt.nativeCalls)
    }

    @Test
    fun `a usage rejection prints its document only for a caller that selects machine output`() {
        for (argv in listOf(listOf("declared-effects"), listOf("source", "--ref", "exact:v5:A"))) {
            val plain = preparePublicCli(argv, ByteArrayInputStream(ByteArray(0)), Path.of("/missing"))
            assertEquals(PublicShellExit.INPUT to PublicOutputContent.ABSENT, plain.exit to plain.content, "$argv")
            val published = ByteArrayOutputStream()
            PublicInvocationOwner().publish(presentPublicOutput(plain), published)
            assertEquals(0, published.size(), "$argv")
            for (selector in listOf(listOf("--json"), listOf("--jq", "."), listOf("--jq=."))) {
                val selected =
                    preparePublicCli(argv + selector, ByteArrayInputStream(ByteArray(0)), Path.of("/missing"))
                assertEquals(PublicShellExit.INPUT, selected.exit, "$argv $selector")
                assertTrue(selected.text.contains("INVALID_COMMAND"), selected.text)
            }
        }
    }

    @Test
    fun `host admission deadline does not prove caller grant expiry`() {
        val reply = hostedFailure(HostedFailureFixture.ADMISSION_DEADLINE_EXCEEDED)
        assertInstanceOf(ToolRpcReply.RejectedDocument::class.java, reply)
        assertEquals(4, classifyPublicReply(reply, PublicElapsedGrant.EXPLICIT).code)
        assertEquals(4, classifyPublicReply(reply, PublicElapsedGrant.ABSENT).code)
    }

    @Test
    fun `explicit elapsed grant expiry before first result has exit 124`() {
        val reply = queryFailure(QueryExecutionRejectionDocument.INVOCATION_TIME_LIMIT)
        assertInstanceOf(ToolRpcReply.RejectedDocument::class.java, reply)
        assertEquals(124, classifyPublicReply(reply, PublicElapsedGrant.EXPLICIT).code)
        assertEquals(10, classifyPublicReply(reply, PublicElapsedGrant.ABSENT).code)
    }

    @Test
    fun `explicit elapsed grant does not relabel an unrelated query rejection`() {
        val reply = queryFailure(QueryExecutionRejectionDocument.INVOCATION_WORK_LIMIT)
        assertInstanceOf(ToolRpcReply.RejectedDocument::class.java, reply)
        assertEquals(10, classifyPublicReply(reply, PublicElapsedGrant.EXPLICIT).code)
        assertEquals(10, classifyPublicReply(reply, PublicElapsedGrant.ABSENT).code)
    }

    @Test
    fun `caller timeout before operation admission retains elapsed policy`() {
        val document = CanonicalJsonDocument.generated(CallerTimeoutFixture.serializer()).create(CallerTimeoutFixture())
        val reply = presentToolRpcExit(PublicToolIdentity.QUERY_SYMBOLS, CliExit.OperationRejected(document))
        assertInstanceOf(ToolRpcReply.RejectedDocument::class.java, reply)
        assertEquals(124, classifyPublicReply(reply, PublicElapsedGrant.EXPLICIT).code)
        assertEquals(10, classifyPublicReply(reply, PublicElapsedGrant.ABSENT).code)
    }

    @Test
    fun `a deadline that ends in the reader queue retains elapsed policy`() {
        val document = CanonicalJsonDocument.generated(ReaderWaitFixture.serializer()).create(ReaderWaitFixture())
        val reply = presentToolRpcExit(PublicToolIdentity.QUERY_SYMBOLS, CliExit.OperationRejected(document))
        assertInstanceOf(ToolRpcReply.RejectedDocument::class.java, reply)
        assertEquals(124, classifyPublicReply(reply, PublicElapsedGrant.EXPLICIT).code)
        assertEquals(10, classifyPublicReply(reply, PublicElapsedGrant.ABSENT).code)
    }

    @Test
    fun `elapsed classification requires both budget failure and caller timeout cause`() {
        val cases =
            listOf(
                CallerTimeoutFixture(failure = "PLATFORM_FAILURE"),
                CallerTimeoutFixture(detail = CallerTimeoutDetailFixture("RUNTIME")),
            )
        for (fixture in cases) {
            val document = CanonicalJsonDocument.generated(CallerTimeoutFixture.serializer()).create(fixture)
            val reply = presentToolRpcExit(PublicToolIdentity.QUERY_SYMBOLS, CliExit.OperationRejected(document))
            assertEquals(6, classifyPublicReply(reply, PublicElapsedGrant.EXPLICIT).code)
        }
    }

    @Test
    fun `admitted hosted rejections preserve public input root transport and protocol categories`() {
        val cases =
            listOf(
                HostedFailureFixture.INVALID_REQUEST to 2,
                HostedFailureFixture.WRONG_ROOT to 3,
                HostedFailureFixture.PLATFORM_UNAVAILABLE to 4,
                HostedFailureFixture.IO_UNAVAILABLE to 5,
                HostedFailureFixture.RESPONSE_REJECTED to 6,
            )
        for ((failure, expected) in cases) {
            val reply = hostedFailure(failure)
            assertInstanceOf(ToolRpcReply.RejectedDocument::class.java, reply)
            assertEquals(expected, classifyPublicReply(reply).code, failure.name)
        }
    }
}

private fun queryFailure(reason: QueryExecutionRejectionDocument): ToolRpcReply {
    val outcome = OperationOutcome.Rejected(QueryRunRejection.ExecutionRejected(reason))
    val projected = CanonicalQueryCliDocuments.project(outcome) as ProjectedOperationOutcome.Rejected
    return presentToolRpcExit(PublicToolIdentity.QUERY_SYMBOLS, CliExit.OperationRejected(projected.document))
}

private fun hostedFailure(failure: HostedFailureFixture): ToolRpcReply {
    val document =
        CanonicalJsonDocument.generated(HostedRejectionFixture.serializer()).create(HostedRejectionFixture(failure))
    return presentToolRpcExit(PublicToolIdentity.QUERY_SYMBOLS, CliExit.OperationRejected(document))
}

@Serializable
private data class HostedRejectionFixture(
    val failure: HostedFailureFixture,
    @Required val type: String = "HOST_REJECTED",
)

@Serializable
private enum class HostedFailureFixture {
    ADMISSION_DEADLINE_EXCEEDED,
    INVALID_REQUEST,
    WRONG_ROOT,
    PLATFORM_UNAVAILABLE,
    IO_UNAVAILABLE,
    RESPONSE_REJECTED,
}

/** The real host's pre-operation rejection has no operation or HOST_REJECTED discriminator. */
@Serializable
private data class CallerTimeoutFixture(
    @Required val failure: String = "BUDGET_EXCEEDED",
    @Required val detail: CallerTimeoutDetailFixture = CallerTimeoutDetailFixture(),
    @Required val stage: String = "REQUEST_ADMISSION",
    @Required val schemaVersion: Int = 1,
    @Required val outcome: String = "rejected",
)

@Serializable private data class CallerTimeoutDetailFixture(@Required val cause: String = "CALLER_TIMEOUT")

/** The Host's rejection of a read whose deadline ended while it waited for a reader. */
@Serializable
private data class ReaderWaitFixture(
    @Required val failure: String = "READER_WAIT_EXPIRED",
    @Required val detail: ReaderWaitDetailFixture = ReaderWaitDetailFixture(),
    @Required val stage: String = "REQUEST_ADMISSION",
    @Required val schemaVersion: Int = 1,
    @Required val outcome: String = "rejected",
)

@Serializable
private data class ReaderWaitDetailFixture(
    @Required val holders: List<String> = listOf("00000000-0000-4000-8000-000000000001"),
    @Required val untracedHolders: Int = 0,
)
