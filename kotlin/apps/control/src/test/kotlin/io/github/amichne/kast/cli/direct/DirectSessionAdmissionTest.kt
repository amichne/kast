package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.appserver.query.PublicToolInputFailure
import io.github.amichne.kast.appserver.query.PublicToolParameter
import io.github.amichne.kast.appserver.query.PublicToolRule
import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DirectSessionAdmissionTest {
    @Test
    fun `session rejects a value admitted under another catalog before invocation`() {
        val calls = AtomicInteger()
        val identity = PublicToolIdentity.QUERY_SYMBOLS
        val session =
            KastDirectToolSession(
                tools = setOf(identity),
                root = { error("No root effect") },
                invokePublic = {
                    calls.incrementAndGet()
                    error("No semantic effect")
                },
                queryCatalog = PublicToolCatalog.COMMON,
            )
        val input = PublicToolContract.examples(identity).examples.getValue("scopedInterfaceDeclaration").value
        val admitted =
            (PublicToolContract.admit(identity, input, PublicToolCatalog.COMPLETE) as Refinement.Refined).value
        val exit = session.invokeAdmitted(admitted) as CliExit.PublicInputRejected
        assertEquals(PublicToolInputFailure.SchemaMismatch, exit.failure)
        assertEquals(0, calls.get())
    }

    @Test
    fun `minimum rejection preserves the supported allowance in its rejection document`() {
        val identity = PublicToolIdentity.QUERY_SYMBOLS
        val arguments = Json {
            encodeDefaults = true
        }
            .encodeToJsonElement(MinimumEnvelope.serializer(), MinimumEnvelope())
            .jsonObject
        val rejected = PublicToolContract.admit(identity, arguments, PublicToolCatalog.COMMON)
        val exit = CliExit.PublicInputRejected((rejected as Refinement.Rejected).failure)
        assertEquals(
            PublicToolInputFailure.Parameter(
                PublicToolParameter.EXECUTION_BUDGET_MAX_RETURNED_BYTES,
                PublicToolRule.OUTPUT_CONTROL_ALLOWANCE,
            ),
            exit.failure,
        )
        val document = Json.parseToJsonElement(exit.document.value).jsonObject
        assertEquals(setOf("status", "boundary", "failure", "detail"), document.keys)
        assertEquals("REJECTED", document.getValue("status").jsonPrimitive.content)
        assertEquals("USAGE", document.getValue("boundary").jsonPrimitive.content)
        assertEquals("INVALID_PUBLIC_TOOL_ARGUMENTS", document.getValue("failure").jsonPrimitive.content)
        val detail = document.getValue("detail").jsonObject
        assertEquals(setOf("type", "minimum_bytes"), detail.keys)
        assertEquals("OUTPUT_ALLOWANCE_REJECTED", detail.getValue("type").jsonPrimitive.content)
        assertEquals(4096L, detail.getValue("minimum_bytes").jsonPrimitive.long)
        assertTrue(exit.document.value.toByteArray(Charsets.UTF_8).size <= 4096)
    }
}

@Serializable private data class MinimumEnvelope(val request: MinimumRun = MinimumRun())

@Serializable
private data class MinimumRun(
    val type: String = "RUN",
    val source: MinimumSource = MinimumSource(),
    @SerialName("terminal_step") val terminalStep: MinimumTerminal = MinimumTerminal(),
    @SerialName("execution_budget") val executionBudget: MinimumBudget = MinimumBudget(),
)

@Serializable
private data class MinimumSource(val type: String = "AT_LOCATION", val file: String = "Fixture.kt", val offset: Int = 0)

@Serializable private data class MinimumTerminal(val type: String = "EMIT")

@Serializable private data class MinimumBudget(@SerialName("max_returned_bytes") val maxReturnedBytes: Long = 4095)
