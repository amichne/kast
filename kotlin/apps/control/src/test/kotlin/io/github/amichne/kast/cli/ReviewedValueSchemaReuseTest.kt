package io.github.amichne.kast.cli

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.protocol.contract.ImpactReviewedValueBindingDocument
import io.github.amichne.kast.protocol.contract.ImpactReviewedValueRelationshipDocument
import io.github.amichne.kast.protocol.contract.ImpactReviewedValueTransferDocument
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReviewedValueSchemaReuseTest {
    private val json = Json { encodeDefaults = true }
    private val schema by lazy { installedPublicToolSemanticResultSchema(PublicToolIdentity.QUERY_SYMBOLS) }

    @Test
    fun `shared reviewed definitions preserve complete independent serializer shapes`() {
        val assertions = LocalSchemaAssertions(schema)
        assertions.assertLocalReferences()
        val independentSchemas = IndependentImpactSchemas()
        for ((name, serializer) in
            mapOf(
                "impactReviewedValueBinding" to ImpactReviewedValueBindingDocument.serializer(),
                "impactReviewedValueTransfer" to ImpactReviewedValueTransferDocument.serializer(),
                "impactReviewedValueRelationship" to ImpactReviewedValueRelationshipDocument.serializer(),
            )) {
            assertions.assertDefinitionEquivalent(name, independentSchemas.graph(serializer))
            assertTrue(referenceCount(schema, name) > 1, "The repeated schema must share $name")
        }
    }

    @Test
    fun `shared reviewed transfer admits typed evidence and rejects malformed provenance`() {
        val registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
        val validators =
            listOf(
                CallbackSchemaFixture(schema).validator("impactReviewedValueTransfer"),
                registry.getSchema(
                    independentImpactSchemaWithDefinitions(ImpactReviewedValueTransferDocument.serializer()).toString()
                ),
            )
        val admitted =
            json.encodeToString(ImpactReviewedValueTransferDocument.serializer(), reviewedTransferSchemaFixture())
        validators.forEach { validator ->
            val failures = validator.validate(admitted, InputFormat.JSON)
            assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        }
        for ((before, after) in
            listOf(
                "\"binary_artifact_sha256\":\"bd8250210584cb659847dce9cda660f8e9906e5def7fbebcea93dc6dcb6a88a3\"" to
                    "\"binary_artifact_sha256\":\"bad\"",
                "\"source_entry\":" to "\"unprovenSourceEntry\":",
                "\"selected\":" to "\"unprovenSelected\":",
                "\"formal_index\":0" to "\"formal_index\":-1",
                "\"map_lines\":" to "\"unprovenMapLines\":",
                "\"CONDITIONAL_CALLBACK_RESULT_TO_OUTPUT_ELEMENT\"" to "\"ACTUAL_EXECUTION\"",
                "\"actual_execution\":\"NOT_ESTABLISHED\"" to "\"actual_execution\":\"EXECUTED\"",
                "\"invocation_count\":\"NOT_ESTABLISHED\"" to "\"invocation_count\":1",
                "\"REVIEWED_CALLBACK\"" to "\"ASSUMED_CALLBACK\"",
                "\"ELEMENT\"" to "\"ASSUMED_ELEMENT\"",
            )) {
            val rejected = admitted.replace(before, after)
            assertNotEquals(admitted, rejected, "Negative control must change the admitted proof")
            validators.forEach { assertFalse(it.validate(rejected, InputFormat.JSON).isEmpty(), rejected) }
        }
    }
}
