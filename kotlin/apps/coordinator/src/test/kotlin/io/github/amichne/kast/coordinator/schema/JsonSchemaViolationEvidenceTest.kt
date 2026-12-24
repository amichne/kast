package io.github.amichne.kast.coordinator.schema

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.Validation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsonSchemaViolationEvidenceTest {
    private val schema =
        (NetworkntJsonSchemaCompiler.compile(
                Json.parseToJsonElement(
                        """
                {"type":"object","additionalProperties":false,
                 "properties":{"identity":{"type":"string","pattern":"^valid$"}},
                 "required":["identity"]}
                """
                    )
                    .jsonObject
            ) as Refinement.Refined)
            .value

    @Test
    fun `successful validation retains admission proof and has no rejection evidence`() {
        val admitted = schema.admit(Json.parseToJsonElement("""{"identity":"valid"}""")) as Validation.Validated
        assertEquals(schema.digest, admitted.value.schemaDigest)
        assertTrue(schema.constraintViolations(admitted.value.element).isEmpty())
    }
}
