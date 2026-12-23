package io.github.amichne.kast.coordinator

import kotlinx.serialization.encodeToString

/** Typed codecs and assertions for a real native coordinator, without a substituted coordinator or upstream. */
object NativeCoordinatorProbe {
    val route: String = DaemonManagementProtocol.route

    fun statusRequest(): String =
        DaemonManagementProtocol.json.encodeToString<DaemonManagementRequest>(DaemonManagementRequest.Status())

    fun ready(raw: String, identity: String): Boolean =
        when (val state = COORDINATOR_SERVICE_STATE_JSON.decodeFromString<CoordinatorServiceStateDocument>(raw)) {
            is CoordinatorServiceStateDocument.Starting -> {
                check(state.serviceIdentity == identity)
                false
            }
            is CoordinatorServiceStateDocument.Ready -> {
                check(state.schemaVersion == 3)
                check(state.serviceIdentity == identity)
                true
            }
            is CoordinatorServiceStateDocument.Rejected -> error("Native coordinator rejected: ${state.failure}")
        }

    /** A semantic-only coordinator observes no host attachment; the field stays only for wire compatibility. */
    fun assertReady(raw: String) {
        val response = DaemonManagementProtocol.json.decodeFromString<DaemonManagementResponse>(raw)
        check(response is DaemonManagementResponse.Status) { "Expected coordinator status: $response" }
        check(response.coordinator.status == CoordinatorServiceState.READY) { "Expected READY: $response" }
        check(response.coordinator.hostAttachment == CoordinatorHostAttachment.UNOBSERVED) {
            "Expected an unobserved host attachment: $response"
        }
    }
}
