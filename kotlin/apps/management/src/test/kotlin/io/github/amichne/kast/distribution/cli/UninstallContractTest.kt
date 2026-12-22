package io.github.amichne.kast.distribution.cli

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UninstallContractTest {
    @Test
    fun `cleanup variants encode the independently required closed shapes`() {
        val observations =
            listOf(
                UninstallCleanupObservation.Started(UninstallArtifact.USER_STATE),
                UninstallCleanupObservation.Completed(UninstallArtifact.USER_STATE),
                UninstallCleanupObservation.UserStateRejected(UserStateCleanupFailure.UNSETTLED_MUTATION),
            )
        val schema = schema("uninstall-cleanup.schema.json")
        val expected = expected("uninstall-cleanup-expected-shapes.json")
        observations.forEachIndexed { index, observation ->
            val actual = managementJson.encodeToString<UninstallCleanupObservation>(observation)
            assertEquals(expected[index], Json.parseToJsonElement(actual))
            assertTrue(schema.validate(actual, InputFormat.JSON).isEmpty(), actual)
        }
    }

    @Test
    fun `retired installation artifacts are not user state evidence`() {
        val schema = schema("uninstall-cleanup.schema.json")
        expected("uninstall-cleanup-invalid-shapes.json").forEach { invalid ->
            assertTrue(schema.validate(invalid.toString(), InputFormat.JSON).isNotEmpty(), invalid.toString())
        }
    }

    private fun schema(name: String) =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(checkNotNull(javaClass.getResource("/management/$name")).readText())

    private fun expected(name: String) =
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/management/$name")).readText()).jsonArray
}
