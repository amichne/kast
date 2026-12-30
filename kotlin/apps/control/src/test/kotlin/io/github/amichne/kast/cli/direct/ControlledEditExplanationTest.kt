package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.rpc.ToolResults
import io.github.amichne.kast.coordinator.query.AdmittedPublicTool
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeApplyRejection
import io.github.amichne.kast.protocol.contract.ChangeApplyUnverifiedReason
import io.github.amichne.kast.protocol.contract.ChangeCompilerErrorDocument
import io.github.amichne.kast.protocol.contract.ChangeNextAction
import io.github.amichne.kast.protocol.contract.ChangePhaseFailure
import io.github.amichne.kast.protocol.contract.ChangePlanRejection
import io.github.amichne.kast.protocol.contract.ChangeRecoverQualification
import io.github.amichne.kast.protocol.contract.ChangeRecoverResult
import io.github.amichne.kast.protocol.contract.ChangeRecoveryDocumentState
import io.github.amichne.kast.protocol.contract.ChangeRunExplanation
import io.github.amichne.kast.protocol.contract.ChangeRunPhase
import io.github.amichne.kast.protocol.contract.ChangeSourceState
import io.github.amichne.kast.protocol.contract.HostedEndpointFailure
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalChangeCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ControlledEditExplanationTest {
    @Test
    fun `every plan rejection reaches the caller with its reason and next action`() {
        for (reason in ChangePlanRejection.entries) {
            val result = reject(ControlledEditPhase.PLAN, ExplainedPhaseRejection(reason.name))

            assertEquals(ChangeRunExplanation.Planning(reason), explanation(result))
            assertTrue(
                ToolResults.validatesSemantic(
                    PublicToolIdentity.ADD_DECLARATION,
                    Json.parseToJsonElement(result.document.value).jsonObject,
                )
            )
        }
    }

    @Test
    fun `a lost apply reply is named and recovery confirms the source`() {
        val tool =
            ControlledEdit(::unreadRoot) { change ->
                when (change.phase()) {
                    ControlledEditPhase.PLAN -> complete(ExplainedPlan())
                    ControlledEditPhase.APPLY -> error("transport lost after attempted write")
                    ControlledEditPhase.RECOVER -> projectedRecovery(ChangeRecoveryDocumentState.ROLLED_BACK)
                }
            }
        assertEquals(
            ChangeRunExplanation.Phase(
                ChangeRunPhase.APPLICATION,
                ChangePhaseFailure.REPLY_MISSING,
                ChangeSourceState.RESTORED,
            ),
            explanation(tool.invoke(admit(ExplainedIntent()))),
        )
    }

    @Test
    fun `an unclassified plan failure points to the retained document`() {
        assertEquals(
            ChangeRunExplanation.Phase(
                ChangeRunPhase.PLANNING,
                ChangePhaseFailure.REPLY_UNRECOGNIZED,
                ChangeSourceState.UNCHANGED,
            ),
            explanation(reject(ControlledEditPhase.PLAN, ExplainedPhaseRejection("stale"))),
        )
    }

    @Test
    fun `a phase that needs a new Gradle import tells the caller to find the target again`() {
        for ((rejected, phase) in
            listOf(
                ControlledEditPhase.PLAN to ChangeRunPhase.PLANNING,
                ControlledEditPhase.APPLY to ChangeRunPhase.APPLICATION,
            )) {
            val result = reject(rejected, HostRefusal(HostedEndpointFailure.MODEL_REFRESH_REQUIRED))

            assertEquals(ChangeRunExplanation.ModelRefresh(phase), explanation(result))
            assertTrue(
                ToolResults.validatesSemantic(
                    PublicToolIdentity.ADD_DECLARATION,
                    Json.parseToJsonElement(result.document.value).jsonObject,
                )
            )
        }
    }

    @Test
    fun `each other Host refusal points to the retained document and an apply confirms no source`() {
        for (failure in HostedEndpointFailure.entries - HostedEndpointFailure.MODEL_REFRESH_REQUIRED) {
            assertEquals(
                ChangeRunExplanation.Phase(
                    ChangeRunPhase.PLANNING,
                    ChangePhaseFailure.REPLY_UNRECOGNIZED,
                    ChangeSourceState.UNCHANGED,
                ),
                explanation(reject(ControlledEditPhase.PLAN, HostRefusal(failure))),
            )
            assertEquals(
                ChangeRunExplanation.Phase(
                    ChangeRunPhase.APPLICATION,
                    ChangePhaseFailure.REPLY_UNRECOGNIZED,
                    ChangeSourceState.UNCONFIRMED,
                ),
                explanation(reject(ControlledEditPhase.APPLY, HostRefusal(failure))),
            )
        }
    }

    @Test
    fun `a plan that needs unimported roots names them and the command that imports them`(@TempDir temporary: Path) {
        val root = Files.createDirectory(temporary.toRealPath().resolve("my project"))
        val rejection = UnimportedPlanRejection(UnimportedPlanDetail(UnimportedPlanCause(listOf("core/src/main/java"))))
        for (request in
            listOf(admit(ExplainedIntent()), admit(PublicToolIdentity.REPLACE_BODY, ExplainedBodyIntent()))) {
            val tool =
                ControlledEdit({ CanonicalRootDiscovery.Discovered(canonicalRootFixture(root)) }) {
                    CliExit.OperationRejected(document(rejection))
                }
            val result = tool.invoke(request)
            val explanation = explanation(result)

            assertEquals(ChangeSourceState.UNCHANGED, explanation.source)
            assertEquals(ChangeNextAction.READ_PHASE_DOCUMENT, explanation.nextAction)
            assertTrue(
                "did not import these source directories: core/src/main/java." in explanation.message,
                explanation.message,
            )
            assertTrue("`kast stop --workspace '$root'`" in explanation.message, explanation.message)
            assertTrue(
                ToolResults.validatesSemantic(
                    request.identity,
                    Json.parseToJsonElement(result.document.value).jsonObject,
                )
            )
        }
    }

    @Test
    fun `a plan without diagnostics of its target file explains that`() {
        for (type in listOf("DIAGNOSTIC_REJECTED", "DIAGNOSTIC_INCOMPLETE")) {
            val reply = DiagnosticPlanRejection(DiagnosticPlanDetail(DiagnosticPlanCause(type)))
            assertEquals(
                ChangeRunExplanation.Planning(ChangePlanRejection.DIAGNOSTIC_CHECK_REQUIRED),
                explanation(reject(ControlledEditPhase.PLAN, reply)),
            )
        }
    }

    @Test
    fun `a long list of unimported roots ends with its total`(@TempDir temporary: Path) {
        val rejection = UnimportedPlanRejection(UnimportedPlanDetail(UnimportedPlanCause(List(8) { "module$it/src" })))
        val tool =
            ControlledEdit({ CanonicalRootDiscovery.Discovered(canonicalRootFixture(temporary.toRealPath())) }) {
                CliExit.OperationRejected(document(rejection))
            }
        val message = explanation(tool.invoke(admit(ExplainedIntent()))).message

        assertTrue("module3/src, module4/src, and 3 more (8 in total)." in message, message)
    }

    @Test
    fun `every apply rejection reaches the caller and an unclassified one confirms no source`() {
        for (reason in ChangeApplyRejection.entries) {
            assertEquals(
                ChangeRunExplanation.Application(reason),
                explanation(reject(ControlledEditPhase.APPLY, ExplainedPhaseRejection(reason.name))),
            )
        }
        assertEquals(
            ChangeSourceState.UNCONFIRMED,
            explanation(reject(ControlledEditPhase.APPLY, ExplainedPhaseRejection("stale"))).source,
        )
    }

    @Test
    fun `compiler errors reach the caller and recovery decides the source state`() {
        val error =
            ChangeCompilerErrorDocument("src/Target.kt", 4, 12, "UNRESOLVED_REFERENCE", "Unresolved reference 'x'.")
        for ((recovery, source) in
            listOf(
                ChangeRecoveryDocumentState.ROLLED_BACK to ChangeSourceState.RESTORED,
                ChangeRecoveryDocumentState.RECOVERY_REQUIRED to ChangeSourceState.UNCONFIRMED,
            )) {
            val tool =
                ControlledEdit(::unreadRoot) { change ->
                    when (change.phase()) {
                        ControlledEditPhase.PLAN -> complete(ExplainedPlan())
                        ControlledEditPhase.APPLY -> qualified(TestCompilerRejectedApplication(listOf(error), 2))
                        ControlledEditPhase.RECOVER -> projectedRecovery(recovery)
                    }
                }
            val result = tool.invoke(admit(ExplainedIntent()))
            val explanation = assertInstanceOf(ChangeRunExplanation.Compilation::class.java, explanation(result))

            assertEquals(listOf(error), explanation.compilerErrors)
            assertEquals(2, explanation.compilerErrorCount)
            assertEquals(source, explanation.source)
            assertTrue(
                ToolResults.validatesSemantic(
                    PublicToolIdentity.ADD_DECLARATION,
                    Json.parseToJsonElement(result.document.value).jsonObject,
                )
            )
        }
    }

    @Test
    fun `a captured reference and an uncovered scope are named and recovery restores the source`() {
        for ((reason, action) in
            listOf(
                ChangeApplyUnverifiedReason.EXISTING_BINDING_CAPTURED to ChangeNextAction.CORRECT_EDIT,
                ChangeApplyUnverifiedReason.BINDING_SCOPE_NOT_COVERED to ChangeNextAction.CHECK_WORKSPACE_STATUS,
                ChangeApplyUnverifiedReason.BINDING_COMPARISON_UNSUPPORTED to ChangeNextAction.USE_ANOTHER_EDIT_TOOL,
            )) {
            val phases = mutableListOf<ControlledEditPhase>()
            val tool =
                ControlledEdit(::unreadRoot) { change ->
                    phases += change.phase()
                    when (change.phase()) {
                        ControlledEditPhase.PLAN -> complete(ExplainedPlan())
                        ControlledEditPhase.APPLY -> qualified(TestUnverifiedBindings(reason.name))
                        ControlledEditPhase.RECOVER -> projectedRecovery(ChangeRecoveryDocumentState.ROLLED_BACK)
                    }
                }
            val result = tool.invoke(admit(ExplainedIntent()))

            assertInstanceOf(CliExit.OperationRejected::class.java, result)
            assertEquals(
                ChangeRunExplanation.Verification(reason, ChangeSourceState.RESTORED),
                explanation(result),
            )
            assertEquals(action, explanation(result).nextAction)
            assertEquals(ControlledEditPhase.RECOVER, phases.last())
        }
    }

    private inline fun <reified T> reject(rejected: ControlledEditPhase, document: T): CliExit =
        ControlledEdit(::unreadRoot) { change ->
                if (change.phase() == rejected) CliExit.OperationRejected(document(document))
                else complete(ExplainedPlan())
            }
            .invoke(admit(ExplainedIntent()))

    private fun explanation(result: CliExit): ChangeRunExplanation =
        Json.decodeFromJsonElement(
            ChangeRunExplanation.serializer(),
            Json.parseToJsonElement(result.document.value)
                .jsonObject
                .getValue("error")
                .jsonObject
                .getValue("explanation"),
        )

    private fun admit(intent: ExplainedIntent): AdmittedPublicTool = admit(PublicToolIdentity.ADD_DECLARATION, intent)

    private inline fun <reified T> admit(identity: PublicToolIdentity, intent: T): AdmittedPublicTool =
        (PublicToolContract.admit(
                identity,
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
private data class ExplainedIntent(
    @SerialName("exact_target") val exactTarget: String = "exact-ref",
    val declaration: String = "fun added() = Unit",
)

@Serializable
private data class ExplainedBodyIntent(
    @SerialName("exact_target") val exactTarget: String = "exact-ref",
    val body: String = "{ return 1 }",
)

/** The reply that the Host gives when it refuses a phase before it starts. */
@Serializable private data class HostRefusal(val failure: HostedEndpointFailure, val type: String = "HOST_REJECTED")

/** The reply that the Host gives for a plan over unimported source. */
@Serializable
private data class UnimportedPlanRejection(
    val detail: UnimportedPlanDetail,
    val failure: String = "CHANGE_PLANNING_EVIDENCE_REJECTED",
    val type: String = "HOST_REJECTED",
)

@Serializable
private data class UnimportedPlanDetail(val cause: UnimportedPlanCause, val type: String = "PLANNING_EVIDENCE")

@Serializable
private data class UnimportedPlanCause(val roots: List<String>, val type: String = "SOURCE_ROOTS_NOT_IMPORTED")

/** The reply that the Host gives when it could not check the target file. */
@Serializable
private data class DiagnosticPlanRejection(
    val detail: DiagnosticPlanDetail,
    val failure: String = "CHANGE_PLANNING_EVIDENCE_REJECTED",
    val type: String = "HOST_REJECTED",
)

@Serializable
private data class DiagnosticPlanDetail(val cause: DiagnosticPlanCause, val type: String = "PLANNING_EVIDENCE")

@Serializable private data class DiagnosticPlanCause(val type: String)

@Serializable
private data class ExplainedPlan(
    val status: String = "COMPLETE",
    @SerialName("plan_identity") val planIdentity: String = "plan:${"a".repeat(64)}",
)

@Serializable private data class ExplainedPhaseRejection(val reason: String, val status: String = "REJECTED")

@Serializable
private data class TestUnverifiedBindings(
    val reason: String,
    val status: String = "PARTIAL",
    val state: String = "APPLIED_UNVERIFIED",
)

@Serializable
private data class TestCompilerRejectedApplication(
    @SerialName("compiler_errors") val errors: List<ChangeCompilerErrorDocument>,
    @SerialName("compiler_error_count") val count: Int,
    val status: String = "PARTIAL",
    val state: String = "COMPILER_REJECTED",
)

/** Only a plan over unimported source needs the workspace of the request. */
internal fun unreadRoot(): CanonicalRootDiscovery = error("The edit read its workspace without unimported roots")
