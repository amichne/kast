package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.CliBoundaryExitStatus
import io.github.amichne.kast.cli.boundaryExit
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.presentToolRpcExit
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.io.ByteArrayInputStream
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * `--jq` on each admitted semantic answer, and on the failure documents it must leave whole.
 *
 * Budget: the reply documents are typed values; the jq exchange is a scripted executor that rejects unexpected calls.
 * No child, IDE, source access, or lifecycle effect.
 */
class PublicJqAnswerTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `a rejected query answer is marked and projected and keeps its exit status`() {
        val original = preparePublicReply(ToolRpcReply.RejectedDocument(rejectedQuery()))
        assertEquals(PublicShellExit.SEMANTIC, original.exit)
        assertEquals(PublicSemanticAnswer.REJECTED, original.answer)

        val diagnostics = mutableListOf<String>()
        val prepared = query(original, ".document.rejection.type", "\"workspace-not-ready\"\n", diagnostics)
        assertEquals("\"workspace-not-ready\"", prepared.text)
        assertEquals(PublicShellExit.SEMANTIC, prepared.exit)
        assertTrue(prepared.content is PublicOutputContent.Projection)
        assertTrue(diagnostics.single().contains("rejected answer"), diagnostics.toString())
    }

    @Test
    fun `source and diagnostic rejections are answers and other operations are not`() {
        for (operation in listOf("source.read", "diagnostic.check", "query.run")) {
            val prepared = preparePublicReply(ToolRpcReply.RejectedDocument(document(operation, "rejected")))
            assertEquals(PublicSemanticAnswer.REJECTED, prepared.answer, operation)
        }
        val change = preparePublicReply(ToolRpcReply.RejectedDocument(document("change.plan", "rejected")))
        assertEquals(PublicSemanticAnswer.ABSENT, change.answer)
    }

    @Test
    fun `a qualified answer is projected and keeps its exit status`() {
        val original = preparePublicReply(ToolRpcReply.Qualified(document("diagnostic.check", "qualified")))
        assertEquals(PublicShellExit.SEMANTIC, original.exit)
        assertEquals(PublicSemanticAnswer.QUALIFIED, original.answer)

        val diagnostics = mutableListOf<String>()
        val prepared = query(original, ".document.status", "\"qualified\"\n", diagnostics)
        assertEquals("\"qualified\"", prepared.text)
        assertEquals(PublicShellExit.SEMANTIC, prepared.exit)
        assertTrue(diagnostics.single().contains("qualified document"), diagnostics.toString())
    }

    @Test
    fun `a complete answer is still projected with a zero exit status`() {
        val original = preparePublicReply(ToolRpcReply.Complete(document("diagnostic.check", "complete")))
        assertEquals(PublicShellExit.COMPLETE, original.exit)
        assertEquals(PublicSemanticAnswer.ABSENT, original.answer)
        val prepared = query(original, ".document.status", "\"complete\"\n", mutableListOf())
        assertEquals("\"complete\"", prepared.text)
        assertEquals(PublicShellExit.COMPLETE, prepared.exit)
    }

    @Test
    fun `command runtime io and protocol failures keep their original documents`() {
        val failures =
            listOf(
                ToolRpcReply.Rejected(ToolRpcFailure.INVALID_COMMAND) to PublicShellExit.INPUT,
                ToolRpcReply.Rejected(ToolRpcFailure.INSTALLATION_STOPPED) to PublicShellExit.RUNTIME,
                ToolRpcReply.Rejected(ToolRpcFailure.INVALID_RESULT) to PublicShellExit.PROTOCOL,
                boundary(CliBoundaryExitStatus.RUNTIME) to PublicShellExit.RUNTIME,
                boundary(CliBoundaryExitStatus.TRANSPORT) to PublicShellExit.IO,
                boundary(CliBoundaryExitStatus.PROTOCOL) to PublicShellExit.PROTOCOL,
                // A qualified reply whose verdict fails classification is protocol evidence, not an answer.
                ToolRpcReply.Qualified(document("diagnostic", "qualified")) to PublicShellExit.PROTOCOL,
            )
        for ((reply, exit) in failures) {
            val original = preparePublicReply(reply)
            assertEquals(exit, original.exit, reply.toString())
            assertEquals(PublicSemanticAnswer.ABSENT, original.answer, reply.toString())
            val executor = ScriptedAnswerJq(listOf(PublicJqCapture(0, "")))
            val prepared = run(original, ".", executor, mutableListOf())
            assertSame(original, prepared, reply.toString())
            executor.settled()
        }
    }

    @Test
    fun `a filter failure on a rejected answer keeps the original document and its recovery`() {
        val original = preparePublicReply(ToolRpcReply.RejectedDocument(rejectedQuery()))
        for (capture in
            listOf(
                PublicJqCapture(22, ""), // EVALUATION_FAILED
                PublicJqCapture(23, ""), // OUTPUT_CARDINALITY
                PublicJqCapture(0, "invalid"), // OUTPUT_INVALID
            )) {
            val diagnostics = mutableListOf<String>()
            val executor = ScriptedAnswerJq(listOf(PublicJqCapture(0, ""), capture))
            val prepared = run(original, ".x", executor, diagnostics)
            assertSame(original, prepared)
            assertEquals(PublicShellExit.SEMANTIC, prepared.exit)
            assertTrue(prepared.text.contains("\"next_action\""), prepared.text)
            assertTrue(diagnostics.last().contains("original rejected document"), diagnostics.toString())
            executor.settled()
        }
    }

    @Test
    fun `a filter failure on a qualified answer keeps the original document`() {
        val original = preparePublicReply(ToolRpcReply.Qualified(document("diagnostic.check", "qualified")))
        val diagnostics = mutableListOf<String>()
        val executor = ScriptedAnswerJq(listOf(PublicJqCapture(0, ""), PublicJqCapture(22, "")))
        val prepared = run(original, ".x", executor, diagnostics)
        assertSame(original, prepared)
        assertEquals(PublicShellExit.SEMANTIC, prepared.exit)
        assertTrue(diagnostics.first().contains("EVALUATION_FAILED"), diagnostics.toString())
        assertTrue(diagnostics.last().contains("original qualified document"), diagnostics.toString())
        executor.settled()
    }

    @Test
    fun `a projection over its byte limit on a rejected answer keeps the original document`() {
        val original = preparePublicReply(ToolRpcReply.RejectedDocument(rejectedQuery()))
        val wide = Json.encodeToString("x".repeat(64))
        val executor = ScriptedAnswerJq(listOf(PublicJqCapture(0, ""), PublicJqCapture(0, "$wide\n")))
        val diagnostics = mutableListOf<String>()
        val prepared = run(original, ".", executor, diagnostics, "--jq-max-bytes", "16")
        assertSame(original, prepared)
        assertTrue(diagnostics.first().contains("BYTE_LIMIT"), diagnostics.toString())
        executor.settled()
    }

    @Test
    fun `a filter failure on a complete answer still prints the jq rejection`() {
        val original = preparePublicReply(ToolRpcReply.Complete(document("diagnostic.check", "complete")))
        val executor = ScriptedAnswerJq(listOf(PublicJqCapture(0, ""), PublicJqCapture(22, "")))
        val prepared = run(original, ".x", executor, mutableListOf())
        assertEquals(PublicShellExit.INPUT, prepared.exit)
        assertTrue(prepared.text.contains("EVALUATION_FAILED"), prepared.text)
        executor.settled()
    }

    private fun query(
        original: PublicPreparedOutput,
        program: String,
        stdout: String,
        diagnostics: MutableList<String>,
    ): PublicPreparedOutput {
        val executor = ScriptedAnswerJq(listOf(PublicJqCapture(0, ""), PublicJqCapture(0, stdout)))
        val prepared = run(original, program, executor, diagnostics)
        executor.settled()
        return prepared
    }

    private fun run(
        original: PublicPreparedOutput,
        program: String,
        executor: PublicJqExecutor,
        diagnostics: MutableList<String>,
        vararg extra: String,
    ): PublicPreparedOutput {
        val session = KastDirectToolSession(emptyList(), { error("No root discovery") }, { error("No invocation") })
        return preparePublicCli(
            listOf("query", "--name", "Order", "--jq", program) + extra,
            ByteArrayInputStream(byteArrayOf()),
            temporary,
            session = { _, _ -> session },
            invoke = { _, admitted ->
                assertEquals(PublicToolIdentity.QUERY_SYMBOLS, admitted.identity)
                original
            },
            diagnostic = diagnostics::add,
            jqExecutor = executor,
        )
    }

    private fun rejectedQuery() =
        Json.parseToJsonElement(
                (CanonicalQueryCliDocuments.project(OperationOutcome.Rejected(QueryRunRejection.WorkspaceNotReady))
                        as ProjectedOperationOutcome.Rejected)
                    .document
                    .value
            )
            .jsonObject

    private fun document(operation: String, status: String) =
        Json.encodeToJsonElement(AnswerDocument(operation, status)).jsonObject

    private fun boundary(status: CliBoundaryExitStatus): ToolRpcReply =
        presentToolRpcExit(PublicToolIdentity.QUERY_SYMBOLS.toolName, boundaryExit(status, "answer-test"))
}

/** The two fields of a reply document that answer classification reads. */
@Serializable private data class AnswerDocument(val operation: String, val status: String)

private class ScriptedAnswerJq(private val captures: List<PublicJqCapture>) : PublicJqExecutor {
    private var index = 0

    override fun execute(request: PublicJqProcessRequest): Refinement<PublicJqCapture, PublicJqRejection> {
        check(index < captures.size) { "unexpected jq call: ${request.stage}" }
        assertEquals(listOf(PublicJqStage.COMPILE, PublicJqStage.FILTER)[index], request.stage)
        return Refinement.Refined(captures[index++])
    }

    fun settled() = assertEquals(captures.size, index)
}
