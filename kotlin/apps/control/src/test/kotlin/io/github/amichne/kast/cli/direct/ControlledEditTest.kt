package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.rpc.ToolResults
import io.github.amichne.kast.coordinator.DaemonChangeAction
import io.github.amichne.kast.coordinator.query.AdmittedPublicTool
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeIntentDocument
import io.github.amichne.kast.protocol.contract.ChangeRecoverQualification
import io.github.amichne.kast.protocol.contract.ChangeRecoverResult
import io.github.amichne.kast.protocol.contract.ChangeRecoveryDocumentState
import io.github.amichne.kast.protocol.registry.CanonicalAgentToolDefinitions
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalChangeCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ControlledEditTest {
    @Test
    fun `the tool catalog names both controlled edits instead of internal phases`() {
        val visible = CanonicalAgentToolDefinitions.all.map { it.name.value }
        assertFalse(visible.any { it in setOf("change_plan", "change_apply", "change_recover") })
        assertTrue(visible.contains("query_symbols"))
        assertTrue(visible.containsAll(listOf("add_declaration", "replace_body")))
    }

    @Test
    fun `one call plans and applies through existing transport and returns verified receipt`() {
        val phases = mutableListOf<ControlledEditPhase>()
        val tool =
            ControlledEdit(::unreadRoot) { change ->
                phases += change.phase()
                when (change) {
                    is DaemonChangeAction.Plan -> complete(TestPlan())
                    is DaemonChangeAction.Apply -> {
                        assertEquals("plan:${"a".repeat(64)}", change.request.planIdentity.value)
                        complete(TestApplication())
                    }
                    is DaemonChangeAction.Recover -> error("verified apply must not recover")
                }
            }

        val result = tool.invoke(admit(TestIntent()))
        val admission =
            PublicToolContract.admit(
                PublicToolIdentity.ADD_DECLARATION,
                Json { encodeDefaults = true }.encodeToJsonElement(TestIntent()),
            )
        assertTrue(admission is Refinement.Refined, admission.toString())
        assertInstanceOf(CliExit.Complete::class.java, result)
        val output = Json.parseToJsonElement(result.document.value).jsonObject
        assertEquals("COMPLETE", output.getValue("status").jsonPrimitive.content)
        assertTrue(ToolResults.validatesSemantic(PublicToolIdentity.ADD_DECLARATION, output))
        assertEquals(
            "receipt:verified",
            output.getValue("application").jsonObject.getValue("receipt_identity").jsonPrimitive.content,
        )
        assertEquals(listOf(ControlledEditPhase.PLAN, ControlledEditPhase.APPLY), phases)
        assertFalse("plan" in output)
        phases.clear()
        val verbose = tool.invoke(admit(TestIntent(verbose = true)))
        val full = Json.parseToJsonElement(verbose.document.value).jsonObject
        assertTrue("plan" in full)
        assertEquals(output.getValue("application"), full.getValue("application"))
        assertEquals(listOf(ControlledEditPhase.PLAN, ControlledEditPhase.APPLY), phases)
    }

    @Test
    fun `replace body uses the same bounded live mutation phases`() {
        val example =
            PublicToolContract.examples(PublicToolIdentity.REPLACE_BODY).examples.getValue("exact_target").value
        val admitted = PublicToolContract.admit(PublicToolIdentity.REPLACE_BODY, example)
        assertTrue(admitted is Refinement.Refined, admitted.toString())
        val phases = mutableListOf<ControlledEditPhase>()
        val tool =
            ControlledEdit(::unreadRoot) { change ->
                phases += change.phase()
                when (change) {
                    is DaemonChangeAction.Plan -> {
                        val intent = change.request.intent as ChangeIntentDocument.ReplaceBody
                        assertEquals("{ return Unit }", intent.body.value)
                        complete(TestPlan())
                    }
                    is DaemonChangeAction.Apply -> complete(TestApplication())
                    is DaemonChangeAction.Recover -> error("verified apply must not recover")
                }
            }

        val result = tool.invoke((admitted as Refinement.Refined).value)
        assertInstanceOf(CliExit.Complete::class.java, result)
        assertTrue(
            ToolResults.validatesSemantic(
                PublicToolIdentity.REPLACE_BODY,
                Json.parseToJsonElement(result.document.value).jsonObject,
            )
        )
        assertEquals(listOf(ControlledEditPhase.PLAN, ControlledEditPhase.APPLY), phases)
    }

    @Test
    fun `unverified apply preserves actual projected recovery rolled back`() =
        assertProjectedRecovery(ChangeRecoveryDocumentState.ROLLED_BACK)

    @Test
    fun `unverified apply preserves actual projected recovery prior state`() =
        assertProjectedRecovery(ChangeRecoveryDocumentState.PRIOR_STATE)

    @Test
    fun `unverified apply preserves actual projected recovery recovery required`() =
        assertProjectedRecovery(ChangeRecoveryDocumentState.RECOVERY_REQUIRED)

    private fun assertProjectedRecovery(recoveryState: ChangeRecoveryDocumentState) {
        val phases = mutableListOf<ControlledEditPhase>()
        val tool =
            ControlledEdit(::unreadRoot) { change ->
                phases += change.phase()
                when (change) {
                    is DaemonChangeAction.Plan -> complete(TestPlan())
                    is DaemonChangeAction.Apply -> qualified(TestUnverifiedApplication())
                    is DaemonChangeAction.Recover -> projectedRecovery(recoveryState)
                }
            }

        val result = tool.invoke(admit(TestIntent()))
        assertInstanceOf(CliExit.OperationRejected::class.java, result)
        val output = Json.parseToJsonElement(result.document.value).jsonObject
        assertEquals("REJECTED", output.getValue("status").jsonPrimitive.content)
        assertTrue(ToolResults.validatesSemantic(PublicToolIdentity.ADD_DECLARATION, output))
        val error = output.getValue("error").jsonObject
        assertEquals(
            "RECOVERY_REQUIRED",
            error.getValue("application").jsonObject.getValue("state").jsonPrimitive.content,
        )
        assertProjectedRecoveryEvidence(error, recoveryState)
        assertEquals(ControlledEditPhase.RECOVER, phases.last())
    }

    @Test
    fun `lost apply response triggers recovery and cannot claim verified success`() {
        val phases = mutableListOf<ControlledEditPhase>()
        val tool =
            ControlledEdit(::unreadRoot) { change ->
                phases += change.phase()
                when (change) {
                    is DaemonChangeAction.Plan -> complete(TestPlan())
                    is DaemonChangeAction.Apply -> error("transport lost after attempted write")
                    is DaemonChangeAction.Recover -> projectedRecovery()
                }
            }

        val result = tool.invoke(admit(TestIntent()))
        assertInstanceOf(CliExit.OperationRejected::class.java, result)
        val output = Json.parseToJsonElement(result.document.value).jsonObject
        val error = output.getValue("error").jsonObject
        assertEquals("APPLY_UNVERIFIED", error.getValue("code").jsonPrimitive.content)
        assertEquals("ROLLED_BACK", error.getValue("recovery").jsonObject.getValue("state").jsonPrimitive.content)
        assertEquals(ControlledEditPhase.RECOVER, phases.last())
    }

    @Test
    fun `cancellation during apply propagates without claiming write outcome`() {
        val phases = mutableListOf<ControlledEditPhase>()
        val tool =
            ControlledEdit(::unreadRoot) { change ->
                phases += change.phase()
                when (change) {
                    is DaemonChangeAction.Plan -> complete(TestPlan())
                    is DaemonChangeAction.Apply -> throw CancellationException("write outcome unknown")
                    is DaemonChangeAction.Recover -> error("caller owns cancellation settlement")
                }
            }

        assertThrows(CancellationException::class.java) {
            val _ = tool.invoke(admit(TestIntent()))
        }
        assertEquals(listOf(ControlledEditPhase.PLAN, ControlledEditPhase.APPLY), phases)
    }

    @Test
    fun `qualified recovery remains unavailable even with a parseable document`() {
        val tool =
            ControlledEdit(::unreadRoot) { change ->
                when (change) {
                    is DaemonChangeAction.Plan -> complete(TestPlan())
                    is DaemonChangeAction.Apply -> qualified(TestUnverifiedApplication())
                    is DaemonChangeAction.Recover -> projectedRecovery(ChangeRecoveryDocumentState.RECOVERY_REQUIRED)
                }
            }

        val result = tool.invoke(admit(TestIntent()))
        val error = Json.parseToJsonElement(result.document.value).jsonObject.getValue("error").jsonObject
        assertEquals("RECOVERY_UNAVAILABLE", error.getValue("code").jsonPrimitive.content)
        assertEquals("RECOVERY_REQUIRED", error.getValue("recovery").jsonObject.getValue("state").jsonPrimitive.content)
    }

    @Test
    fun `rejected recovery remains unavailable even with a parseable document`() {
        val tool =
            ControlledEdit(::unreadRoot) { change ->
                when (change) {
                    is DaemonChangeAction.Plan -> complete(TestPlan())
                    is DaemonChangeAction.Apply -> qualified(TestUnverifiedApplication())
                    is DaemonChangeAction.Recover -> CliExit.OperationRejected(document(TestRecoveryRejection()))
                }
            }

        val result = tool.invoke(admit(TestIntent()))
        val error = Json.parseToJsonElement(result.document.value).jsonObject.getValue("error").jsonObject
        assertEquals("RECOVERY_UNAVAILABLE", error.getValue("code").jsonPrimitive.content)
        assertEquals("REJECTED", error.getValue("recovery").jsonObject.getValue("status").jsonPrimitive.content)
    }

    @Test
    fun `planning rejection cannot enter the write path`() {
        val phases = mutableListOf<ControlledEditPhase>()
        val tool =
            ControlledEdit(::unreadRoot) { change ->
                phases += change.phase()
                CliExit.OperationRejected(document(TestPhaseRejection("stale")))
            }

        val result = tool.invoke(admit(TestIntent()))
        assertInstanceOf(CliExit.OperationRejected::class.java, result)
        assertEquals(listOf(ControlledEditPhase.PLAN), phases)
        assertEquals(
            "PLANNING_REJECTED",
            Json.parseToJsonElement(result.document.value)
                .jsonObject
                .getValue("error")
                .jsonObject
                .getValue("code")
                .jsonPrimitive
                .content,
        )
    }

    private fun admit(intent: TestIntent): AdmittedPublicTool =
        (PublicToolContract.admit(
                PublicToolIdentity.ADD_DECLARATION,
                Json { encodeDefaults = true }.encodeToJsonElement(intent),
            ) as Refinement.Refined)
            .value

    private fun projectedRecovery(
        state: ChangeRecoveryDocumentState = ChangeRecoveryDocumentState.ROLLED_BACK
    ): CliExit {
        val evidence =
            EvidenceEnvelope(
                CanonicalOperation.CHANGE_RECOVER.id,
                (readTestGeneration(1) as Refinement.Refined).value,
                ChangeRecoverResult(state),
            )
        val outcome =
            when (state) {
                ChangeRecoveryDocumentState.PRIOR_STATE,
                ChangeRecoveryDocumentState.ROLLED_BACK ->
                    CanonicalChangeCliDocuments.projectRecovery(OperationOutcome.Complete(evidence))
                ChangeRecoveryDocumentState.RECOVERY_REQUIRED ->
                    CanonicalChangeCliDocuments.projectRecovery(
                        OperationOutcome.Qualified(evidence, ChangeRecoverQualification.MANUAL_RECOVERY_REQUIRED)
                    )
            }
        return when (outcome) {
            is ProjectedOperationOutcome.Complete -> CliExit.Complete(outcome.document)
            is ProjectedOperationOutcome.Qualified -> CliExit.Qualified(outcome.document)
            is ProjectedOperationOutcome.Rejected -> error("unexpected recovery projection")
        }
    }

    private inline fun <reified T> document(value: T) = CanonicalJsonDocument.generated(serializer<T>()).create(value)

    private inline fun <reified T> complete(value: T) = CliExit.Complete(document(value))

    private inline fun <reified T> qualified(value: T) = CliExit.Qualified(document(value))
}

@Serializable
private data class TestIntent(
    @SerialName("exact_target") val exactTarget: String = "exact-ref",
    val declaration: String = "fun added() = Unit",
    val verbose: Boolean = false,
)

@Serializable
private data class TestPlan(
    val status: String = "COMPLETE",
    @SerialName("plan_identity") val planIdentity: String = "plan:${"a".repeat(64)}",
)

@Serializable
private data class TestApplication(
    val status: String = "COMPLETE",
    val state: String = "VERIFIED",
    @SerialName("receipt_identity") val receiptIdentity: String = "receipt:verified",
)

@Serializable
private data class TestUnverifiedApplication(
    val status: String = "PARTIAL",
    val state: String = "RECOVERY_REQUIRED",
    val reason: String = "WRITE_OUTCOME_UNKNOWN",
)

@Serializable
private data class TestRecoveryRejection(val status: String = "REJECTED", val reason: String = "JOURNAL_UNAVAILABLE")

@Serializable private data class TestPhaseRejection(val reason: String, val status: String = "REJECTED")

private fun assertProjectedRecoveryEvidence(error: JsonObject, state: ChangeRecoveryDocumentState) {
    val expectedCode =
        if (state == ChangeRecoveryDocumentState.RECOVERY_REQUIRED) "RECOVERY_UNAVAILABLE" else "APPLY_UNVERIFIED"
    val expectedState =
        when (state) {
            ChangeRecoveryDocumentState.PRIOR_STATE -> "PRIOR_STATE"
            ChangeRecoveryDocumentState.ROLLED_BACK -> "ROLLED_BACK"
            ChangeRecoveryDocumentState.RECOVERY_REQUIRED -> "RECOVERY_REQUIRED"
        }
    assertEquals(expectedCode, error.getValue("code").jsonPrimitive.content)
    val recovery = error.getValue("recovery").jsonObject
    assertEquals(expectedState, recovery.getValue("state").jsonPrimitive.content)
    if (state == ChangeRecoveryDocumentState.RECOVERY_REQUIRED) {
        assertEquals("PARTIAL", recovery.getValue("status").jsonPrimitive.content)
        assertEquals("MANUAL_RECOVERY_REQUIRED", recovery.getValue("qualification").jsonPrimitive.content)
    } else assertEquals("COMPLETE", recovery.getValue("status").jsonPrimitive.content)
}
