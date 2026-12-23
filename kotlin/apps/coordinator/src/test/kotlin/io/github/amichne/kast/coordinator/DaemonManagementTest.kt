package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.runtime.DaemonManagement
import io.github.amichne.kast.coordinator.runtime.DaemonRetirementAdmission
import io.github.amichne.kast.coordinator.runtime.DaemonWorkspacePreparation
import io.github.amichne.kast.coordinator.runtime.UnavailableDaemonSessions
import io.github.amichne.kast.coordinator.runtime.WorkspacePreparationDocument
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DaemonManagementTest {
    private val target =
        DaemonManagementTarget(
            installationId = "sha256:${"a".repeat(64)}",
            stateEpoch = "00000000-0000-0000-0000-000000000001",
            serviceGeneration = "00000000-0000-0000-0000-000000000002",
            configurationIdentity = "b".repeat(64),
        )
    private val status =
        CoordinatorStatusDocument(
            status = CoordinatorServiceState.READY,
            installationId = target.installationId,
            stateEpoch = target.stateEpoch,
            serviceGeneration = target.serviceGeneration,
            configurationIdentity = target.configurationIdentity,
            reservedMiB = 0,
            starting = 0,
            workers = emptyList(),
            hostAttachment = CoordinatorHostAttachment.PENDING,
        )

    @Test
    fun `update admission without a session owner retains unavailable failure`() {
        val management =
            DaemonManagement(
                target = target,
                available = { true },
                status = { status },
                sessions = UnavailableDaemonSessions,
            )
        val request =
            UpdateAdmissionRequest(type = "prepare_update", version = 1, target = target, candidate = "c".repeat(64))
        val result = Json.parseToJsonElement(management.exchange(Json.encodeToString(request))).jsonObject
        assertEquals("rejected", result.getValue("type").jsonPrimitive.content)
        val reason = result.getValue("reason").jsonObject
        assertEquals("upgrade", reason.getValue("type").jsonPrimitive.content)
        assertEquals("UNAVAILABLE", reason.getValue("failure").jsonPrimitive.content)
    }

    @Test
    fun `only the fenced generation can request retirement`() {
        var fenced = false
        var retirements = 0
        val management =
            DaemonManagement(
                target = target,
                available = { !fenced },
                status = { status },
                sessions = UnavailableDaemonSessions,
                retire = {
                    if (fenced) {
                        retirements++
                        DaemonRetirementAdmission.ACCEPTED
                    } else DaemonRetirementAdmission.UNFENCED
                },
            )
        val exact = DaemonManagementRequest.Retire(target.serviceGeneration)
        assertEquals(rejection(DaemonManagementFailure.LIFECYCLE_UNFENCED), management.execute(exact))
        fenced = true
        assertEquals(
            rejection(DaemonManagementFailure.IDENTITY_REJECTED),
            management.execute(exact.copy(serviceGeneration = target.stateEpoch)),
        )
        assertEquals(0, retirements)
        val accepted = management.respond(DaemonManagementProtocol.json.encodeToString<DaemonManagementRequest>(exact))
        assertTrue(accepted.requestsRetirement)
        val document = Json.parseToJsonElement(accepted.text).jsonObject
        assertEquals("retiring", document.getValue("type").jsonPrimitive.content)
        assertEquals(1, retirements)
        assertFalse(
            management
                .respond(
                    DaemonManagementProtocol.json.encodeToString<DaemonManagementRequest>(
                        DaemonManagementRequest.Status()
                    )
                )
                .requestsRetirement
        )
    }

    /** Independent request boundary for the new private management operation. */
    @Serializable
    private data class UpdateAdmissionRequest(
        val type: String,
        val version: Int,
        val target: DaemonManagementTarget,
        val candidate: String,
    )

    @Test
    fun `foreign identity dimensions reject before workspace preparation or path observation`() {
        val preparation = CountingPreparation()
        val management =
            DaemonManagement(
                target = target,
                available = { true },
                status = { status },
                sessions = UnavailableDaemonSessions,
                preparation = preparation,
            )
        val foreign =
            listOf(
                target.copy(installationId = "other"),
                target.copy(stateEpoch = "other"),
                target.copy(serviceGeneration = "other"),
                target.copy(configurationIdentity = "other"),
            )
        foreign.forEach { identity ->
            assertEquals(
                rejection(DaemonManagementFailure.IDENTITY_REJECTED),
                management.execute(DaemonManagementRequest.PrepareWorkspace(identity, "\u0000")),
            )
        }
        assertEquals(0, preparation.effects)
    }

    @Test
    fun `unknown version and lifecycle fence reject before effects`() {
        var effects = 0
        val preparation = CountingPreparation()
        val management =
            DaemonManagement(
                target = target,
                available = { false },
                status = {
                    effects++
                    status
                },
                sessions = UnavailableDaemonSessions,
                preparation = preparation,
            )
        assertEquals(
            rejection(DaemonManagementFailure.UNSUPPORTED_VERSION),
            management.execute(DaemonManagementRequest.Status(version = 2)),
        )
        assertEquals(
            rejection(DaemonManagementFailure.LIFECYCLE_TRANSITION),
            management.execute(DaemonManagementRequest.Status()),
        )
        assertEquals(
            rejection(DaemonManagementFailure.LIFECYCLE_TRANSITION),
            management.execute(DaemonManagementRequest.PrepareWorkspace(target, "/workspace")),
        )
        assertEquals(0, effects + preparation.effects)
    }

    @Test
    fun `oversized and malformed commands reject before effects`() {
        var effects = 0
        val management =
            DaemonManagement(
                target = target,
                available = {
                    effects++
                    true
                },
                status = { status },
                sessions = UnavailableDaemonSessions,
            )
        fun exchange(raw: String) =
            DaemonManagementProtocol.json.decodeFromString<DaemonManagementResponse>(management.exchange(raw))
        assertEquals(
            rejection(DaemonManagementFailure.CAPACITY_EXCEEDED),
            exchange(" ".repeat(DaemonManagementProtocol.maximumBytes + 1)),
        )
        assertEquals(
            rejection(DaemonManagementFailure.INVALID_REQUEST),
            exchange(Json.encodeToString("not a management request")),
        )
        assertEquals(0, effects)
    }

    /** Records every workspace preparation effect; admission must reject before any of them. */
    private class CountingPreparation : DaemonWorkspacePreparation {
        var effects = 0
            private set

        override fun prepare(root: String): Refinement<WorkspacePreparationDocument, DaemonManagementRejection> {
            effects++
            return DaemonWorkspacePreparation.Unavailable.prepare(root)
        }

        override fun observe(requestId: String): Refinement<WorkspacePreparationDocument, DaemonManagementRejection> {
            effects++
            return DaemonWorkspacePreparation.Unavailable.observe(requestId)
        }
    }

    private fun encode(response: DaemonManagementResponse) =
        DaemonManagementProtocol.json.encodeToString(DaemonManagementResponse.serializer(), response)

    private fun rejection(failure: DaemonManagementFailure) =
        DaemonManagementResponse.Rejected(DaemonManagementRejection.Protocol(failure))
}
