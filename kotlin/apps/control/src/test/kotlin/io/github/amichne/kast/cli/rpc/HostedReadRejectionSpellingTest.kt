package io.github.amichne.kast.cli.rpc

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.publicshell.PublicShellExit
import io.github.amichne.kast.cli.publicshell.preparePublicReply
import io.github.amichne.kast.protocol.contract.HostedEndpointFailure
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** `kast query` prints a Host read rejection in the public spelling of contract 24; the Host wire keeps its own. */
class HostedReadRejectionSpellingTest {
    /** Rejections the Host actually encodes, in its v3 spelling, captured from the workspace-read encoding report. */
    private val hostDocuments =
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/hosted-read-failure-encodings.json")).readText())
            .jsonObject
            .getValue("documents")
            .jsonArray
            .map { it.jsonPrimitive.content }

    @Test
    fun `a host rejection printed by kast query has REJECTED and SCREAMING values`() {
        val kinds = mutableSetOf<String>()
        for (host in hostDocuments) {
            assertTrue("\"outcome\":\"rejected\"" in host && "\"schemaVersion\":1" in host, host)
            val printed = printed(host)
            val document = Json.parseToJsonElement(printed).jsonObject.getValue("document").jsonObject
            assertEquals(JsonPrimitive("REJECTED"), document["outcome"], printed)
            assertEquals(JsonPrimitive(1), document["schema_version"], printed)
            assertFalse("schemaVersion" in document, printed)
            assertFalse("untracedHolders" in printed, printed)
            document["recovery"]?.jsonObject?.getValue("kind")?.jsonPrimitive?.content?.let { kind ->
                assertTrue(kind.matches(Regex("[A-Z][A-Z_]*")), printed)
                kinds += kind
            }
        }
        // Every recovery kind the captured Host encodings carry reaches stdout in its public spelling.
        assertTrue(kinds.containsAll(listOf("RESTART_READ", "REVIEW_FAILURE", "WAIT_FOR_CAPACITY")), kinds.toString())
    }

    @Test
    fun `the reader wait detail takes its public field name and keeps its values`() {
        val host = hostDocuments.first { "READER_WAIT_EXPIRED" in it && "untracedHolders" in it }
        val detail =
            Json.parseToJsonElement(printed(host))
                .jsonObject
                .getValue("document")
                .jsonObject
                .getValue("detail")
                .jsonObject
        assertEquals(setOf("holders", "untraced_holders"), detail.keys)
        assertEquals(
            Json.parseToJsonElement(host).jsonObject.getValue("detail").jsonObject.getValue("untracedHolders"),
            detail.getValue("untraced_holders"),
        )
    }

    @Test
    fun `a moved read keeps its semantic exit after the public spelling`() {
        val captured = hostDocuments.first { "\"failure\":\"FRESHNESS_REJECTED\",\"detail\":\"MOVED\"" in it }
        fun exitAt(stage: String): PublicShellExit {
            val moved = captured.replace("\"stage\":\"SEMANTIC_READ\"", "\"stage\":\"$stage\"")
            val reply = presentToolRpcExit(PublicToolIdentity.QUERY_SYMBOLS, CliExit.OperationRejected(json(moved)))
            return preparePublicReply(reply).exit
        }
        // A read that moved at a restart stage is a semantic answer; the same rejection from a read stage is not.
        for (stage in listOf("EPOCH_OBSERVATION", "MODEL_CAPTURE", "CONTENT_REVALIDATION")) {
            assertEquals(PublicShellExit.SEMANTIC, exitAt(stage), stage)
        }
        assertEquals(PublicShellExit.PROTOCOL, exitAt("SEMANTIC_READ"))
    }

    @Test
    fun `every other document passes through unchanged`() {
        val transport = Json.encodeToJsonElement(EndpointRejection(HostedEndpointFailure.WRONG_ROOT)).jsonObject
        assertEquals(transport, publicHostedReadSpelling(transport))
    }

    @Serializable
    private data class EndpointRejection(
        val failure: HostedEndpointFailure,
        @Required val type: String = "HOST_REJECTED",
    )

    private fun printed(host: String): String =
        preparePublicReply(presentToolRpcExit(PublicToolIdentity.QUERY_SYMBOLS, CliExit.OperationRejected(json(host))))
            .text

    private fun json(raw: String): CanonicalJsonDocument =
        CanonicalJsonDocument.generated(kotlinx.serialization.json.JsonObject.serializer())
            .create(Json.parseToJsonElement(raw).jsonObject)
}
