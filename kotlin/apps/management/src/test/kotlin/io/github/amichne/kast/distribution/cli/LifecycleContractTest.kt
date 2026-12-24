package io.github.amichne.kast.distribution.cli

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LifecycleContractTest {
    private val expectedShapes = resourceArray("lifecycle-expected-shapes.json")

    private fun resourceArray(name: String) =
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/management/$name")).readText()).jsonArray

    private val schemaDocument =
        checkNotNull(javaClass.getResource("/management/management-lifecycle.schema.json")).readText()

    private val schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schemaDocument)

    @Test
    fun `canonical examples remain valid lifecycle documents`() {
        val examples = Json.parseToJsonElement(schemaDocument).jsonObject.getValue("examples").jsonArray
        assertTrue(examples.isNotEmpty())
        examples.forEach { assertTrue(schema.validate(it.toString(), InputFormat.JSON).isEmpty(), it.toString()) }
    }

    @Test
    fun `force reset results have independently required closed shapes`() {
        val completed =
            listOf(
                ForceResetOutcome.Removed("/kast"),
                ForceResetOutcome.Retained(
                    ForceResetOperation.UNINSTALL,
                    ForceResetStage.DAEMONS,
                    ForceResetFailure.LAUNCH_JOB_REJECTED,
                    "/.kast-retiring-example/payload",
                ),
                ForceResetOutcome.Rejected(
                    ForceResetOperation.UNINSTALL,
                    ForceResetStage.FENCE,
                    ForceResetFailure.RESET_BUSY,
                ),
            )
        val expected = resourceArray("force-reset-expected-shapes.json")
        assertEquals(expected.size, completed.size)
        completed.forEachIndexed { index, result ->
            assertTrue(schema.validate(result.asJson(), InputFormat.JSON).isEmpty(), result.asJson())
            assertEquals(expected[index], Json.parseToJsonElement(result.asJson()))
        }
    }

    @Test
    fun `finite reset operations stages and failures retain their identities`() {
        ForceResetOperation.entries.forEach { operation ->
            ForceResetStage.entries.forEach { stage ->
                ForceResetFailure.entries.forEach { failure ->
                    val result = ForceResetOutcome.Rejected(operation, stage, failure)
                    assertTrue(schema.validate(result.asJson(), InputFormat.JSON).isEmpty(), result.asJson())
                }
            }
        }
    }

    @Test
    fun `force removal and retention reject missing unknown and stale wire facts`() {
        // Deliberately malformed wire documents exercise the trust boundary.
        resourceArray("force-reset-invalid-results.json").forEach {
            assertTrue(schema.validate(it.toString(), InputFormat.JSON).isNotEmpty(), it.toString())
        }
    }

    @Test
    fun `stage observations require failure data only on the rejected variant`() {
        val started: LifecycleObservation =
            LifecycleObservation.started(LifecycleOperation.STOP_FORCE, LifecycleStage.FENCE)
        val rejected: LifecycleObservation =
            LifecycleObservation.rejected(
                LifecycleOperation.STOP_FORCE,
                LifecycleStage.FENCE,
                LifecycleFailure.FENCE_REJECTED,
            )
        assertEquals(
            expectedShapes[0].toString(),
            managementJson.encodeToString(started),
        )
        assertEquals(
            expectedShapes[1].toString(),
            managementJson.encodeToString(rejected),
        )
    }
}
