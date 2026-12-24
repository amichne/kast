package io.github.amichne.kast.cli

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.IdeHostBuildIdentity
import io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity
import io.github.amichne.kast.protocol.contract.IdeLifecycleExchangeCause
import io.github.amichne.kast.protocol.contract.IdeLifecycleExchangeCommand
import io.github.amichne.kast.protocol.contract.IdeLifecycleExchangeFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleExchangeStage
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeLifecycleStage
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshRule
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LifecycleProjectionTest {
    private val json = Json { encodeDefaults = true }
    private val target = IdeProjectTarget("host", "project", "/worktree")

    @Test
    fun `canonical schemas admit every actual result and retain finite blockers`() {
        val validator =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(installedSemanticResultSchema(CanonicalOperation.WORKSPACE_LIFECYCLE).toString())
        val results =
            listOf(
                inspected(),
                IdeLifecycleResult.Pending("request", IdeLifecycleStage.ADMISSION, "host"),
                IdeLifecycleResult.Opened(target),
                IdeLifecycleResult.Presented(target),
                IdeLifecycleResult.Synced(target),
                IdeLifecycleResult.Configured(target, WorkspaceRefreshRule.Off),
                IdeLifecycleResult.Released(target),
                IdeLifecycleResult.Closed(target),
            )
        for (result in results) assertTrue(
            validator.validate(json.encodeToString<IdeLifecycleResult>(result), InputFormat.JSON).isEmpty()
        )
        for (failure in IdeLifecycleFailure.entries) {
            val result = IdeLifecycleResult.Blocked(failure)
            val encoded = json.encodeToString<IdeLifecycleResult>(result)
            assertTrue(validator.validate(encoded, InputFormat.JSON).isEmpty(), encoded)
            val diagnostic = Json.parseToJsonElement(encoded).jsonObject
            assertEquals(setOf("type", "reason"), diagnostic.keys)
            assertEquals(failure.name, diagnostic["reason"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun `inspection retains required live compatibility evidence and platform fields`() {
        val inspection = json.encodeToJsonElement<IdeLifecycleResult>(inspected()).jsonObject
        assertEquals(
            setOf(
                "type",
                "host",
                "home",
                "build",
                "projects",
                "compatibility",
                "protocol",
                "background",
                "capabilities",
                "runtimeIdentity",
            ),
            inspection.keys,
        )
        assertEquals("inspected", inspection["type"]!!.jsonPrimitive.content)
        assertEquals(1, inspection["protocol"]!!.jsonPrimitive.int)
        assertEquals("best_effort", inspection["background"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, inspection.getValue("runtimeIdentity"))
        val compatibility = inspection.getValue("compatibility").jsonObject
        assertEquals("0.49.0", compatibility.getValue("hostedPluginVersion").jsonPrimitive.content)
        assertEquals(
            "HOSTED_CONTRACT",
            compatibility.getValue("hostedContract").jsonObject.getValue("type").jsonPrimitive.content,
        )
    }

    @Test
    fun `inspection emits the captured loaded identity without changing compatibility evidence`() {
        val identity = loadedIdentity()
        val original = inspected()
        val encoded = json.encodeToJsonElement<IdeLifecycleResult>(original.copy(runtimeIdentity = identity)).jsonObject
        val runtime = encoded.getValue("runtimeIdentity").jsonObject
        assertEquals(
            setOf(
                "ideaHome",
                "profile",
                "pid",
                "processStartEpochMillis",
                "hostLifetime",
                "buildIdentity",
            ),
            runtime.keys,
        )
        assertEquals("/idea", runtime.getValue("ideaHome").jsonPrimitive.content)
        assertEquals("/profile", runtime.getValue("profile").jsonPrimitive.content)
        assertEquals("42", runtime.getValue("pid").jsonPrimitive.content)
        assertEquals("100", runtime.getValue("processStartEpochMillis").jsonPrimitive.content)
        assertEquals("host", runtime.getValue("hostLifetime").jsonPrimitive.content)
        val build = runtime.getValue("buildIdentity").jsonObject
        assertEquals(setOf("version", "sourceRevision", "sourceTree"), build.keys)
        assertEquals("0.49.0", build.getValue("version").jsonPrimitive.content)
        assertEquals("a".repeat(40), build.getValue("sourceRevision").jsonPrimitive.content)
        assertEquals("b".repeat(40), build.getValue("sourceTree").jsonPrimitive.content)
        assertEquals(json.encodeToJsonElement(original.compatibility), encoded.getValue("compatibility"))
    }

    @Test
    fun `local schema definitions preserve loaded identity and reject null process identity`() {
        val schema = installedSemanticResultSchema(CanonicalOperation.WORKSPACE_LIFECYCLE)
        assertTrue(
            schema
                .getValue("\$defs")
                .jsonObject
                .keys
                .containsAll(setOf("ideHostRuntimeIdentity", "ideLifecycleFailure", "ideProjectTarget"))
        )
        val validator =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schema.toString())
        val valid = json.encodeToString<IdeLifecycleResult>(inspected().copy(runtimeIdentity = loadedIdentity()))
        assertTrue(validator.validate(valid, InputFormat.JSON).isEmpty())
        val invalid = valid.replace("\"pid\":42", "\"pid\":null")
        assertNotEquals(valid, invalid)
        assertTrue(validator.validate(invalid, InputFormat.JSON).isNotEmpty())
    }

    @Test
    fun `shared exchange failure schema preserves command stage and closed cause`() {
        val schema = installedSemanticResultSchema(CanonicalOperation.WORKSPACE_LIFECYCLE)
        assertTrue("ideLifecycleExchangeFailure" in schema.getValue("\$defs").jsonObject)
        val validator =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schema.toString())
        val blocked =
            IdeLifecycleResult.Blocked(
                IdeLifecycleFailure.HOST_UNAVAILABLE,
                exchange =
                    IdeLifecycleExchangeFailure(
                        IdeLifecycleExchangeCommand.SETTLE_HOST,
                        IdeLifecycleExchangeStage.READ_BODY,
                        IdeLifecycleExchangeCause.TRUNCATED_RESPONSE,
                        elapsedMillis = 10,
                        limitMillis = 100,
                    ),
            )
        val encoded = json.encodeToString<IdeLifecycleResult>(blocked)
        assertTrue(validator.validate(encoded, InputFormat.JSON).isEmpty(), encoded)
        for (field in listOf("SETTLE_HOST", "READ_BODY", "TRUNCATED_RESPONSE")) {
            val invalid = encoded.replace(field, "UNKNOWN_VALUE")
            assertNotEquals(encoded, invalid)
            assertTrue(validator.validate(invalid, InputFormat.JSON).isNotEmpty(), invalid)
        }
    }

    private fun loadedIdentity() =
        IdeHostRuntimeIdentity(
            ideaHome = "/idea",
            profile = "/profile",
            pid = 42,
            processStartEpochMillis = 100,
            hostLifetime = "host",
            buildIdentity = IdeHostBuildIdentity("0.49.0", "a".repeat(40), "b".repeat(40)),
        )

    @Test
    fun `configured lifecycle result retains the exact target and rule shape`() {
        val configured =
            json
                .encodeToJsonElement<IdeLifecycleResult>(
                    IdeLifecycleResult.Configured(target, WorkspaceRefreshRule.Off)
                )
                .jsonObject
        assertEquals(setOf("type", "target", "rule"), configured.keys)
        assertEquals("configured", configured.getValue("type").jsonPrimitive.content)
    }

    private fun inspected() =
        IdeLifecycleResult.Inspected(
            host = "host",
            home = "/idea",
            build = "IU-263.99.1",
            projects = emptyList(),
            compatibility =
                io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument(
                    ideBuild = "263.1.1",
                    kotlinPluginBuild = "263.1.1-IJ",
                    hostedPluginVersion = "0.49.0",
                    hostedContract = io.github.amichne.kast.protocol.wire.CanonicalHostedContract.document,
                ),
        )
}
