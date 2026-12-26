package io.github.amichne.kast.cli

import io.github.amichne.kast.protocol.contract.SourceReadCause
import io.github.amichne.kast.protocol.contract.SourceReadRequest
import io.github.amichne.kast.protocol.contract.SourceRequestSerializationException
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertThrows

private val sourceRequestJson = Json {
    classDiscriminator = "type"
    encodeDefaults = true
}

internal fun decodeSourceRequest(raw: String): SourceReadRequest =
    sourceRequestJson.decodeFromString(SourceReadRequest.serializer(), raw)

internal fun sourceRequestFailure(raw: String): SourceReadCause =
    assertThrows(SourceRequestSerializationException::class.java) {
            val _ = decodeSourceRequest(raw)
        }
        .failure
