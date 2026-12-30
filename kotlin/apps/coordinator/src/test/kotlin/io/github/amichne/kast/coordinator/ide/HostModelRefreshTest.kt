package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ModelInputRevision
import java.nio.file.Path
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class HostModelRefreshTest {
    private val root = canonicalRootFixture(Path.of("/workspace"))
    private val operation =
        HostOperation.Classes(assertInstanceOf<Refinement.Refined<HostClassName>>(HostClassName.parse("Subject")).value)
    private val needs = assertInstanceOf<Refinement.Refined<ModelInputRevision>>(ModelInputRevision.parse(NEEDS)).value

    @Test
    fun `a missing model change is a typed presemantic recovery and a plain rejection for the caller`() {
        val response = assertInstanceOf<HostExchange.HostRejected>(respond("model-refresh-required.json"))
        assertEquals(HostedPresemanticRecovery.ModelReload(needs), response.recovery)
        assertEquals(
            Json.parseToJsonElement(fixture("model-refresh-rejection.json").decodeToString()),
            Json.parseToJsonElement(response.document.value),
        )
    }

    @Test
    fun `a model change below zero is no answer`() {
        assertEquals(HostExchange.Rejected(HostFailure.RESPONSE_REJECTED), respond("model-refresh-below-zero.json"))
    }

    @Test
    fun `only the repeated request names the change that it needs`() {
        val first = HostAttempt.First(operation).encodeControlRequest(root)
        val repeated =
            HostAttempt.AfterImport(operation, needs, HostAttempt.Preparation.MAY_SHARE_AN_IMPORT)
                .encodeControlRequest(root)
        for (request in listOf(first, repeated)) {
            assertInstanceOf<Refinement.Refined<*>>(
                HostDocuments.readSchema(request, "/ide-hosted/hosted-request.schema.json")
            )
        }
        assertEquals(document(first) + ("modelInputs" to JsonPrimitive(NEEDS)), document(repeated))
    }

    private fun document(request: ByteArray): Map<String, Any> =
        Json.parseToJsonElement(request.decodeToString()).jsonObject

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResource("/host-response/$name")).readBytes()

    private fun respond(name: String): HostExchange =
        HostDocuments.response(
            raw = fixture(name),
            root = root,
            operation = operation,
            descriptor =
                HostDescriptor(
                    assertInstanceOf<Refinement.Refined<HostedEndpointOwnerPid>>(HostedEndpointOwnerPid.parse("1"))
                        .value,
                    UUID.fromString("00000000-0000-0000-0000-000000000001"),
                ),
        )

    private companion object {
        const val NEEDS = 7L
    }
}
